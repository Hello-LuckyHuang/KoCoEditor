package com.helloluckyhuang.mytextediter.ui.editor

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import com.helloluckyhuang.mytextediter.app.Action
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.editor.DocumentState
import com.helloluckyhuang.mytextediter.editor.LineAction
import com.helloluckyhuang.mytextediter.editor.insertLine
import com.helloluckyhuang.mytextediter.editor.layout.WrapLayout
import com.helloluckyhuang.mytextediter.editor.lines
import com.helloluckyhuang.mytextediter.editor.newLine
import com.helloluckyhuang.mytextediter.editor.typeText
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.CommandPopup
import com.helloluckyhuang.mytextediter.ui.CompletionPopup
import com.helloluckyhuang.mytextediter.ui.editCommands
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlin.math.*

private fun DocumentState.editKey(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown || event.isAltPressed || locked) return false
    when (event.key) {
        Key.Backspace -> erase(true, event.isCtrlPressed)
        Key.Delete -> erase(false, event.isCtrlPressed)
        Key.Tab -> lines(if (event.isShiftPressed) LineAction.Outdent else LineAction.Indent, tab = true)
        Key.Enter, Key.NumPadEnter -> if (event.isCtrlPressed) insertLine(event.isShiftPressed) else newLine()
        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
        Key.MoveHome, Key.MoveEnd, Key.PageUp, Key.PageDown -> navigate(event.key, event.isShiftPressed, event.isCtrlPressed)
        else -> return false
    }
    return true
}

// The input session contains only the composing syllable, never a second copy
// of the file. Its baseline and Windows IME candidate window follow the caret.
@Composable
@OptIn(ExperimentalTextApi::class)
private fun InputSession(doc: DocumentState, lines: SkiaLines, focus: FocusRequester, focused: (Boolean) -> Unit) {
    val input = remember(doc) { TextFieldState() }
    val density = LocalDensity.current
    // Windows IMEs can report the same committed text for multiple selection
    // changes. Drain the current buffer once, after the composing range closes.
    LaunchedEffect(doc, input) {
        snapshotFlow { input.composition == null && input.text.isNotEmpty() }.collect { ready ->
            if (ready && input.composition == null) {
                val committed = input.text.toString()
                input.edit { replace(0, length, "") }
                doc.typeText(committed)
            }
        }
    }
    BasicTextField(
        state = input,
        modifier = Modifier.offset {
            val (x, y) = lines.caretXY(doc)
            IntOffset(x.coerceIn(0, maxOf(0, doc.width - 5)), y.coerceIn(0, maxOf(0, doc.height - lines.lineHeight)))
        }.width(260.dp).height(with(density) { lines.lineHeight.toDp() })
            .focusRequester(focus).onFocusChanged { focused(it.isFocused) }
            .onPreviewKeyEvent { input.composition == null && doc.editKey(it) },
        textStyle = TextStyle(
            fontFamily = remember(Appearance.current.font) { FontFamily(Appearance.current.font) },
            color = Color(0xFF006955),
            fontSize = with(density) { lines.size.toSp() }, background = Color.White
        ), lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(Color.Transparent), readOnly = doc.locked
    )
}

@Composable
@Suppress("DEPRECATION")
internal fun UnifiedTextBox(editor: Editor, modifier: Modifier, trace: StartupTrace?) {
    val doc = editor.doc
    // A frame callback alone can run before the initial draw. Wait for the
    // actual highlighted document, then let the window finish that frame.
    val firstPaint = remember(doc) { CompletableDeferred<Unit>() }
    LaunchedEffect(doc) {
        firstPaint.await()
        withFrameNanos {}
        doc.enableFeatures()
    }
    val density = LocalDensity.current
    val size = with(density) { editor.zoom.sp.toPx() }
    val syntax = remember(editor.path, editor.keywords) { Syntax(languageOf(editor.path), editor.keywords) }
    val settings = Appearance.current
    val occurrences = if (doc.featuresReady) rememberOccurrences(doc, editor.code, settings) else null
    val lines = remember(doc, syntax, size, density, settings) {
        SkiaLines(size, density.density, syntax, settings.font)
    }
    DisposableEffect(lines) { onDispose { doc.detach(lines); lines.close() } }
    val focus = remember { FocusRequester() }
    val clipboard = LocalClipboardManager.current
    var active by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf<IntOffset?>(null) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var auto by remember { mutableIntStateOf(0) }
    // Avoid shifting the whole editor back and forth at byte-count boundaries.
    var reservedDigits by remember(doc) { mutableIntStateOf(doc.file.size.toString().length + 1) }
    val digits = doc.file.size.toString().length
    SideEffect { if (digits > reservedDigits) reservedDigits = digits }
    val gutter = with(density) {
        maxOf(64.dp.roundToPx(), reservedDigits * 7.2.dp.roundToPx() + 38.dp.roundToPx())
    }
    fun measure(view: IntSize) {
        if (view.width > 0 && (!doc.uses(lines) || doc.width != view.width ||
                doc.height != view.height || doc.gutter != gutter)) {
            val wrap = if (settings.wrap) {
                val right = with(density) { 10.dp.roundToPx() }
                WrapLayout(settings.font, size, max(lines.cell, view.width - gutter - right))
            } else null
            doc.resize(view.width, view.height, gutter, lines.lineHeight, lines.cell, lines, wrap)
        }
    }
    SideEffect {
        doc.writeClipboard = { clipboard.setText(AnnotatedString(it)) }
        doc.readClipboard = { clipboard.getText()?.text }
        measure(viewport)
    }

    LaunchedEffect(doc, editor.focus, editor.search, editor.prompt) {
        if (!editor.search && editor.prompt == null) focus.requestFocus()
    }
    LaunchedEffect(doc, active, doc.blinkKey) {
        visible = true
        while (active) { delay(530); visible = !visible }
    }
    LaunchedEffect(doc, auto) {
        while (auto != 0) { delay(45); if (auto != 0) doc.autoSelect(auto < 0, abs(auto)) }
    }
    val motion = doc.foldMotion
    LaunchedEffect(doc, motion) {
        if (motion == null) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (doc.foldMotion === motion) {
            val t = withFrameNanos { ((it - start) / 150_000_000f).coerceIn(0f, 1f) }
            if (doc.foldMotion !== motion) break
            motion.progress = t * t * (3f - 2f * t)
            if (t >= 1f) doc.finishFold()
        }
    }
    var pointer by remember(lines) { mutableStateOf(Offset.Unspecified) }
    val hoveredSticky by remember(lines) {
        derivedStateOf { if (pointer.isSpecified) lines.stickyIndex(pointer) else -1 }
    }
    val hoveredFold by remember(lines) {
        derivedStateOf { if (pointer.isSpecified) lines.foldAt(pointer) else null }
    }
    val overAction = hoveredSticky >= 0 || hoveredFold != null
    LaunchedEffect(doc, doc.animating) {
        var last = 0L
        while (doc.animating) withFrameNanos { now ->
            doc.tick(if (last == 0L) 12.0 else (now - last) / 1e6)
            last = now
        }
    }
    Column(modifier.background(Color.White)) {
        Row(Modifier.weight(1f)) {
            Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()
                .onSizeChanged { viewport = it; measure(it) }
                .onPreviewKeyEvent { editor.key(it, active) }) {
                Canvas(Modifier.fillMaxSize()) {
                    if (doc.uses(lines)) {
                        drawIntoCanvas {
                            lines.draw(it.skiaCanvas, doc, active && visible, editor.code?.problems.orEmpty(), hoveredSticky, hoveredFold, occurrences?.value)
                        }
                        trace?.painted(false)
                        if (!firstPaint.isCompleted) firstPaint.complete(Unit)
                    }
                }
                InputSession(doc, lines, focus) { active = it }
                // The editor owns selection and scrolling across page boundaries.
                Box(Modifier.fillMaxSize().pointerHoverIcon(if (overAction) PointerIcon.Hand else PointerIcon.Text).pointerInput(doc, lines) {
                    var down = false
                    var rectangle = false
                    var lastClick = 0L
                    var lastPoint = Offset.Zero
                    var clicks = 0
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull() ?: continue
                            val pos = c.position
                            pointer = if (e.type == PointerEventType.Exit) Offset.Unspecified else pos
                            when (e.type) {
                                PointerEventType.Press -> {
                                    focus.requestFocus()
                                    editor.code?.dismiss()
                                    if (e.buttons.isSecondaryPressed) {
                                        menu = IntOffset(pos.x.roundToInt(), pos.y.roundToInt())
                                    } else if (e.buttons.isPrimaryPressed) {
                                        val slot = lines.stickyIndex(pos)
                                        val sticky = lines.stickyPath(slot)
                                        val fold = lines.foldAt(pos)?.header
                                        if (sticky != null || fold != null) {
                                            down = false
                                            auto = 0
                                            clicks = 0
                                            if (sticky != null) doc.jumpSticky(sticky)
                                            else if (fold != null) doc.toggleFold(fold)
                                            c.consume()
                                            continue
                                        }
                                        rectangle = e.keyboardModifiers.isAltPressed && e.keyboardModifiers.isShiftPressed
                                        if (e.keyboardModifiers.isAltPressed) {
                                            down = rectangle
                                            clicks = 0
                                            lastPoint = pos
                                            val x = pos.x.roundToInt()
                                            val y = pos.y.roundToInt()
                                            if (rectangle) doc.columnDrag(x, y, x, y) else doc.toggleCursor(x, y)
                                            c.consume()
                                            continue
                                        }
                                        clicks = if (c.uptimeMillis - lastClick < 450 && (pos - lastPoint).getDistance() < 5*density.density)
                                            clicks % 3 + 1 else 1
                                        down = clicks == 1
                                        lastClick = c.uptimeMillis
                                        lastPoint = pos
                                        doc.place(pos.x.roundToInt(), pos.y.roundToInt(), e.keyboardModifiers.isShiftPressed, clicks)
                                    }
                                    c.consume()
                                }
                                PointerEventType.Move -> if (down && e.buttons.isPrimaryPressed) {
                                    val y = pos.y.toInt()
                                    if (rectangle) {
                                        doc.columnDrag(lastPoint.x.roundToInt(), lastPoint.y.roundToInt(), pos.x.roundToInt(), y)
                                        c.consume()
                                        continue
                                    }
                                    auto = when {
                                        y < 0 -> max(-8, y / lines.lineHeight - 1)
                                        y >= doc.height -> min(8, (y - doc.height) / lines.lineHeight + 1)
                                        else -> 0
                                    }
                                    doc.place(pos.x.toInt(), y, true, 1)
                                    c.consume()
                                }
                                PointerEventType.Release -> { down = false; auto = 0; c.consume() }
                                PointerEventType.Scroll -> {
                                    val delta = c.scrollDelta
                                    if (e.keyboardModifiers.isCtrlPressed && delta.y != 0f) {
                                        editor.action(if (delta.y < 0) Action.Larger else Action.Smaller)
                                    } else if (e.keyboardModifiers.isShiftPressed || abs(delta.x) > abs(delta.y)) {
                                        val amount = if (delta.x != 0f) delta.x else delta.y
                                        doc.scrollX(doc.horizontal + (amount * lines.cell * 7).roundToInt())
                                    } else doc.enqueue { doc.scroll(delta.y.toDouble() * 3.0) }
                                    c.consume()
                                }
                            }
                        }
                    }
                })
                menu?.let { at ->
                    CommandPopup(at, editCommands(editor)) { menu = null; focus.requestFocus() }
                }
                val language = editor.code
                if (language != null && language.choices.isNotEmpty()) {
                    val (x, y) = lines.caretXY(doc)
                    CompletionPopup(language, IntOffset(max(0, x), max(0, y + lines.lineHeight)))
                }
            }
            ScrollTrack(true, { doc.fraction }, { doc.extent }, doc::drag)
        }
        if (!settings.wrap) Box(Modifier.fillMaxWidth().padding(end = 14.dp)) {
            ScrollTrack(false, { doc.horizontal.toDouble() / max(1, doc.maxHorizontal) },
                { viewport.width.toDouble() / max(1, viewport.width + doc.maxHorizontal) }) { at, _ ->
                doc.scrollX((at * doc.maxHorizontal).roundToInt())
            }
        }
    }
}

@Composable
private fun ScrollTrack(vertical: Boolean, fraction: () -> Double, extent: () -> Double, drag: (Double, Boolean) -> Unit) {
    val length = if (vertical) Modifier.width(14.dp).fillMaxHeight() else Modifier.fillMaxWidth().height(14.dp)
    val minThumb = with(LocalDensity.current) { 22.dp.toPx() }
    val latest by rememberUpdatedState(drag)
    val current by rememberUpdatedState(fraction)
    val portion by rememberUpdatedState(extent)
    var held by remember { mutableStateOf(false) }
    fun thumb(total: Float) = (total * portion()).toFloat().coerceIn(min(minThumb, total), total)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Canvas(length.background(Color(0xFFF4F6F8), CircleShape).hoverable(interaction).pointerInput(vertical, minThumb) {
        awaitPointerEventScope {
            var grab = 0f
            while (true) {
                val e = awaitPointerEvent()
                val change = e.changes.first()
                val p = if (vertical) change.position.y else change.position.x
                val total = (if (vertical) size.height else size.width).toFloat()
                val span = thumb(total)
                val travel = total - span
                val origin = (travel * current()).toFloat()
                if (e.type == PointerEventType.Press && travel > 0f) {
                    held = true
                    grab = if (p in origin..origin+span) p - origin else span / 2
                }
                if (held && e.type != PointerEventType.Scroll) {
                    held = change.pressed
                    if (travel > 0f) latest(((p - grab) / travel).toDouble().coerceIn(0.0, 1.0), held)
                    change.consume()
                }
            }
        }
    }) {
        val total = if (vertical) size.height else size.width
        val span = thumb(total)
        if (span < total) {
            val pos = ((total - span) * current()).toFloat()
            val inset = if (held || hovered) 2.dp.toPx() else 4.dp.toPx()
            drawRoundRect(if (held) Color(0xFF617582) else if (hovered) Color(0xFF80939F) else Color(0xFF9BA9B2),
                if (vertical) Offset(inset, pos) else Offset(pos, inset),
                if (vertical) Size(size.width - 2*inset, span) else Size(span, size.height - 2*inset),
                CornerRadius(6.dp.toPx()))
        }
    }
}
