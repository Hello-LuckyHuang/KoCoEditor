package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import com.helloluckyhuang.mytextediter.app.Prompt
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.language.lsp.LanguageServers
import com.helloluckyhuang.mytextediter.ui.components.ButtonText
import com.helloluckyhuang.mytextediter.ui.components.Field
import com.helloluckyhuang.mytextediter.ui.components.InkColor
import com.helloluckyhuang.mytextediter.ui.components.Label
import com.helloluckyhuang.mytextediter.ui.components.Paper
import com.helloluckyhuang.mytextediter.ui.settings.SettingsWindow
import com.helloluckyhuang.mytextediter.platform.pickSwingPath
import kotlinx.coroutines.CancellationException
import java.awt.Window
import java.nio.file.Path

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
        is Prompt.Confirm -> "保存更改"
        is Prompt.Message -> "操作提示"
    }
    val config = prompt is Prompt.Configure
    val state = rememberDialogState(width = if (config) 600.dp else 435.dp,
        height = if (config) 395.dp else 200.dp)
    DialogWindow(onCloseRequest = ws::dismiss, title = title, state = state, resizable = config,
        onPreviewKeyEvent = {
            if (it.key == Key.Escape && it.type == KeyEventType.KeyDown) { ws.dismiss(); true } else false
        }) {
        Column(Modifier.fillMaxSize().background(Paper).padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            when (prompt) {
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

@Composable
internal fun SwingPicker(
    owner: Window, start: Path?, folder: Boolean, saveName: String?,
    dismiss: () -> Unit, failed: (String) -> Unit, accept: (Path) -> Unit
) {
    LaunchedEffect(Unit) {
        val result = try {
            pickSwingPath(owner, start, folder, saveName)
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
