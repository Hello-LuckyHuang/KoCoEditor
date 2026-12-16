package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.Prompt
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import com.helloluckyhuang.mytextediter.workspace.createProject
import kotlinx.coroutines.*
import java.nio.file.Path

@Composable
internal fun ProjectDialog(ws: Workspace, clone: Boolean) {
    val name = rememberTextFieldState()
    val url = rememberTextFieldState()
    val home = ws.root?.parent ?: ws.active?.path?.parent ?: Path.of(System.getProperty("user.home"))
    val parent = rememberTextFieldState(home.toString())
    var browsing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val title = if (clone) "克隆仓库" else "新建项目"
    val suggested = url.text.toString().trim().trimEnd('/').substringAfterLast('/').removeSuffix(".git")
    val folder = name.text.toString().trim().ifBlank { if (clone) suggested else "" }
    fun submit() {
        if (busy) return
        busy = true
        error = ""
        val dir = parent.text.toString().trim()
        val repo = if (clone) url.text.toString().trim() else null
        scope.launch {
            try {
                val path = createProject(dir, folder, repo)
                ws.dismiss()
                ws.useFolder(path)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "无法创建项目" }
            finally { busy = false }
        }
    }
    DialogWindow(onCloseRequest = ws::dismiss, title = title, resizable = false,
        state = rememberDialogState(width = 550.dp, height = if (clone) 300.dp else 252.dp),
        onPreviewKeyEvent = {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { ws.dismiss(); true } else false
        }) {
        Column(Modifier.fillMaxSize().background(Paper).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!busy) {
                LaunchedEffect(Unit) { focus.requestFocus() }
                if (clone) Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("仓库地址", Modifier.width(82.dp))
                    Field(url, Modifier.weight(1f).focusRequester(focus), submit = ::submit)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("项目名称", Modifier.width(82.dp))
                    Field(name, Modifier.weight(1f).then(if (clone) Modifier else Modifier.focusRequester(focus)), submit = ::submit)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("父目录", Modifier.width(82.dp))
                    Field(parent, Modifier.weight(1f), submit = ::submit)
                    IconButton("folder-open", "浏览目录") { browsing = true }
                }
                Label(if (folder.isEmpty()) {
                    if (clone) "输入 HTTPS 地址，默认使用仓库名作为项目名称" else "将创建一个空文件夹并在当前窗口打开"
                } else parent.text.toString().trimEnd('\\', '/') + "\\" + folder, color = Muted)
            } else {
                Label(if (clone) "正在克隆 $folder…" else "正在新建 $folder…")
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(error, Modifier.weight(1f), Color(0xFFA43C36))
                ButtonText("取消", onClick = ws::dismiss)
                if (!busy) ButtonText(if (clone) "克隆" else "创建", primary = true, onClick = ::submit)
            }
        }
        if (browsing) {
            DialogWindow(onCloseRequest = { browsing = false }, title = "选择父目录",
                state = rememberDialogState(width = 760.dp, height = 508.dp),
                onPreviewKeyEvent = {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { browsing = false; true } else false
                }) {
                Column(Modifier.fillMaxSize().background(Paper).padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    val start = remember { runCatching { Path.of(parent.text.toString()).takeIf { it.isAbsolute } }.getOrNull() ?: home }
                    FilesPanel(ws, Prompt.Choose(false, folder = true) { parent.setTextAndPlaceCursorAtEnd(it.toString()) },
                        start, dismiss = { browsing = false })
                }
            }
        }
    }
}
