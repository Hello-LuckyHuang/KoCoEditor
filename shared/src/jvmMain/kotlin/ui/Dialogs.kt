package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import com.helloluckyhuang.mytextediter.app.Prompt
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.language.lsp.LanguageServers
import com.helloluckyhuang.mytextediter.ui.components.Accent
import com.helloluckyhuang.mytextediter.ui.components.controlSurface
import com.helloluckyhuang.mytextediter.ui.components.choiceSurface
import com.helloluckyhuang.mytextediter.ui.components.ButtonText
import com.helloluckyhuang.mytextediter.ui.components.Field
import com.helloluckyhuang.mytextediter.ui.components.InkColor
import com.helloluckyhuang.mytextediter.ui.components.Label
import com.helloluckyhuang.mytextediter.ui.components.Line
import com.helloluckyhuang.mytextediter.ui.components.Paper
import com.helloluckyhuang.mytextediter.ui.settings.SettingsWindow
import kotlinx.coroutines.*
import java.nio.file.*

@Composable
internal fun EditorDialog(ws: Workspace, prompt: Prompt) {
    val editor = ws.active
    val title = when (prompt) {
        is Prompt.Commands -> {
            CommandPalette(ws, prompt.shortcuts)
            return
        }
        is Prompt.Project -> {
            ProjectDialog(ws, prompt.clone)
            return
        }
        Prompt.Settings -> {
            SettingsWindow(ws)
            return
        }
        is Prompt.Choose -> if (prompt.folder) "打开文件夹" else if (prompt.save) "另存为" else "打开文件"
        is Prompt.Configure -> if (prompt.server) "语言服务器配置" else "关键词高亮"
        is Prompt.Confirm -> "保存更改"
        is Prompt.Message -> "操作提示"
    }
    val choose = prompt is Prompt.Choose
    val config = prompt is Prompt.Configure
    val state = rememberDialogState(width = if (choose) 760.dp else if (config) 600.dp else 435.dp,
        height = if (choose) 508.dp else if (config) 395.dp else 200.dp)
    DialogWindow(onCloseRequest = ws::dismiss, title = title, state = state, resizable = choose || config,
        onPreviewKeyEvent = {
            if (it.key == Key.Escape && it.type == KeyEventType.KeyDown) { ws.dismiss(); true } else false
        }) {
        Column(Modifier.fillMaxSize().background(Paper).padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            when (prompt) {
                is Prompt.Choose -> FilesPanel(ws, prompt)
                is Prompt.Configure -> {
                    val value = rememberTextFieldState(prompt.initial)
                    var error by remember { mutableStateOf("") }
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Label(if (prompt.server) "按语言 ID 设置可信的程序绝对路径及参数，未配置的语言将从 PATH 查找。"
                          else "每行一个关键词，区分大小写。清空后仅保留语法高亮。")
                    LaunchedEffect(value.text) { error = "" }
                    Field(value, Modifier.fillMaxWidth().weight(1f).focusRequester(focus), multi = true)
                    Label(error.ifEmpty { if (prompt.server) LanguageServers.config.toString() else "仅应用于当前窗口" },
                        color = if (error.isEmpty()) InkColor else Syntax.ERROR)
                    Actions {
                        ButtonText("取消", onClick = ws::dismiss)
                        ButtonText("确定", primary = true) {
                            try { editor?.applyConfig(prompt.server, value.text.toString()) }
                            catch (e: Exception) { error = e.message ?: "无法保存设置" }
                        }
                    }
                }
                else -> {
                    androidx.compose.foundation.text.BasicText(if (prompt is Prompt.Message) prompt.text else
                        "是否保存对“${editor?.path?.fileName ?: "未命名"}”的修改？",
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        style = androidx.compose.ui.text.TextStyle(color = InkColor, fontSize = 14.sp))
                    Actions {
                        if (prompt is Prompt.Confirm) {
                            ButtonText("不保存") { ws.dismiss(); prompt.next() }
                            ButtonText("取消", onClick = ws::dismiss)
                            ButtonText("保存", primary = true) { ws.dismiss(); editor?.save(after = prompt.next) }
                        } else ButtonText("确定", primary = true, onClick = ws::dismiss)
                    }
                }
            }
        }
    }
}

@Composable
private fun Actions(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.End), content = content)
}

private data class Entry(val path: Path, val folder: Boolean, val length: Long)

@Composable
internal fun ColumnScope.FilesPanel(
    ws: Workspace, prompt: Prompt.Choose, start: Path? = null, dismiss: () -> Unit = ws::dismiss
) {
    val editor = ws.active
    val home = remember { Path.of(System.getProperty("user.home")) }
    var dir by remember { mutableStateOf(start ?: editor?.path?.parent ?: ws.root ?: home) }
    val address = rememberTextFieldState(dir.toString())
    val name = rememberTextFieldState(if (prompt.save) editor?.path?.fileName?.toString() ?: "未命名.txt" else "")
    var entries by remember { mutableStateOf(emptyList<Entry>()) }
    var error by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Path?>(null) }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    fun go(target: Path) {
        dir = target.normalize()
        address.setTextAndPlaceCursorAtEnd(dir.toString())
        confirmation = null
        if (!prompt.save) name.setTextAndPlaceCursorAtEnd("")
    }
    fun choose(value: String, acceptDir: Boolean = false) {
        if (value.isBlank() || checking) return
        checking = true
        scope.launch {
            try {
                val path = dir.resolve(value).normalize()
                val (folder, exists) = withContext(Dispatchers.IO) { Files.isDirectory(path) to Files.exists(path) }
                when {
                    folder && acceptDir -> { dismiss(); prompt.accept(path) }
                    folder -> go(path)
                    prompt.folder -> error = "请选择文件夹"
                    !prompt.save && !exists -> error = "文件不存在"
                    prompt.save && exists && confirmation != path -> {
                        confirmation = path
                        error = "文件已存在，再次确认将覆盖此文件"
                    }
                    else -> { dismiss(); prompt.accept(path) }
                }
            } catch (e: Exception) { error = e.message ?: "路径无效" }
            finally { checking = false }
        }
    }
    LaunchedEffect(Unit) { if (!prompt.folder) focus.requestFocus() }
    LaunchedEffect(dir) {
        entries = emptyList()
        error = ""
        list.scrollToItem(0)
        try {
            entries = withContext(Dispatchers.IO) {
                Files.newDirectoryStream(dir).use { stream ->
                    stream.mapNotNull { file ->
                        val folder = Files.isDirectory(file)
                        if (prompt.folder && !folder) return@mapNotNull null
                        Entry(file, folder, if (folder) 0 else runCatching { Files.size(file) }.getOrDefault(0L))
                    }.sortedWith(compareByDescending<Entry> { it.folder }.thenBy { it.path.fileName.toString().lowercase() })
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "无法读取此目录" }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        ButtonText("上一级") { dir.parent?.let(::go) }
        Field(address, Modifier.weight(1f), submit = { choose(address.text.toString()) })
        ButtonText("转到") { choose(address.text.toString()) }
    }
    Row(Modifier.weight(1f).fillMaxWidth().controlSurface(Color.White, Island, Line)) {
        Column(Modifier.width(122.dp).fillMaxHeight().background(Color(0xFFF8FAFB)).verticalScroll(rememberScrollState()).padding(5.dp)) {
            ButtonText("用户目录") { go(home) }
            ButtonText("桌面") { go(home.resolve("Desktop")) }
            ButtonText("文档") { go(home.resolve("Documents")) }
            ButtonText("下载") { go(home.resolve("Downloads")) }
            remember { FileSystems.getDefault().rootDirectories.toList() }.forEach { root ->
                ButtonText(root.toString()) { go(root) }
            }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(end = 13.dp), state = list) {
                items(entries) { entry ->
                    val label = entry.path.fileName.toString()
                    val interaction = remember { MutableInteractionSource() }
                    Row(Modifier.padding(horizontal = 3.dp).fillMaxWidth().height(27.dp)
                        .choiceSurface(interaction, name.text.toString() == label)
                        .combinedClickable(interactionSource = interaction, indication = null, onClick = {
                            if (entry.folder) go(entry.path) else { name.setTextAndPlaceCursorAtEnd(label); confirmation = null; error = "" }
                        }, onDoubleClick = { if (entry.folder) go(entry.path) else choose(label) })
                        .padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Label(label, Modifier.weight(1f), if (entry.folder) Accent else InkColor, entry.folder)
                        Label(if (entry.folder) "文件夹" else "%,d B".format(entry.length), color = Color(0xFF617582))
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (prompt.folder) Label("当前文件夹    $dir", Modifier.weight(1f)) else {
            Label("文件名")
            LaunchedEffect(name.text) { confirmation = null; error = "" }
            Field(name, Modifier.weight(1f).focusRequester(focus), submit = { choose(name.text.toString()) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(error, Modifier.weight(1f), Syntax.ERROR)
        ButtonText("取消", onClick = dismiss)
        if (prompt.folder) ButtonText("打开此文件夹", primary = true) { choose(address.text.toString(), true) }
        else ButtonText(if (confirmation != null) "确认覆盖" else if (prompt.save) "保存" else "打开", primary = true) { choose(name.text.toString()) }
    }
}
