package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.Prompt
import com.helloluckyhuang.mytextediter.language.lsp.LanguageServers
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.platform.pickSwingPath
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.ButtonText
import com.helloluckyhuang.mytextediter.ui.components.Field
import com.helloluckyhuang.mytextediter.ui.components.InkColor
import com.helloluckyhuang.mytextediter.ui.components.Label
import com.helloluckyhuang.mytextediter.ui.components.Paper
import com.helloluckyhuang.mytextediter.ui.settings.SettingsWindow
import com.helloluckyhuang.mytextediter.workspace.Workspace
import java.awt.Window
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FrameWindowScope.EditorDialog(ws: Workspace, prompt: Prompt) {
    val editor = ws.active
    val title = when (prompt) {
        is Prompt.Palette -> {
            CommandPalette(ws, prompt.mode)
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
        is Prompt.Choose -> {
            val start = editor?.path?.parent ?: ws.root
            val name = if (prompt.save) editor?.path?.fileName?.toString() ?: "未命名.txt" else null
            SwingPicker(window, start, prompt.folder, name, ws::dismiss, ws::message, prompt.accept)
            return
        }
        is Prompt.Configure -> if (prompt.server) "语言服务器配置" else "关键词高亮"
        is Prompt.Folder -> "打开目录"
        is Prompt.Exit -> "关闭窗口"
        is Prompt.Confirm -> "保存更改"
        is Prompt.Message -> "操作提示"
    }
    val config = prompt is Prompt.Configure
    val exit = remember(prompt) { DialogExit() }
    DesktopDialog(title, if (config) 600.dp else 435.dp, if (config) 395.dp else 188.dp, exit, ws::dismiss) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            when (prompt) {
                is Prompt.Folder -> {
                    var rememberChoice by remember { mutableStateOf(false) }
                    Label(prompt.path.toString(), Modifier.weight(1f))
                    ButtonText(if (rememberChoice) "✓ 不再询问" else "不再询问", active = rememberChoice) { rememberChoice = !rememberChoice }
                    Actions {
                        ButtonText("取消", onClick = exit::cancel)
                        val choices = if (prompt.dropping) listOf("忽略", "打开") else listOf("新窗口", "当前窗口")
                        choices.forEach { choice ->
                            ButtonText(choice, primary = choice == choices.last()) {
                                exit.finish {
                                    if (rememberChoice) ws.scope.launch {
                                        val prefs = Appearance
                                        runCatching { prefs.save(prefs.current.change(if (prompt.dropping) "folderDrop" else "folderWindow", choice)) }
                                            .onFailure { ws.message("无法保存选择") }
                                    }
                                    prompt.nextFolder(choice)
                                }
                            }
                        }
                    }
                }
                is Prompt.Configure -> {
                    val value = rememberTextFieldState(prompt.initial)
                    var error by remember { mutableStateOf("") }
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Label(if (prompt.server) "填写可信命令数组或含 command、env、settings、initializationOptions 的对象。"
                          else "每行一个关键词，区分大小写。清空后仅保留语法高亮。")
                    LaunchedEffect(value.text) { error = "" }
                    Field(value, Modifier.fillMaxWidth().weight(1f).focusRequester(focus), multi = true)
                    Label(error.ifEmpty { if (prompt.server) LanguageServers.config.toString() else "仅应用于当前窗口" },
                        color = if (error.isEmpty()) InkColor else Syntax.ERROR)
                    Actions {
                        ButtonText("取消", onClick = exit::cancel)
                        ButtonText("确定", primary = true) {
                            if (exit.closing) return@ButtonText
                            try {
                                if (editor == null && prompt.server) LanguageServers.save(value.text.toString())
                                else editor?.applyConfig(prompt.server, value.text.toString())
                                exit.cancel()
                            }
                            catch (e: Exception) { error = e.message ?: "无法保存设置" }
                        }
                    }
                }
                else -> {
                    androidx.compose.foundation.text.BasicText(if (prompt is Prompt.Exit) "确定关闭此窗口和其中的所有标签页？" else if (prompt is Prompt.Message) prompt.text else
                        "是否保存对“${editor?.path?.fileName ?: "未命名"}”的修改？",
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        style = androidx.compose.ui.text.TextStyle(color = InkColor, fontSize = 14.sp))
                    Actions {
                        if (prompt is Prompt.Exit) {
                            ButtonText("取消", onClick = exit::cancel)
                            ButtonText("关闭窗口", primary = true) { exit.finish(prompt.next) }
                        } else if (prompt is Prompt.Confirm) {
                            ButtonText("不保存") { exit.finish(prompt.next) }
                            ButtonText("取消", onClick = exit::cancel)
                            ButtonText("保存", primary = true) { exit.finish { editor?.save(after = prompt.next) } }
                        } else ButtonText("确定", primary = true, onClick = exit::cancel)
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

@Composable
internal fun SwingPicker(
    owner: Window, start: Path?, folder: Boolean, saveName: String?,
    dismiss: () -> Unit, failed: (String) -> Unit, accept: (Path) -> Unit
) {
    var overwrite by remember { mutableStateOf<Path?>(null) }
    val target = overwrite
    if (target != null) {
        val exit = remember { DialogExit() }
        DesktopDialog("确认另存为", 465.dp, 196.dp, exit, dismiss) {
            Column(Modifier.fillMaxSize().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Label("文件已存在，是否覆盖？", bold = true)
                androidx.compose.foundation.text.BasicText(target.toString(),
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    style = androidx.compose.ui.text.TextStyle(color = Muted, fontSize = 13.sp))
                Actions {
                    ButtonText("取消", onClick = exit::cancel)
                    ButtonText("覆盖", primary = true) { exit.finish { accept(target) } }
                }
            }
        }
        return
    }
    LaunchedEffect(Unit) {
        val result = try {
            val path = pickSwingPath(owner, start, folder, saveName)
            if (saveName != null && path != null &&
                withContext(Dispatchers.IO) { !Files.notExists(path, LinkOption.NOFOLLOW_LINKS) }) {
                overwrite = path
                return@LaunchedEffect
            }
            path
        } catch (e: CancellationException) { throw e }
        catch (e: LinkageError) {
            dismiss()
            failed("无法加载 FlatLaf 文件选择器：${e.message.orEmpty()}")
            return@LaunchedEffect
        } catch (e: Exception) {
            dismiss()
            failed(e.message ?: "无法打开文件选择器")
            return@LaunchedEffect
        }
        dismiss()
        if (result != null) accept(result)
    }
}
