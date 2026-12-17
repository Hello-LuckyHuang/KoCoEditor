package com.helloluckyhuang.mytextediter.ui

import com.helloluckyhuang.mytextediter.editor.analysis.atBody
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.editor.DocumentState
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.text.column
import com.helloluckyhuang.mytextediter.text.Encoding
import com.helloluckyhuang.mytextediter.ui.components.*
import java.nio.charset.Charset
import java.nio.file.Path
import com.helloluckyhuang.mytextediter.workspace.Workspace
import com.helloluckyhuang.mytextediter.settings.Appearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val languages = linkedMapOf(
    "plaintext" to "纯文本", "c" to "C", "cpp" to "C++", "csharp" to "C#", "css" to "CSS",
    "dart" to "Dart", "go" to "Go", "html" to "HTML", "ini" to "INI", "java" to "Java",
    "javascript" to "JavaScript", "javascriptreact" to "JavaScript JSX", "json" to "JSON",
    "jsonc" to "JSONC", "kotlin" to "Kotlin", "log" to "Log", "lua" to "Lua",
    "markdown" to "Markdown", "php" to "PHP", "powershell" to "PowerShell", "python" to "Python",
    "rust" to "Rust", "shellscript" to "Shell", "sql" to "SQL", "swift" to "Swift",
    "toml" to "TOML", "typescript" to "TypeScript", "typescriptreact" to "TypeScript JSX",
    "xml" to "XML", "yaml" to "YAML"
)
private val endings = linkedMapOf("\r\n" to "CRLF", "\n" to "LF", "\r" to "CR")

private object AboveControl : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
        layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset(
        (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
        (anchorBounds.top - popupContentSize.height).coerceAtLeast(0)
    )
}

@Composable
private fun Item(description: String, active: Boolean = false, click: () -> Unit, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(Modifier.height(24.dp).choiceSurface(source, active, Selected)
        .semantics { contentDescription = description }
        .clickable(source, indication = null, role = Role.Button, onClick = click)
        .padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp), content = content)
}

@Composable
private fun Options(e: Editor, title: String, label: String, choices: () -> List<Command>) {
    var open by remember { mutableStateOf(false) }
    Box {
        Item(title, open, { if (!e.busy) open = true }) { Label(label, color = Muted) }
        if (!open) return@Box
        val commands = choices()
        var index by remember { mutableIntStateOf(commands.indexOfFirst { it.key == "✓" }.coerceAtLeast(0)) }
        val list = rememberLazyListState()
        fun close() { open = false; e.workspace.refocus() }
        fun choose(i: Int) { close(); if (!e.busy) commands[i].run() }
        Popup(popupPositionProvider = AboveControl, onDismissRequest = ::close,
            properties = PopupProperties(focusable = true), onPreviewKeyEvent = {
                if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                    Key.Escape -> { close(); true }
                    Key.Enter -> { choose(index); true }
                    Key.DirectionDown -> { index = (index + 1) % commands.size; true }
                    Key.DirectionUp -> { index = (index + commands.lastIndex) % commands.size; true }
                    else -> false
                }
            }) {
            Column(Modifier.width(214.dp).heightIn(max = 384.dp).controlSurface(Surface, Island, Line).padding(4.dp)) {
                Label(title, Modifier.padding(9.dp, 6.dp), Muted, true)
                Box {
                    LazyColumn(Modifier.padding(end = 9.dp), state = list) {
                        itemsIndexed(commands) { i, command ->
                            val source = remember { MutableInteractionSource() }
                            Row(Modifier.fillMaxWidth().height(27.dp).choiceSurface(source, index == i)
                                .clickable(source, indication = null) { choose(i) }.padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Label(command.name, Modifier.weight(1f))
                                Label(command.key, color = Accent)
                            }
                        }
                    }
                    VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).matchParentSize().wrapContentWidth(Alignment.End))
                }
            }
            LaunchedEffect(index) {
                if (list.layoutInfo.visibleItemsInfo.none { it.index == index && it.offset >= 0 &&
                        it.offset + it.size <= list.layoutInfo.viewportEndOffset }) list.scrollToItem(index)
            }
        }
    }
}

@Composable
private fun Breadcrumbs(e: Editor, modifier: Modifier) {
    val ws = e.workspace
    val file = e.path
    val root = ws.root
    val parts = remember(root, file) {
        generateSequence(file) { if (it == root) null else it.parent }.toList().asReversed()
    }
    Row(modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
        verticalAlignment = Alignment.CenterVertically) {
        if (file == null) Item("另存为", click = { e.save(true) }) { FileIcon(null); Label("未命名", color = Muted) }
        parts.forEachIndexed { i, path ->
            if (i > 0) Icon("chevron-right", Muted, Modifier.size(12.dp))
            Item(path.toString(), click = {
                if (root != null && path.startsWith(root)) {
                    ws.sidebar = true
                    if (path == root) ws.tree.selected = emptySet() else ws.tree.reveal(path)
                } else ws.tree.system(path, "reveal")
            }) {
                FileIcon(path, folder = path != file)
                Label(path.fileName?.toString() ?: path.toString(), Modifier.widthIn(max = 205.dp), Muted)
            }
        }
    }
}

private fun DocumentState.location(): String? {
    if (!loaded(caret)) return null
    val rows = sourcePage.rows
    val index = sourcePage.index(caret)
    var line = firstLine ?: return null
    for (i in 0 until index) {
        val row = rows[i]
        if (row.delimiter.isNotEmpty()) line += 1 + (folds.atBody(row.end)?.hidden ?: 0)
    }
    val row = rows[index]
    return if (row.continued) "第 $line 行" else "$line:" + (row.column(caret, file.charset) + 1)
}

@Composable
private fun PositionItem(e: Editor) {
    val doc = e.doc
    val position by remember(doc) { derivedStateOf { doc.location() } }
    var last by remember(doc, doc.caret) { mutableStateOf<String?>(null) }
    val current = position
    if (current != null) SideEffect { last = current }
    Item("转到行", click = { e.searchMode(line = true) }) {
        if (doc.secondary.isNotEmpty()) Label("×" + (doc.secondary.size + 1), color = Accent)
        else if (doc.end > doc.start) Label("(" + (doc.end - doc.start) + " B)", color = Muted)
        Label(current ?: last ?: "转到行", color = Muted)
    }
}

@Composable
private fun LockIcon(locked: Boolean) {
    Canvas(Modifier.size(16.dp)) {
        val u = size.width / 16
        val stroke = Stroke(1.4f * u)
        val color = if (locked) Accent else Muted
        drawRoundRect(color, Offset(2*u, 7*u), Size(10*u, 7*u), CornerRadius(1.8f*u), stroke)
        val left = if (locked) 4*u else 8*u
        drawArc(color, 180f, 180f, false, Offset(left, 1.5f*u), Size(6*u, 6*u), style = stroke)
        drawLine(color, Offset(left, 4.5f*u), Offset(left, 7*u), stroke.width)
        drawLine(color, Offset(left+6*u, 4.5f*u), Offset(left+6*u, (if (locked) 7 else 6)*u), stroke.width)
        drawLine(color, Offset(7*u, 9.5f*u), Offset(7*u, 11.5f*u), stroke.width)
    }
}

private fun checked(value: Boolean) = if (value) "✓" else ""

@Composable
internal fun StatusBar(ws: Workspace) {
    val e = ws.active
    val quiet = Appearance.current.quietNotifications
    Row(Modifier.fillMaxWidth().height(29.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (e != null) key(e.doc) { DocumentStatus(e) }
        }
        IconButton("terminal", "切换终端  Ctrl+`", ws.terminal.visible, onClick = ws.terminal::toggle)
        IconButton(if (quiet) "bell-off" else "bell", if (quiet) "关闭静默模式" else "开启静默模式", quiet) {
            ws.scope.launch {
                try {
                    Appearance.save(Appearance.current.change("quietNotifications", (!quiet).toString()))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { ws.message("无法保存静默设置：" + e.message.orEmpty()) }
            }
            ws.refocus()
        }
    }
}

@Composable
private fun DocumentStatus(e: Editor) {
    val doc = e.doc
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Breadcrumbs(e, Modifier.weight(1f))
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            e.code?.let { client ->
                Item("下一条诊断", click = { client.nextProblem() }) { Label(client.badge, color = Accent) }
            }
            PositionItem(e)
            Options(e, "换行符 · 保存时转换", endings.getValue(doc.eol)) {
                endings.map { (value, name) -> Command(name, checked(doc.eol == value)) {
                    doc.enqueue { if (!doc.readOnly) doc.eol = value else e.workspace.message("请先解除只读") }
                } }
            }
            Options(e, "编码 · 保存时转换", doc.outputEncoding.label) {
                listOf(Encoding(Charsets.UTF_8, 0), Encoding(Charsets.UTF_8, 3), Encoding(Charsets.UTF_16LE, 2),
                    Encoding(Charsets.UTF_16BE, 2), Encoding(Charset.forName("GBK"), 0)).map { format ->
                    Command(format.label, checked(doc.outputEncoding == format)) {
                        doc.enqueue { if (!doc.readOnly) doc.outputEncoding = format else e.workspace.message("请先解除只读") }
                    }
                }
            }
            Options(e, "语言模式", languages[doc.languageId] ?: doc.languageId) {
                listOf(Command("自动识别 · " + languages[languageOf(e.path)], checked(doc.languageOverride == null)) {
                    e.switchLanguage(null)
                }) + languages.map { (id, name) ->
                    Command(name, checked(doc.languageOverride == id)) { e.switchLanguage(id) }
                }
            }
            Options(e, "缩进", if (doc.indentUnit == "\t") "制表符" else doc.indentUnit.length.toString() + " 个空格") {
                listOf(2, 4, 8).map { n -> Command("$n 个空格", checked(doc.indentUnit.length == n)) {
                    doc.indentUnit = " ".repeat(n)
                } } + Command("制表符", checked(doc.indentUnit == "\t")) { doc.indentUnit = "\t" }
            }
            Item(if (doc.readOnly) "允许编辑" else "设为只读", doc.readOnly, {
                doc.enqueue { doc.readOnly = !doc.readOnly }
                e.workspace.refocus()
            }) { LockIcon(doc.readOnly) }
        }
    }
}
