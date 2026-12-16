package com.helloluckyhuang.mytextediter

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*

internal val InkColor = Color(0xFF203441)
internal val Accent = Color(0xFF006955)
internal val Line = Color(0xFFD5DFE2)
internal val Paper = Color(0xFFF3F7F8)

@Composable
internal fun Label(value: String, modifier: Modifier = Modifier, color: Color = InkColor, bold: Boolean = false) {
    BasicText(value, modifier, style = TextStyle(color = color, fontSize = 13.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun ButtonText(value: String, active: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hover by source.collectIsHoveredAsState()
    val down by source.collectIsPressedAsState()
    val bg = when {
        primary -> if (hover || down) Color(0xFF005948) else Accent
        active || down -> Color(0xFFC8DEEC)
        hover -> Color(0xFFDFEAF3)
        else -> Color.Transparent
    }
    Box(Modifier.height(27.dp).background(bg).hoverable(source)
        .clickable(source, indication = null, onClick = onClick).padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center) {
        Label(value, color = if (primary) Color.White else InkColor)
    }
}

@Composable
internal fun Field(state: TextFieldState, modifier: Modifier = Modifier,
                   multi: Boolean = false, submit: (() -> Unit)? = null) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(state,
        modifier.background(Color.White).border(1.dp, if (focused) Accent else Line)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && state.composition == null && submit != null) {
                    submit(); true
                } else false
            }.padding(horizontal = 7.dp, vertical = 5.dp),
        textStyle = TextStyle(color = InkColor, fontSize = 14.sp), cursorBrush = SolidColor(Accent),
        lineLimits = if (multi) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.SingleLine
    )
}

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
        Column(Modifier.width(238.dp).background(Color.White).border(1.dp, Line).padding(4.dp)) {
            commands.forEachIndexed { i, cmd ->
                val source = remember { MutableInteractionSource() }
                val hover by source.collectIsHoveredAsState()
                Row(Modifier.fillMaxWidth().height(28.dp)
                    .background(if (hover || selected == i) Color(0xFFDCEEF9) else Color.Transparent)
                    .hoverable(source).clickable(source, indication = null) { apply(cmd) }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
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
        Column(Modifier.background(Color.White).widthIn(200.dp, 480.dp).border(1.dp, Line).padding(3.dp)) {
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
private fun Menus(e: Editor) {
    var open by remember { mutableStateOf("") }
    val offset = with(androidx.compose.ui.platform.LocalDensity.current) { 27.dp.roundToPx() }
    Row(Modifier.fillMaxWidth().background(Color.White).padding(start = 3.dp)) {
        for (name in listOf("文件", "编辑", "选择", "行", "转换", "查看", "代码")) Box {
            ButtonText(name, open == name) { if (!e.busy) open = name }
            if (open == name) {
                val entries = remember(name, e.doc) { menuCommands(e, name) }
                CommandPopup(IntOffset(0, offset), entries) { open = ""; e.focus++ }
            }
        }
    }
}

private fun menuCommands(e: Editor, name: String): List<Command> = when (name) {
    "文件" -> listOf(
        Command("新建窗口", "Ctrl+N") { e.action(Action.New) },
        Command("打开…", "Ctrl+O") { e.action(Action.Open) },
        Command("保存", "Ctrl+S") { e.save() },
        Command("另存为…", "Ctrl+Shift+S") { e.save(true) },
        Command("关闭窗口", "Ctrl+W", e::close)
    )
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
    Column(Modifier.fillMaxWidth().background(Paper).padding(8.dp, 3.dp).onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown || e.jumping || input.composition != null) false
        else if (it.isAltPressed) e.key(it, false)
        else if (it.key == Key.Enter && it.isShiftPressed) { e.find(true); true } else false
    }) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Label(if (e.jumping) "行号" else "查找")
            Field(input, Modifier.width(218.dp).focusRequester(focus), submit = e::find)
            if (!e.jumping) {
                ButtonText("Aa", e.matchCase) { e.toggleSearchOption(Key.C) }
                ButtonText("全词", e.wholeWord) { e.toggleSearchOption(Key.W) }
                ButtonText(".*", e.regex) { e.toggleSearchOption(Key.R) }
                ButtonText("上一处") { e.find(true) }
            }
            ButtonText(if (e.jumping) "转到" else "下一处", onClick = e::find)
            if (!e.jumping) ButtonText("全选") { e.selectMatches() }
            ButtonText("关闭  Esc", onClick = e::hideSearch)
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
    Row(Modifier.fillMaxWidth().height(26.dp).background(Color(0xFFEDF3F5)).padding(horizontal = 12.dp),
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
internal fun EditorWindow(editor: Editor, trace: StartupTrace?) {
    Column(Modifier.fillMaxSize().background(Color.White).onKeyEvent { editor.key(it, false) }) {
        Menus(editor)
        Box(Modifier.fillMaxWidth().height(39.dp)) {
            EditorToolbar(editor.busy, trace?.let { clock -> { clock.painted(true) } }, editor::action)
        }
        if (editor.search) SearchBar(editor)
        Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
        UnifiedTextBox(editor, Modifier.weight(1f).fillMaxWidth(), trace)
        editor.help?.let { message ->
            Row(Modifier.fillMaxWidth().background(Paper).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Label("语言服务", Modifier.weight(1f), Accent, true)
                ButtonText("关闭  Esc") { editor.help = null; editor.focus++ }
            }
            androidx.compose.foundation.text.selection.SelectionContainer {
                BasicText(message, Modifier.fillMaxWidth().heightIn(max = 128.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                    style = TextStyle(color = InkColor, fontSize = 14.sp))
            }
        }
        Status(editor)
    }
    editor.prompt?.let { EditorDialog(editor, it) }
}
