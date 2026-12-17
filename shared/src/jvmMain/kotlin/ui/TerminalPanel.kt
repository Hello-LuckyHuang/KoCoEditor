package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import androidx.compose.foundation.text.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.*
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.terminal.*
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.ui.editor.ScrollTrack
import com.jediterm.terminal.TerminalColor
import com.jediterm.terminal.TextStyle.Option
import com.jediterm.terminal.util.CharUtils
import com.jediterm.terminal.CursorShape
import kotlinx.coroutines.delay
import java.awt.Cursor
import kotlin.math.*

@Composable
internal fun TerminalPanel(ws: Workspace, limit: Dp) {
    val panel = ws.terminal
    val density = LocalDensity.current.density
    // ConPTY/JediTerm require at least two rows, including at the largest font size.
    val minimum = 44f + 2 * with(LocalDensity.current) { ((Appearance.current.terminalSize.toIntOrNull() ?: 12).coerceIn(8, 32) + 7).sp.toDp().value }
    val minHeight = max(96f, minimum)
    val h = panel.height.coerceIn(minHeight, limit.value.coerceAtLeast(minHeight))
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val dragging by interaction.collectIsDraggedAsState()
    val cursor = remember { PointerIcon(Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)) }
    Box(Modifier.fillMaxWidth().height(7.dp).pointerHoverIcon(cursor).hoverable(interaction)
        .draggable(rememberDraggableState { delta ->
            panel.height = (panel.height - delta / density).coerceIn(minHeight, limit.value.coerceAtLeast(minHeight))
        }, Orientation.Vertical, interactionSource = interaction, onDragStarted = { panel.height = h }),
        contentAlignment = Alignment.Center) {
        if (hovered || dragging) Box(Modifier.fillMaxWidth().height(2.dp).background(Accent))
    }
    Box(Modifier.fillMaxWidth().height(h.dp)) { EditorPanes(ws, ws.groups.bottom, null) }
}

@Composable
internal fun TerminalContent(panel: TerminalPanelState, session: TerminalSession) {
    Column(Modifier.fillMaxSize().background(EditorSurface)) {
        Row(Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, top = 4.dp, bottom = 4.dp)) {
            TerminalGrid(panel, session, Modifier.weight(1f).fillMaxHeight())
            val frame = session.screen
            if (frame.history > 0) ScrollTrack(true, { 1.0 - frame.back.toDouble() / frame.history },
                { frame.lines.size.toDouble() / (frame.history + frame.lines.size) }) { fraction, _ ->
                session.scrollTo(((1 - fraction) * frame.history).roundToInt())
            } else Spacer(Modifier.width(14.dp))
        }
        if (session.status.isNotEmpty()) Label(session.status, Modifier.fillMaxWidth().padding(8.dp, 3.dp), Muted)
    }
}

private val colors = intArrayOf(0x202329, 0xe06c75, 0x98c379, 0xe5c07b, 0x61afef, 0xc678dd, 0x56b6c2, 0xabb2bf,
    0x777e8b, 0xff858d, 0xb0db88, 0xffda8b, 0x82c5ff, 0xdc95fa, 0x74d9e5, 0xf3f6fa)
private val lightColors = intArrayOf(0x202329, 0xb32937, 0x247335, 0x936000, 0x135da7, 0x8a389e, 0x067482, 0x596370,
    0x747982, 0xd33342, 0x288442, 0x9b6d00, 0x246cc1, 0x9b42b0, 0x007e83, 0x27323f)

private fun TerminalColor?.resolve(default: Color, dark: Boolean): Color {
    if (this == null) return default
    if (!isIndexed) return Color(toColor().rgb)
    val n = colorIndex
    if (n in 0..15) return Color((if (dark) colors else lightColors)[n] or 0xff000000.toInt())
    if (n >= 232) {
        val v = (8 + (n - 232) * 10).coerceIn(0,255)
        return Color(v,v,v)
    }
    fun channel(i: Int) = if (i == 0) 0 else 55 + i * 40
    return Color(channel((n - 16) / 36), channel((n - 16) / 6 % 6), channel((n - 16) % 6))
}

internal fun Screen.render(fg: Color, bg: Color, dark: Boolean) = buildAnnotatedString {
    lines.forEachIndexed { i, line ->
        if (i != 0) append('\n')
        for (entry in line.entries) {
            val s = entry.style
            val ink = if (s.foreground === TerminalColor.WHITE) fg else s.foreground.resolve(fg, dark)
            val paper = if (s.background === TerminalColor.BLACK) bg else s.background.resolve(bg, dark)
            val inverse = s.hasOption(Option.INVERSE)
            val span = SpanStyle(
                color = if (inverse) paper else ink,
                background = if (inverse) ink else paper,
                fontWeight = if (s.hasOption(Option.BOLD)) FontWeight.Bold else null,
                textDecoration = if (s.hasOption(Option.UNDERLINED)) TextDecoration.Underline else null)
            withStyle(span) {
                if (entry.isNul || s.hasOption(Option.HIDDEN)) append(" ".repeat(entry.length))
                else for (c in entry.text.toString()) if (c != CharUtils.DWC) append(if (c == '\u0000') ' ' else c)
            }
        }
    }
}

internal fun Screen.copyText(text: String, selection: TextRange): String = buildString {
    val start = selection.min.coerceAtMost(text.length)
    val end = selection.max.coerceAtMost(text.length)
    var row = 0
    for (i in 0 until start) if (text[i] == '\n') row++
    for (i in start until end) {
        if (text[i] != '\n') append(text[i])
        else if (!lines[row++].isWrapped) {
            while (endsWith(' ')) deleteCharAt(lastIndex)
            append('\n')
        }
    }
    while (endsWith(' ')) deleteCharAt(lastIndex)
}

internal fun keySequence(key: Key, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false): String? {
    val code = key.nativeKeyCode
    if (ctrl && !alt && code in 65..90) return (code - 64).toChar().toString()
    val mod = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
    val prefix = if (mod == 1) "\u001b[" else "\u001b[1;$mod"
    fun tilde(n: Int) = "\u001b[" + n + (if (mod == 1) "~" else ";$mod~")
    return when (key) {
        Key.Enter, Key.NumPadEnter -> "\r"
        Key.Backspace -> if (ctrl) "\u0017" else "\u007f"
        Key.Tab -> if (shift) "\u001b[Z" else "\t"
        Key.Escape -> "\u001b"
        Key.DirectionUp -> prefix + "A"
        Key.DirectionDown -> prefix + "B"
        Key.DirectionRight -> prefix + "C"
        Key.DirectionLeft -> prefix + "D"
        Key.MoveHome -> prefix + "H"
        Key.MoveEnd -> prefix + "F"
        Key.Delete -> tilde(3)
        Key.Insert -> tilde(2)
        Key.PageUp -> tilde(5)
        Key.PageDown -> tilde(6)
        else -> when (code) {
            in 112..115 -> (if (mod == 1) "\u001bO" else prefix) + "PQRS"[code - 112]
            in 116..123 -> tilde(listOf(15,17,18,19,20,21,23,24)[code - 116])
            else -> null
        }
    }
}

internal class TerminalMetrics(measurer: TextMeasurer, style: TextStyle) {
    private val sample = measurer.measure("M".repeat(60), style, softWrap = false)
    val cell = sample.getLineRight(0) / 60
    val height = max(sample.size.height, measurer.measure("Mg中文", style).size.height)
    fun rows(pixels: Int) = (pixels / height).coerceIn(2, 200)
    fun top(row: Int) = row * height
}

internal class TerminalRow(val start: Int, val layout: TextLayoutResult) {
    fun cursorLeft(line: com.jediterm.terminal.model.TerminalLine, column: Int, cell: Float): Float {
        // The buffer counts the trailing DWC cell, while Compose indexes visible UTF-16.
        val raw = line.text
        var offset = column.coerceAtLeast(0)
        for (i in 0 until min(column, raw.length)) if (raw[i] == CharUtils.DWC) offset--
        val end = layout.layoutInput.text.length
        return layout.getCursorRect(offset.coerceAtMost(end)).left + max(0, offset - end) * cell
    }
}

internal fun measureTerminalRows(text: AnnotatedString, measurer: TextMeasurer, style: TextStyle): List<TerminalRow> {
    val result = ArrayList<TerminalRow>()
    var start = 0
    while (start <= text.length) {
        val end = text.text.indexOf('\n', start).let { if (it < 0) text.length else it }
        val layout = measurer.measure(text.subSequence(start, end), style, softWrap = false, maxLines = 1)
        result.add(TerminalRow(start, layout))
        start = end + 1
    }
    return result
}

internal fun DrawScope.drawTerminalRows(rows: List<TerminalRow>, metrics: TerminalMetrics) {
    rows.forEachIndexed { index, row ->
        val top = metrics.top(index).toFloat()
        clipRect(top = top, bottom = top + metrics.height) {
            drawText(row.layout, topLeft = Offset(0f, top + (metrics.height - row.layout.size.height) / 2))
        }
    }
}

internal fun DrawScope.drawTerminalCursor(color: Color, x: Int, y: Int, width: Int, height: Int) {
    drawRect(color, Offset(x.toFloat(), y.toFloat()), Size(width.toFloat(), height.toFloat()))
}

@Suppress("DEPRECATION")
@Composable
@OptIn(ExperimentalTextApi::class)
private fun TerminalGrid(panel: TerminalPanelState, session: TerminalSession, modifier: Modifier) {
    val screen = session.screen
    val fg = InkColor
    val bg = EditorSurface
    val dark = Palette.dark
    val output = remember(screen, fg, bg, dark) { screen.render(fg, bg, dark) }
    val font = (Appearance.current.terminalSize.toIntOrNull() ?: 12).coerceIn(8, 32)
    val settings = Appearance.current
    val name = settings.terminalFont.trim().trim('"').takeUnless { it.isBlank() || it == "跟随编辑器" } ?: settings.font
    val family = remember(name) {
        runCatching {
            if ('\\' in name || '/' in name) FontFamily(androidx.compose.ui.text.platform.Font(java.io.File(name)))
            else FontFamily(name)
        }.getOrDefault(FontFamily.Monospace)
    }
    val weight = (settings.terminalWeight.toIntOrNull() ?: settings.weight.toIntOrNull() ?: 400).coerceIn(100, 900)
    val style = TextStyle(fontFamily = family, fontWeight = FontWeight(weight), fontSize = font.sp, lineHeight = (font + 5).sp,
        textDirection = TextDirection.Ltr, color = fg)
    val measure = rememberTextMeasurer(cacheSize = 256)
    val metrics = remember(measure, style) { TerminalMetrics(measure, style) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(viewport, metrics) {
        if (viewport.width > 0 && viewport.height > 0)
            session.resize((viewport.width / metrics.cell).toInt().coerceIn(10, 600), metrics.rows(viewport.height))
    }
    var input by remember { mutableStateOf(TextFieldValue()) }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf<IntOffset?>(null) }
    var selection by remember { mutableStateOf(TextRange.Zero) }
    fun copy(keep: Boolean = false) {
        if (selection.collapsed) return
        clipboard.setText(AnnotatedString(screen.copyText(output.text, selection)))
        if (!keep) selection = TextRange.Zero
    }
    val latestCopy by rememberUpdatedState(::copy)
    fun paste() { if (!session.ended) clipboard.getText()?.text?.let(session::paste) }
    LaunchedEffect(panel.focus) {
        if (panel.requested === session) {
            withFrameNanos { }
            if (panel.requested === session) focus.requestFocus()
        }
    }
    DisposableEffect(session) {
        session.display(true)
        onDispose {
            session.display(false)
            if (panel.focusedSession === session) panel.focusedSession = null
        }
    }
    val selected = if (selection.collapsed || selection.max > output.length) output else buildAnnotatedString {
        append(output)
        addStyle(SpanStyle(background = Color(0x885488BC)), selection.min, selection.max)
    }
    val rows = remember(selected, measure, style) { measureTerminalRows(selected, measure, style) }
    val activeRows by rememberUpdatedState(rows)
    fun hit(position: Offset): Int {
        val visible = activeRows
        val row = visible[(position.y / metrics.height).toInt().coerceIn(0, visible.lastIndex)]
        return row.start + row.layout.getOffsetForPosition(Offset(position.x, row.layout.size.height / 2f))
    }
    val cursor = Accent
    val shape = session.programCursor
    val blink = shape?.isBlinking ?: settings.terminalBlink
    val blinkOn = remember { mutableStateOf(true) }
    LaunchedEffect(focused, blink, screen.x, screen.y, session.ended) {
        blinkOn.value = true
        if (focused && blink && screen.y >= 0 && !session.ended) while (true) {
            delay(530)
            blinkOn.value = !blinkOn.value
        }
    }
    Box(modifier.clipToBounds().onSizeChanged { viewport = it }.pointerHoverIcon(PointerIcon.Text)
        .onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || input.composition != null) false
            else when {
                e.isCtrlPressed && e.key == Key.Insert -> { copy(); true }
                e.isCtrlPressed && !e.isAltPressed && e.key == Key.C && (!selection.collapsed || e.isShiftPressed) -> { copy(); true }
                e.isCtrlPressed && !e.isAltPressed && e.key == Key.V || e.isShiftPressed && e.key == Key.Insert -> { paste(); true }
                e.isShiftPressed && e.key == Key.PageUp -> { session.scroll(screen.lines.size); true }
                e.isShiftPressed && e.key == Key.PageDown -> { session.scroll(-screen.lines.size); true }
                else -> keySequence(e.key, e.isCtrlPressed, e.isAltPressed, e.isShiftPressed)?.let { selection = TextRange.Zero; session.write(it); true } ?: false
            }
        }) {
        val caretWidth = with(LocalDensity.current) { 1.dp.roundToPx().coerceAtLeast(1) }
        val caretRow = screen.lines.getOrNull(screen.y)
        val left = if (caretRow == null) 0f else rows[screen.y].cursorLeft(caretRow, screen.x, metrics.cell)
        val x = left.roundToInt().coerceIn(0, max(0, viewport.width - caretWidth))
        val y = metrics.top(screen.y.coerceAtLeast(0))
        val rowHeight = with(LocalDensity.current) { metrics.height.toDp() }
        Canvas(Modifier.fillMaxSize()) { drawTerminalRows(rows, metrics) }
        BasicTextField(input, onValueChange = { next ->
            // Forward commits before the next key event (notably Enter), leaving IME preedit local.
            if (next.composition == null && next.text.isNotEmpty()) {
                selection = TextRange.Zero
                session.write(next.text)
                input = TextFieldValue()
            } else input = next
        }, modifier = Modifier.offset { IntOffset(x, y) }.width(160.dp).height(rowHeight)
            .focusRequester(focus).onFocusChanged {
                focused = it.isFocused
                if (focused) panel.focusedSession = session
                else if (panel.focusedSession === session) panel.focusedSession = null
            },
            textStyle = style, cursorBrush = SolidColor(if (input.composition == null) Color.Transparent else cursor),
            singleLine = true, readOnly = session.ended)
        Canvas(Modifier.fillMaxSize().pointerInput(session, metrics) {
            awaitPointerEventScope {
                var anchor = 0
                var selecting = false
                while (true) {
                    val event = awaitPointerEvent()
                    val p = event.changes.firstOrNull() ?: continue
                    when {
                        event.type == PointerEventType.Scroll -> {
                            session.scroll((-p.scrollDelta.y * 3).roundToInt())
                            selection = TextRange.Zero
                            p.consume()
                        }
                        event.type == PointerEventType.Press -> {
                            if (panel.requested !== session) panel.select(session)
                            focus.requestFocus()
                            anchor = hit(p.position)
                            selecting = event.buttons.isPrimaryPressed
                            if (event.buttons.isSecondaryPressed) {
                                if (event.keyboardModifiers.isAltPressed || Appearance.current.terminalRightClick != "复制或粘贴")
                                    menu = IntOffset(p.position.x.roundToInt(), p.position.y.roundToInt())
                                else if (selection.collapsed) paste() else latestCopy(false)
                            } else if (selecting) selection = TextRange(anchor)
                            p.consume()
                        }
                        event.type == PointerEventType.Release && selecting -> {
                            selecting = false
                            if (Appearance.current.terminalCopy && !selection.collapsed) latestCopy(true)
                            p.consume()
                        }
                        p.pressed && event.buttons.isPrimaryPressed -> {
                            selection = TextRange(anchor, hit(p.position))
                            p.consume()
                        }
                    }
                }
            }
        }) {
            if (focused && blinkOn.value && caretRow != null && !session.ended && input.composition == null) {
                val kind = when (shape) {
                    CursorShape.BLINK_BLOCK, CursorShape.STEADY_BLOCK -> "方块"
                    CursorShape.BLINK_VERTICAL_BAR, CursorShape.STEADY_VERTICAL_BAR -> "竖线"
                    CursorShape.BLINK_UNDERLINE, CursorShape.STEADY_UNDERLINE -> "下划线"
                    null -> settings.terminalCursor
                }
                val width = metrics.cell.roundToInt()
                when (kind) {
                    "竖线" -> drawTerminalCursor(cursor, x, y, caretWidth, metrics.height)
                    "下划线" -> drawTerminalCursor(cursor, x, y + metrics.height - caretWidth, width, caretWidth)
                    else -> drawTerminalCursor(cursor.copy(alpha = .55f), x, y, width, metrics.height)
                }
            }
        }
        menu?.let { at ->
            CommandPopup(at, buildList {
                add(Command("复制", "Ctrl+Shift+C") { copy() })
                if (!session.ended) add(Command("粘贴", "Ctrl+Shift+V", ::paste))
                add(Command("全选当前屏幕") {
                    selection = TextRange(0, output.length)
                    if (settings.terminalCopy) copy(true)
                })
                if (session.restored == null) add(Command("清除滚动历史") { session.clearHistory() })
            }) { menu = null; focus.requestFocus() }
        }
    }
}
