package com.helloluckyhuang.mytextediter.ui.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.*
import com.helloluckyhuang.mytextediter.editor.DocumentState
import com.helloluckyhuang.mytextediter.editor.Mark
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.*
import com.helloluckyhuang.mytextediter.ui.components.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import kotlin.math.*

private const val COLUMNS = 96
private const val WIDTH = COLUMNS * 2
private const val MAX_ROWS = 360

// Use identity here so snapshot changes never compare entire pages on the UI thread.
private class Slice(val page: Page, val start: Int) {
    override fun equals(other: Any?) = other is Slice && page === other.page && start == other.start
    override fun hashCode() = 31 * System.identityHashCode(page) + start
}

private class Raster(val slice: Slice, val image: ImageBitmap, val changes: BooleanArray)

// Two by four pixels per cell. Alpha encodes the shape and density of each glyph.
// Windows Skia N32 is premultiplied BGRA.
private suspend fun raster(slice: Slice, syntax: Syntax, theme: List<Int>, dark: Boolean,
                           normal: Int, tabs: Int, modified: (Row) -> Boolean): Raster {
    val rows = slice.page.rows
    val first = slice.start
    val end = min(rows.size, first + 3 * MAX_ROWS)
    val height = (end - first) * 4
    val pixels = ByteArray(WIDTH * height * 4)
    val changes = BooleanArray(end - first)
    fun dot(x: Int, y: Int, color: Int, alpha: Int) {
        val p = (y * WIDTH + x) * 4
        pixels[p] = ((color and 255) * alpha / 255).toByte()
        pixels[p + 1] = ((color shr 8 and 255) * alpha / 255).toByte()
        pixels[p + 2] = ((color shr 16 and 255) * alpha / 255).toByte()
        pixels[p + 3] = alpha.toByte()
    }
    var continuation: String? = null
    for (i in max(0, first - 24) until end) {
        currentCoroutineContext().ensureActive()
        val row = rows[i]
        val text = row.text.take(384)
        val tokens = syntax.line(text, continuation)
        continuation = tokens.continuation
        if (i < first) continue
        changes[i - first] = modified(row)
        val y = (i - first) * 4
        var span = 0
        var index = 0
        var column = 0
        while (column < COLUMNS && index < text.length) {
            val cp = text.codePointAt(index)
            val advance = if (cp == 9) tabs - column % tabs else cellAdvance(cp, column)
            while (span < tokens.spans.size && tokens.spans[span].end <= index) span++
            val token = tokens.spans.getOrNull(span)?.takeIf { index >= it.start }
            if (cp > 32 && advance > 0 && !Character.isWhitespace(cp)) {
                val color = if (token == null) normal else syntaxColor(token.color.toArgb(), theme, dark, normal)
                val alpha = if (token == null) 165 else 238
                val x = column * 2
                when (cp.toChar()) {
                    '.', ',', ';', '_' -> dot(x, y + 2, color, alpha)
                    '"', '\'', '`' -> dot(x, y, color, alpha)
                    '=', '-', '+', ':' -> { dot(x, y + 1, color, alpha); dot(x + 1, y + 1, color, alpha) }
                    else -> {
                        dot(x, y, color, if (Character.isLowerCase(cp)) alpha / 3 else alpha)
                        dot(x, y + 1, color, alpha)
                        dot(x, y + 2, color, alpha)
                        if (Character.isLetterOrDigit(cp)) {
                            dot(x + 1, y + 1, color, alpha * 3 / 4)
                            dot(x + 1, y + 2, color, alpha / 2)
                        }
                        if (advance == 2 && column + 1 < COLUMNS)
                            for (dy in 0..2) dot(x + 2, y + dy, color, alpha)
                    }
                }
            }
            column += advance
            index += Character.charCount(cp)
        }
    }
    val image = Image.makeRaster(ImageInfo.makeN32Premul(WIDTH, height), pixels, WIDTH * 4)
    return Raster(slice, image.toComposeImageBitmap(), changes)
}

// Keep the scale constant as the page cache moves. Only the viewport moves for short files.
private class MapLayout(doc: DocumentState, data: Raster?, height: Float, pitch: Float) {
    val page = data?.slice?.page ?: doc.page
    val rows = page.rows
    val step = max(pitch, height / MAX_ROWS)
    val capacity = height / step
    val visible = doc.height.toFloat() / doc.heightOfRow
    val local = doc.page.rows.size <= MAX_ROWS && doc.page.rows.first().offset == doc.file.bom.toLong() &&
        doc.page.rows.last().end == doc.file.size
    val range = (doc.page.rows.size - visible).coerceAtLeast(0f)
    val span = min(height, visible * step)
    val track = if (local) min(height, doc.page.rows.size * step) else height
    val travel = (track - span).coerceAtLeast(0f)
    private val subRow = doc.pixelOffset.toFloat() / doc.heightOfRow
    val fraction = if (local && range > 0) ((doc.top + subRow) / range).coerceIn(0f, 1f)
        else doc.fraction.toFloat()
    // Only the image is constrained by available rows. Keep the thumb on the
    // full track even while the renderer is finishing a different window.
    val slider = travel * fraction
    private val start = data?.slice?.start ?: 0
    private val end = start + (data?.changes?.size ?: rows.size)
    val firstRow = (page.index(doc.offset) + subRow - slider / step)
        .coerceIn(start.toFloat(), max(start.toFloat(), end - capacity))
    fun y(i: Int) = (i - firstRow) * step
}

@Composable
internal fun MiniMap(doc: DocumentState, syntax: Syntax, problems: List<Mark>, changes: Boolean) {
    val file = doc.file
    val theme = Palette.editor
    val dark = Palette.dark
    val normal = InkColor.toArgb()
    val tabs = TAB_SIZE
    var cache by remember(doc) { mutableStateOf<Raster?>(null) }
    val currentCache by rememberUpdatedState(cache)
    LaunchedEffect(doc, file, syntax, theme, dark, normal, tabs, changes) {
        // Finish a bounded frame even during rapid scrolling, then take the newest
        // request. Cancelling every read on every drag sample starves the renderer.
        var last: Slice? = null
        snapshotFlow { Slice(doc.page, doc.top / 96 * 96) }.conflate().collect {
            if (file !== doc.file) return@collect
            val at = doc.offset
            var page = doc.page
            val top = page.index(at)
            val radius = MAX_ROWS + 96
            if ((top < radius && page.rows.first().offset > file.bom) ||
                (page.rows.size - top < radius && page.rows.last().end < file.size)) {
                try {
                    page = doc.overviewPage(file, at, radius)
                } catch (e: CancellationException) { throw e }
                catch (_: java.io.IOException) { return@collect }
                catch (_: IllegalStateException) { return@collect }
            }
            val slice = Slice(page, max(0, page.index(at) - radius))
            if (slice == last) return@collect
            last = slice
            val next = withContext(Dispatchers.Default) {
                raster(slice, syntax, theme, dark, normal, tabs) { changes && doc.isModified(it) }
            }
            if (file === doc.file) cache = next
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var held by remember { mutableStateOf(false) }
    val opacity by animateFloatAsState(if (held) .29f else if (hovered) .21f else .115f,
        tween(Appearance.duration(95)))
    val tint = if (dark) Color(0xFF9CC8F4) else Color(0xFF3176AC)
    val border = Line
    val accent = Accent
    val selection = theme.getOrNull(6)?.let { Color(it) } ?: tint
    val pitch = 2.5.dp
    Canvas(Modifier.layout { measurable, constraints ->
        val width = min(108.dp.roundToPx(), (constraints.maxWidth * .16f).roundToInt())
        val child = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(width, child.height) { child.place(0, 0) }
    }.fillMaxHeight().clipToBounds().background(EditorSurface)
        .hoverable(interaction).pointerHoverIcon(PointerIcon.Hand).pointerInput(doc) {
            var anchor = 0f
            var start = 0f
            var travel = 0f
            var value = 0f
            var local = false
            var moved = false
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val p = event.changes.firstOrNull() ?: continue
                        val y = p.position.y
                        if (event.type == PointerEventType.Scroll) {
                            val delta = p.scrollDelta.y.toDouble() * 3
                            doc.enqueue { doc.scroll(delta) }
                            p.consume()
                        } else if (p.changedToDown() && event.buttons.isPrimaryPressed) {
                            val map = MapLayout(doc, currentCache, size.height.toFloat(), pitch.toPx())
                            local = map.local
                            travel = map.travel
                            if (y !in map.slider..map.slider + map.span) {
                                val row = (map.firstRow + y / map.step - map.visible / 2).roundToInt()
                                if (y < map.y(map.rows.size))
                                    doc.seek(map.rows[row.coerceIn(map.rows.indices)].offset)
                            }
                            anchor = y
                            start = MapLayout(doc, currentCache, size.height.toFloat(), pitch.toPx()).fraction
                            value = start
                            held = true
                            moved = false
                            p.consume()
                        } else if (held) {
                            if (travel > 0 && (moved || y != anchor)) {
                                moved = true
                                value = (start + (y - anchor) / travel).coerceIn(0f, 1f)
                                if (local) doc.dragOverviewRows(value.toDouble())
                                else doc.drag(value.toDouble(), true)
                            }
                            if (!p.pressed) {
                                held = false
                                if (moved && !local) doc.drag(value.toDouble(), false)
                            }
                            p.consume()
                        }
                    }
                }
            } finally {
                if (held && moved && !local) doc.drag(value.toDouble(), false)
                held = false
            }
        }) {
        val map = MapLayout(doc, cache, size.height, pitch.toPx())
        val pad = 4.dp.toPx()
        drawLine(border.copy(alpha = .55f), Offset.Zero, Offset(0f, size.height))
        val data = cache
        if (data != null) {
            val base = data.slice.start
            val h = (data.changes.size * map.step).roundToInt()
            drawImage(data.image, dstOffset = IntOffset(pad.roundToInt(), map.y(base).roundToInt()),
                dstSize = IntSize(max(1, (size.width - 2 * pad).roundToInt()), h), filterQuality = FilterQuality.Low)
            if (changes) for (i in data.changes.indices) if (data.changes[i])
                drawRect(accent, Offset(1f, map.y(base + i)), Size(2.dp.toPx(), map.step))
        }
        fun band(from: Long, to: Long, color: Color, x: Float, width: Float) {
            if (to < map.rows.first().offset || from > map.rows.last().end) return
            val a = map.page.index(from)
            val b = map.page.index(max(from, to - 1))
            drawRect(color, Offset(x, map.y(a)), Size(width, max(2f, (b - a + 1) * map.step)))
        }
        if (doc.start != doc.end) band(doc.start, doc.end, selection.copy(alpha = .62f), pad, size.width - 2 * pad)
        for (mark in problems) band(mark.start, mark.end, Color(mark.color), size.width - pad, pad)
        if (doc.loaded(doc.caret)) band(doc.caret, doc.caret, accent.copy(alpha = .38f), 1f, size.width)
        val at = Offset(1f, map.slider)
        val bounds = Size(size.width - 1f, map.span)
        val radius = CornerRadius(3.dp.toPx())
        drawRoundRect(tint.copy(alpha = opacity), at, bounds, radius)
        drawRoundRect(tint.copy(alpha = opacity * 2), at, bounds, radius, Stroke(1f))
    }
}
