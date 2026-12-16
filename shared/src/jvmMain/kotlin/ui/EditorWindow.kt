package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.rememberDialogState
import com.helloluckyhuang.mytextediter.app.Action
import com.helloluckyhuang.mytextediter.app.CodeSupport
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.editor.LineAction
import com.helloluckyhuang.mytextediter.editor.Transform
import com.helloluckyhuang.mytextediter.editor.insertLine
import com.helloluckyhuang.mytextediter.editor.lines
import com.helloluckyhuang.mytextediter.editor.selectOccurrences
import com.helloluckyhuang.mytextediter.editor.transform
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.language.lsp.Feature
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.Accent
import com.helloluckyhuang.mytextediter.ui.components.controlSurface
import com.helloluckyhuang.mytextediter.ui.components.choiceSurface
import com.helloluckyhuang.mytextediter.ui.components.ButtonText
import com.helloluckyhuang.mytextediter.ui.components.Field
import com.helloluckyhuang.mytextediter.ui.components.InkColor
import com.helloluckyhuang.mytextediter.ui.components.Label
import com.helloluckyhuang.mytextediter.ui.components.Line
import com.helloluckyhuang.mytextediter.ui.components.Paper
import com.helloluckyhuang.mytextediter.ui.editor.UnifiedTextBox
import com.helloluckyhuang.mytextediter.ui.explorer.Explorer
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
        Column(Modifier.width(280.dp).heightIn(max = 520.dp).controlSurface(Color.White, Island, Line).verticalScroll(rememberScrollState()).padding(4.dp)) {
            commands.forEachIndexed { i, cmd ->
                val source = remember { MutableInteractionSource() }
                Row(Modifier.fillMaxWidth().height(28.dp)
                    .choiceSurface(source, selected == i)
                    .clickable(source, indication = null) { apply(cmd) }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(23.dp)) { commandIcon(cmd.name)?.let { Icon(it) } }
                    Label(cmd.name, Modifier.weight(1f))
                    Label(cmd.key, color = Color(0xFF607583))
                }
            }
        }
    }
}

@Composable
internal fun CompletionPopup(client: CodeSupport, offset: IntOffset) {
    Popup(alignment = Alignment.TopStart, offset = offset, onDismissRequest = client::dismiss,
        properties = PopupProperties(focusable = false)) {
        Column(Modifier.widthIn(200.dp, 480.dp).controlSurface(Color.White, Island, Line).padding(3.dp)) {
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
private fun Menus(ws: Workspace, trace: StartupTrace?) {
    val e = ws.active
    var open by remember { mutableStateOf("") }
    val offset = with(androidx.compose.ui.platform.LocalDensity.current) { 27.dp.roundToPx() }
    val names = if (e == null) listOf("文件", "工作区", "查看")
        else listOf("文件", "工作区", "编辑", "选择", "行", "转换", "查看", "代码")
    Row(Modifier.fillMaxWidth().background(Chrome).padding(start = 6.dp, top = 3.dp)
        .drawWithContent { drawContent(); if (e == null) trace?.painted(true) },
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(if (ws.sidebar) "panel-left-close" else "panel-left-open",
            if (ws.sidebar) "收起项目侧栏  Alt+1" else "打开项目侧栏  Alt+1", ws.sidebar) { ws.sidebar = !ws.sidebar }
        Box(Modifier.padding(horizontal = 5.dp).width(1.dp).height(15.dp).background(Line))
        for (name in names) Box {
            ButtonText(name, open == name) { if (!ws.blocked) open = name }
            if (open == name) {
                val entries = remember(name, e?.doc) { menuCommands(ws, name) }
                CommandPopup(IntOffset(0, offset), entries) { open = ""; ws.refocus() }
            }
        }
    }
}

private fun menuCommands(ws: Workspace, name: String): List<Command> = when (name) {
    "文件" -> buildList {
        add(Command("新建标签", "Ctrl+N", ws::newTab))
        add(Command("新建窗口", "Ctrl+Shift+N", ws.newWindow))
        add(Command("打开文件夹…", "Ctrl+Shift+O", ws::chooseFolder))
        add(Command("打开…", "Ctrl+O", ws::chooseFile))
        ws.active?.let { e ->
            add(Command("保存", "Ctrl+S") { e.save() })
            add(Command("另存为…", "Ctrl+Shift+S") { e.save(true) })
            add(Command("关闭标签", "Ctrl+W", e::close))
        }
        add(Command("重新打开关闭的标签", "Ctrl+Shift+T", ws::reopen))
        add(Command("关闭窗口", "Ctrl+Shift+W", ws::closeWindow))
    }
    "工作区" -> listOf(
        Command("项目侧栏", "Alt+1") { ws.sidebar = !ws.sidebar },
        Command("打开文件夹…", "Ctrl+Shift+O", ws::chooseFolder),
        Command("快速打开文件…", "Ctrl+P") { ws.show(Panel.Quick) },
        Command("在文件中查找…", "Ctrl+Shift+F") { ws.show(Panel.Search) },
        Command("在文件中替换…", "Ctrl+Shift+H") { ws.show(Panel.Replace) },
        Command("恢复上次工作区") { ws.restoreSession() },
        Command("关闭文件夹") { ws.useFolder(null) }
    )
    else -> ws.active?.let { documentCommands(it, name) } ?: listOf(Command("设置…", "Ctrl+,", ws::settings))
}

private fun documentCommands(e: Editor, name: String): List<Command> = when (name) {
    "编辑" -> editCommands(e)
    "选择" -> listOf(
        Command("向上添加光标", "Ctrl+Alt+↑") { e.doc.addVertical(-1) },
        Command("向下添加光标", "Ctrl+Alt+↓") { e.doc.addVertical(1) },
        Command("添加下一处匹配", "Ctrl+Alt+D") { e.doc.selectOccurrences(false) },
        Command("选择全部匹配", "Ctrl+F2") { e.doc.selectOccurrences(true) },
        Command("移除其他光标", "Esc") { e.doc.clearSelection() }
    )
    "行" -> listOf(
        Command("选择整行", "Ctrl+L") { e.doc.selectCurrentLine() },
        Command("在上方插入行", "Ctrl+Shift+Enter") { e.doc.insertLine(true) },
        Command("在下方插入行", "Ctrl+Enter") { e.doc.insertLine(false) },
        Command("增加缩进", "Tab") { e.doc.lines(LineAction.Indent) },
        Command("减少缩进", "Shift+Tab") { e.doc.lines(LineAction.Outdent) },
        Command("切换行注释", "Ctrl+/") { e.doc.lines(LineAction.Comment) },
        Command("切换块注释", "Shift+Alt+A") { e.doc.transform(Transform.Block) },
        Command("复制到上一行", "Shift+Alt+↑") { e.doc.lines(LineAction.CopyUp) },
        Command("复制到下一行", "Ctrl+D") { e.doc.lines(LineAction.Duplicate) },
        Command("删除行", "Ctrl+Shift+L") { e.doc.lines(LineAction.Delete) },
        Command("向上移动", "Alt+↑") { e.doc.lines(LineAction.Up) },
        Command("向下移动", "Alt+↓") { e.doc.lines(LineAction.Down) }
    )
    "转换" -> Transform.entries.filter { it != Transform.Block }.map { action ->
        Command(action.label) { e.doc.transform(action) }
    }
    "查看" -> listOf(
        Command("转到配对括号", "Ctrl+\\") { e.doc.jumpPair() },
        Command("折叠或展开作用域", "Ctrl+Shift+-") { e.doc.toggleFold() },
        Command("全部展开", "Ctrl+Shift+U") { e.doc.unfold() },
        Command("放大", "Ctrl++") { e.action(Action.Larger) },
        Command("缩小", "Ctrl+-") { e.action(Action.Smaller) },
        Command("恢复默认字号", "Ctrl+0", e::resetZoom),
        Command("设置…", "Ctrl+,") { e.action(Action.Settings) }
    )
    "代码" -> listOf(
        Command("关键词高亮…", "Ctrl+Shift+K") { e.configure(false) },
        Command("代码补全", "Ctrl+J") { e.language(Feature.COMPLETE) },
        Command("查看说明", "F1") { e.language(Feature.HOVER) },
        Command("转到定义", "F12") { e.language(Feature.DEFINITION) },
        Command("下一条诊断", "F8") { e.language(problem = true) },
        Command("启动或重启语言服务") { e.stopServer(); e.language() },
        Command("停止语言服务", run = e::stopServer),
        Command("语言服务器配置…") { e.configure(true) }
    )
    else -> emptyList()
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
private fun Status(e: Editor) {
    val file = e.doc.file
    val path = file.path
    val language = languageOf(path)
    val size = remember(file.size) {
        val digits = file.size.toString()
        buildString {
            for (i in digits.indices) {
                if (i > 0 && (digits.length - i) % 3 == 0) append(',')
                append(digits[i])
            }
            append(" B")
        }
    }
    Row(Modifier.fillMaxWidth().height(26.dp).background(Chrome).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        if (e.doc.secondary.isNotEmpty()) Label("${e.doc.secondary.size + 1} 个光标", color = Accent)
        Label(e.status, Modifier.weight(1f))
        e.code?.let { Label(it.badge, color = Accent) }
        Label(if (language == "plaintext") "纯文本" else language)
        Label(if (Appearance.current.wrap) "自动换行" else "不换行")
        Label("${e.zoom} sp")
        Label(size)
        Label(file.charset.name())
        Label(when (e.doc.eol) { "\r\n" -> "CRLF"; "\n" -> "LF"; else -> "CR" })
    }
}

@Composable
internal fun EditorWindow(ws: Workspace, trace: StartupTrace?) {
    val editor = ws.active
    LaunchedEffect(ws) {
        withFrameNanos {}
        withFrameNanos {}
        ws.monitor()
    }
    Column(Modifier.fillMaxSize().background(Chrome).onPreviewKeyEvent(ws::key).onKeyEvent { editor?.key(it, false) == true }) {
        Menus(ws, trace)
        Row(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp, start = 6.dp, end = 6.dp, bottom = 2.dp)) {
            AnimatedVisibility(ws.sidebar,
                enter = expandHorizontally(tween(165), expandFrom = Alignment.Start) + fadeIn(tween(110)),
                exit = shrinkHorizontally(tween(145), shrinkTowards = Alignment.Start) + fadeOut(tween(115))) {
                Row { Explorer(ws) }
            }
            Column(Modifier.weight(1f).fillMaxHeight().clip(Island).background(Color.White)) {
                AnimatedVisibility(editor != null,
                    enter = expandVertically(tween(140), expandFrom = Alignment.Top) + fadeIn(tween(120)),
                    exit = shrinkVertically(tween(140), shrinkTowards = Alignment.Top) + fadeOut(tween(100))) {
                    TabStrip(ws, trace)
                }
                if (editor == null) EmptyWorkspace(ws, trace)
                else key(editor) { EditorContent(editor, trace) }
            }
        }
        if (editor != null) Status(editor) else Spacer(Modifier.height(4.dp))
    }
    if (ws.changing && ws.panel == null) {
        DialogWindow(onCloseRequest = {}, title = "工作区", resizable = false,
            state = rememberDialogState(width = 320.dp,height = 114.dp)) {
            Box(Modifier.fillMaxSize().background(Paper), contentAlignment = Alignment.Center) {
                Label("正在处理文件…")
            }
        }
    }
    ws.prompt?.let { EditorDialog(ws, it) }
    ws.panel?.let { WorkspacePanel(ws, it) }
}

@Composable
private fun ColumnScope.EditorContent(editor: Editor, trace: StartupTrace?) {
    if (editor.external) Row(Modifier.fillMaxWidth().padding(5.dp, 3.dp).controlSurface(Color(0xFFFFF2D7)), verticalAlignment = Alignment.CenterVertically) {
        Label("磁盘文件已更改或移除", Modifier.weight(1f).padding(start = 10.dp))
        ButtonText("重新加载") { editor.workspace.reload(editor) }
        ButtonText("稍后提醒") { editor.external = false }
    }
    if (editor.search) SearchBar(editor)
    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
    UnifiedTextBox(editor, Modifier.weight(1f).fillMaxWidth(), trace)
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
