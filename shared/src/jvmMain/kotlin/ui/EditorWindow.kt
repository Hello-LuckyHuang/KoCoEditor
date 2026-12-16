package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.helloluckyhuang.mytextediter.app.Action
import com.helloluckyhuang.mytextediter.app.CodeSupport
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.FULL_ANALYSIS_LIMIT
import com.helloluckyhuang.mytextediter.ui.components.Accent
import com.helloluckyhuang.mytextediter.ui.components.ButtonText
import com.helloluckyhuang.mytextediter.ui.components.choiceSurface
import com.helloluckyhuang.mytextediter.ui.components.controlSurface
import com.helloluckyhuang.mytextediter.ui.components.Field
import com.helloluckyhuang.mytextediter.ui.components.InkColor
import com.helloluckyhuang.mytextediter.ui.components.Label
import com.helloluckyhuang.mytextediter.ui.components.Line
import com.helloluckyhuang.mytextediter.ui.components.Paper
import com.helloluckyhuang.mytextediter.ui.components.Surface
import com.helloluckyhuang.mytextediter.ui.components.tone
import com.helloluckyhuang.mytextediter.ui.editor.UnifiedTextBox
import com.helloluckyhuang.mytextediter.ui.explorer.Explorer
import com.helloluckyhuang.mytextediter.ui.explorer.Outline
import com.helloluckyhuang.mytextediter.ui.explorer.WorkspacePanel
import com.helloluckyhuang.mytextediter.workspace.*

internal class Command(val name: String, val key: String = "", val run: () -> Unit)
internal fun editCommands(e: Editor): List<Command> = listOf(
    Command("撤销", "Ctrl+Z", e.doc::undo), Command("重做", "Ctrl+Y", e.doc::redo),
    Command("剪切", "Ctrl+X", e.doc::cut), Command("复制", "Ctrl+C", e.doc::copySelection),
    Command("粘贴", "Ctrl+V", e.doc::paste), Command("全选", "Ctrl+A", e.doc::selectAll),
    Command("查找…", "Ctrl+F") { e.action(Action.Find) }, Command("查找下一处", "F3", e::find),
    Command("查找上一处", "Shift+F3") { e.find(true) },
    Command("替换…", "Ctrl+H") { e.searchMode(replace = true) },
    Command("转到行…", "Ctrl+G") { e.searchMode(line = true) }
)

@Composable
internal fun CommandPopup(offset: IntOffset, commands: List<Command>, dismiss: () -> Unit) {
    var selected by remember { mutableIntStateOf(-1) }
    fun apply(item: Command) { dismiss(); item.run() }
    Popup(alignment = Alignment.TopStart, offset = offset, onDismissRequest = dismiss,
        properties = PopupProperties(focusable = true),
        onPreviewKeyEvent = {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.DirectionUp -> { selected = if (selected <= 0) commands.lastIndex else selected - 1; true }
                Key.DirectionDown -> { selected = (selected + 1) % commands.size; true }
                Key.Enter -> { commands.getOrNull(selected)?.let(::apply); true }
                Key.Escape -> { dismiss(); true }
                else -> false
            }
        }) {
        Column(Modifier.width(280.dp).heightIn(max = 520.dp).controlSurface(Surface, Island, Line).verticalScroll(rememberScrollState()).padding(4.dp)) {
            commands.forEachIndexed { i, cmd ->
                val source = remember { MutableInteractionSource() }
                Row(Modifier.fillMaxWidth().height(28.dp)
                    .choiceSurface(source, selected == i)
                    .clickable(source, indication = null) { apply(cmd) }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(23.dp)) { commandIcon(cmd.name)?.let { Icon(it) } }
                    Label(uiText(cmd.name), Modifier.weight(1f))
                    Label(cmd.key, color = tone(Color(0xFF607583), 0xFFA1AEBC))
                }
            }
        }
    }
}

@Composable
internal fun CompletionPopup(client: CodeSupport, offset: IntOffset) {
    Popup(alignment = Alignment.TopStart, offset = offset, onDismissRequest = client::dismiss,
        properties = PopupProperties(focusable = false)) {
        Column(Modifier.widthIn(200.dp, 480.dp).controlSurface(Surface, Island, Line).padding(3.dp)) {
            client.choices.forEachIndexed { i, item ->
                ButtonText(item.label, active = i == client.choice) {
                    client.choice = i
                    client.accept()
                }
            }
        }
    }
}

@Composable
private fun FrameWindowScope.Menus(ws: Workspace, trace: StartupTrace?) {
    val e = ws.active
    var open by remember { mutableStateOf("") }
    val offset = with(androidx.compose.ui.platform.LocalDensity.current) { 27.dp.roundToPx() }
    Row(Modifier.fillMaxWidth().background(Chrome).padding(start = 6.dp, top = 3.dp)
        .drawWithContent { drawContent(); if (e == null) trace?.painted(true) },
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(if (ws.sidebar) "panel-left-close" else "panel-left-open",
            if (ws.sidebar) "收起项目侧栏  Alt+1" else "打开项目侧栏  Alt+1", ws.sidebar) { ws.sidebar = !ws.sidebar }
        ProjectSwitcher(ws, open == "项目", offset) { show ->
            if (!show) { open = ""; ws.refocus() }
            else if (!ws.blocked) open = "项目"
        }
        Box(Modifier.padding(horizontal = 5.dp).width(1.dp).height(15.dp).background(Line))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            for (menu in MainMenu.entries) Box {
                ButtonText(uiText(menu.label), open == menu.label) { if (!ws.blocked) open = menu.label }
                if (open == menu.label) {
                    MainMenuPopup(offset, menuItems(ws, menu), switch = { step ->
                        open = MainMenu.entries[(menu.ordinal + step).mod(MainMenu.entries.size)].label
                    }) { open = ""; ws.refocus() }
                }
            }
        }
        if (window.isUndecorated) {
            fun maximize() {
                window.extendedState = if (window.extendedState == java.awt.Frame.MAXIMIZED_BOTH)
                    java.awt.Frame.NORMAL else java.awt.Frame.MAXIMIZED_BOTH
            }
            WindowDraggableArea(Modifier.weight(0.42f).height(29.dp)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Label(e?.path?.fileName?.toString() ?: com.helloluckyhuang.mytextediter.app.NAME, color = Muted)
                }
            }
            ButtonText("—") { window.extendedState = java.awt.Frame.ICONIFIED }
            ButtonText("□", onClick = ::maximize)
            IconButton("x", "关闭窗口", onClick = ws::closeWindow)
        }
    }
}

@Composable
private fun SearchBar(e: Editor) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(e.focus) { focus.requestFocus() }
    val input = if (e.jumping) e.lineNumber else e.searchField
    LaunchedEffect(input.text, e.replacement.text) { e.result = "" }
    Column(Modifier.fillMaxWidth().padding(5.dp, 3.dp).controlSurface(Paper).padding(8.dp, 3.dp).onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown || e.jumping || input.composition != null) false
        else if (it.isAltPressed) e.key(it, false)
        else if (it.key == Key.Enter && it.isShiftPressed) { e.find(true); true } else false
    }) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Label(if (e.jumping) "行号" else "查找")
            Field(input, Modifier.width(218.dp).focusRequester(focus), submit = e::find)
            if (!e.jumping) {
                IconButton("case-sensitive", "区分大小写", e.matchCase) { e.toggleSearchOption(Key.C) }
                IconButton("whole-word", "全词匹配", e.wholeWord) { e.toggleSearchOption(Key.W) }
                IconButton("regex", "正则表达式", e.regex) { e.toggleSearchOption(Key.R) }
                IconButton("arrow-left", "上一处  Shift+F3") { e.find(true) }
            }
            if (e.jumping) ButtonText("转到", onClick = e::find)
            else IconButton("arrow-right", "下一处  F3", onClick = e::find)
            if (!e.jumping) ButtonText("全选") { e.selectMatches() }
            IconButton("x", "关闭  Esc", onClick = e::hideSearch)
        }
        if (e.replacing && !e.jumping) Row(Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Label("替换")
            Field(e.replacement, Modifier.width(218.dp), submit = { e.replaceMatch(false) })
            ButtonText("替换") { e.replaceMatch(false) }
            ButtonText("全部替换") { e.replaceMatch(true) }
            if (e.regex) Label("分组 $1、$2    换行 \\n    制表 \\t", color = Accent)
        }
        if (e.result.isNotEmpty()) Label(e.result, Modifier.fillMaxWidth(), Accent)
    }
}

@Composable
internal fun FrameWindowScope.EditorWindow(ws: Workspace, trace: StartupTrace?) {
    val editor = ws.active
    val prefs = Appearance.current
    if (editor != null) {
        if (prefs.recentFiles && trace == null) LaunchedEffect(editor.path) {
            val path = editor.path ?: return@LaunchedEffect
            withFrameNanos { }
            try { FileHistory.record(path) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { editor.status = "无法更新最近文件" }
        }
        if (prefs.autoLsp && ws.root != null && editor.doc.featuresReady) LaunchedEffect(editor, editor.path, editor.doc.languageId) {
            if (editor.path != null && editor.code == null &&
                editor.doc.file.size <= FULL_ANALYSIS_LIMIT) editor.language()
        }
        if (prefs.autoSave != "关闭") AutoSave(editor, prefs.autoSave)
    }
    LaunchedEffect(ws) {
        withFrameNanos {}
        withFrameNanos {}
        ws.monitor()
    }
    val dockSearch = ws.panel != null && ws.panel != Panel.Quick &&
        (prefs.findPlace == "侧栏" || prefs.findPlace == "随键位方案" && prefs.keymap == "VS Code")
    Column(Modifier.fillMaxSize().background(Chrome).onPreviewKeyEvent(ws::key).onKeyEvent { editor?.key(it, false) == true }) {
        Menus(ws, trace)
        Row(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp, start = 6.dp, end = 6.dp, bottom = 2.dp)) {
            if (dockSearch) ws.panel?.let { WorkspacePanel(ws, it, docked = true) }
            AnimatedVisibility(ws.sidebar && !dockSearch,
                enter = expandHorizontally(tween(Appearance.duration(165)), expandFrom = Alignment.Start) + fadeIn(tween(Appearance.duration(110))),
                exit = shrinkHorizontally(tween(Appearance.duration(145)), shrinkTowards = Alignment.Start) + fadeOut(tween(Appearance.duration(115)))) {
                Row { Explorer(ws) }
            }
            Column(Modifier.weight(1f).fillMaxHeight().clip(Island).background(Surface)) {
                AnimatedVisibility(editor != null,
                    enter = expandVertically(tween(Appearance.duration(140)), expandFrom = Alignment.Top) + fadeIn(tween(Appearance.duration(120))),
                    exit = shrinkVertically(tween(Appearance.duration(140)), shrinkTowards = Alignment.Top) + fadeOut(tween(Appearance.duration(100)))) {
                    TabStrip(ws, trace)
                }
                if (editor == null) EmptyWorkspace(ws, trace)
                else key(editor) { EditorContent(editor, trace) }
            }
        }
        if (editor != null && Appearance.current.statusBar) key(editor.doc) { StatusBar(editor) } else Spacer(Modifier.height(4.dp))
    }
    WorkspaceProgress(ws.changing && ws.panel == null)
    ws.prompt?.let { prompt -> key(prompt) { EditorDialog(ws, prompt) } }
    if (!dockSearch) ws.panel?.let { WorkspacePanel(ws, it) }
}

@Composable
private fun ColumnScope.EditorContent(editor: Editor, trace: StartupTrace?) {
    if (editor.external) Row(Modifier.fillMaxWidth().padding(5.dp, 3.dp).controlSurface(tone(Color(0xFFFFF2D7), 0xFF594628)), verticalAlignment = Alignment.CenterVertically) {
        Label("磁盘文件已更改或移除", Modifier.weight(1f).padding(start = 10.dp))
        ButtonText("重新加载") { editor.workspace.reload(editor) }
        ButtonText("稍后提醒") { editor.external = false }
    }
    if (editor.search) SearchBar(editor)
    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
    val prefs = Appearance.current
    val response = editor.responseEditor
    if (response != null) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            UnifiedTextBox(editor, Modifier.weight(1f).fillMaxHeight(), trace)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().background(Paper), verticalAlignment = Alignment.CenterVertically) {
                    Label("HTTP 响应", Modifier.weight(1f).padding(6.dp))
                    IconButton("x", "关闭响应") { response.dispose(); editor.responseEditor = null; editor.focus++ }
                }
                UnifiedTextBox(response, Modifier.weight(1f).fillMaxWidth(), null)
            }
        }
    } else if (prefs.outline && prefs.outlinePlace == "编辑区右侧") {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            UnifiedTextBox(editor, Modifier.weight(1f).fillMaxHeight(), trace)
            Outline(editor, Modifier.width(235.dp).fillMaxHeight())
        }
    } else {
        UnifiedTextBox(editor, Modifier.weight(1f).fillMaxWidth(), trace)
        if (prefs.outline && prefs.outlinePlace == "编辑区下方")
            Outline(editor, Modifier.fillMaxWidth().heightIn(max = 160.dp))
    }
    editor.help?.let { message ->
        Row(Modifier.fillMaxWidth().padding(5.dp, 3.dp).controlSurface(Paper).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Label("语言服务", Modifier.weight(1f), Accent, true)
            IconButton("x", "关闭  Esc") { editor.help = null; editor.focus++ }
        }
        androidx.compose.foundation.text.selection.SelectionContainer {
            BasicText(message, Modifier.fillMaxWidth().heightIn(max = 128.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                style = TextStyle(color = InkColor, fontSize = 14.sp))
        }
    }
}

@Composable
private fun AutoSave(editor: Editor, mode: String) {
    fun save() {
        if (editor.path != null && editor.dirty && !editor.external && !editor.busy && !editor.doc.readOnly &&
            !editor.workspace.blocked && editor in editor.workspace.tabs && !editor.doc.loadingEdit &&
            !editor.doc.hasPendingCommands) editor.save()
    }
    when (mode) {
        "停止输入后" -> LaunchedEffect(editor, editor.doc.file, editor.dirty) {
            kotlinx.coroutines.delay(1200)
            save()
        }
        "切换焦点" -> {
            val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(focused, editor) { if (!focused) save() }
            DisposableEffect(editor) { onDispose { if (editor.workspace.active !== editor) save() } }
        }
    }
}
