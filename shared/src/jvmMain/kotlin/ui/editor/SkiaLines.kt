package com.helloluckyhuang.mytextediter.ui.editor

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import com.helloluckyhuang.mytextediter.editor.analysis.BracketGuides
import com.helloluckyhuang.mytextediter.editor.analysis.IndentGuides
import com.helloluckyhuang.mytextediter.editor.analysis.OccurrenceKind
import com.helloluckyhuang.mytextediter.editor.analysis.Occurrences
import com.helloluckyhuang.mytextediter.editor.DocumentState
import com.helloluckyhuang.mytextediter.editor.layout.applyTypography
import com.helloluckyhuang.mytextediter.editor.layout.fontFallbacks
import com.helloluckyhuang.mytextediter.editor.LineMetrics
import com.helloluckyhuang.mytextediter.editor.Mark
import com.helloluckyhuang.mytextediter.language.LineColors
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.settings.DEFAULT_FONT
import com.helloluckyhuang.mytextediter.text.column
import com.helloluckyhuang.mytextediter.text.DisplayColumns
import com.helloluckyhuang.mytextediter.text.graphemeFloor
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.TableColumns
import com.helloluckyhuang.mytextediter.ui.components.Palette
import kotlin.math.*
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Paint
import org.jetbrains.skia.paragraph.*
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RRect

// One layout per visible line is shared between painting, hit-testing and the IME.
// Coordinates are device pixels and SkParagraph indices are UTF-16.
internal class SkiaLines(
    val size: Float, val density: Float, private val syntax: Syntax, family: String = DEFAULT_FONT,
    private val table: TableColumns? = null
) : LineMetrics, AutoCloseable {
    private val settings = Appearance.current
    private val rulers = settings.rulers.split(",").mapNotNull { it.trim().toIntOrNull() }.distinct().take(32)
    private val colorPattern = Regex("#([a-fA-F0-9]{6})(?![a-fA-F0-9])")
    private val families = fontFallbacks(family)
    private val fonts = FontCollection().setDefaultFontManager(FontMgr.default)
    private val styles = HashMap<Pair<Int, Float>, TextStyle>()
    private val theme = Palette.editor
    private val dark = Palette.dark
    private val normal = theme.getOrNull(1) ?: 0xFF203241.toInt()
    private fun tone(light: Int, night: Long) = if (dark) night.toInt() else light
    private fun occurrenceColor(kind: OccurrenceKind) = when (kind) {
        OccurrenceKind.Word -> theme.getOrNull(15) ?: tone(0xFFD2EAF8.toInt(), 0xFF2B4054)
        OccurrenceKind.Selection -> theme.getOrNull(16) ?: tone(0xFFFFE5A8.toInt(), 0xFF514429)
        OccurrenceKind.Write -> theme.getOrNull(17) ?: tone(0xFFFFE0AE.toInt(), 0xFF503745)
    }

    private fun style(ink: Int, px: Float = size) = styles.getOrPut(ink to px) {
        TextStyle().apply {
            fontFamilies = if (px == size) families else fontFallbacks(DEFAULT_FONT)
            fontSize = px
            color = syntaxColor(ink, theme, dark, normal)
            applyTypography(ink == Syntax.COMMENT.toArgb())
        }
    }
    private val base = ParagraphStyle().apply {
        textStyle = style(normal)
        maxLinesCount = 1
    }
    private val paint = Paint()
    private data class Shade(val column: Int, val color: Int)
    private data class Key(val value: String, val prior: String?, val label: Boolean, val source: String, val start: Int,
        val shades: List<Shade>)
    private var coloredTree: BracketGuides? = null
    private val coloredRows = java.util.IdentityHashMap<Row, List<Shade>>()

    // Convert sorted byte positions to expanded paragraph columns in one pass.
    private fun shades(row: Row, codec: java.nio.charset.Charset): List<Shade> {
        val tree = coloredTree ?: return emptyList()
        coloredRows[row]?.let { return it }
        if (coloredRows.size >= 1024) coloredRows.clear()
        val first = tree.tokens.ceilingKey(row.offset)
        if (first == null || first >= row.end || !row.editable) return emptyList()
        val result = ArrayList<Shade>()
        var byte = row.offset
        var i = 0
        val mapping = columns(row)
        for ((pos, token) in tree.tokens.subMap(row.offset, row.end)) {
            while (byte < pos && i < row.text.length) {
                val cp = row.text.codePointAt(i)
                val count = Character.charCount(cp)
                byte += when {
                    codec == Charsets.UTF_16LE || codec == Charsets.UTF_16BE -> 2 * count
                    cp < 128 -> 1
                    codec != Charsets.UTF_8 -> row.text.substring(i, i + count).toByteArray(codec).size
                    cp < 2048 -> 2
                    count == 2 -> 4
                    else -> 3
                }
                i += count
            }
            if (i < row.text.length && byte == pos) result.add(Shade(mapping.display(i), palette[token.depth % palette.size]))
        }
        coloredRows[row] = result
        return result
    }
    private val cache = object : LinkedHashMap<Key, Paragraph>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Paragraph>): Boolean {
            if (size <= 512) return false
            eldest.value.close()
            return true
        }
    }
    private class Continuations {
        var page: Page? = null
        val states = arrayListOf<String?>(null)
    }
    private val mainStates = Continuations()
    private var bodyStates: Continuations? = null
    // The next row needs the continuation already computed while painting
    // this one. Reuse those tokens, including across soft wraps.
    private var lastText: String? = null
    private var lastPrior: String? = null
    private lateinit var lastColors: LineColors
    private fun colors(text: String, prior: String?): LineColors {
        if (text != lastText || prior != lastPrior) {
            val end = if (text.length <= 10000) text.length else if (text[9999].isHighSurrogate()) 9999 else 10000
            lastColors = syntax.line(text.take(end), prior)
            lastText = text
            lastPrior = prior
        }
        return lastColors
    }

    private fun prior(page: Page, index: Int, cache: Continuations): String? {
        if (!syntax.active || syntax.language in simple) return null
        val states = cache.states
        if (cache.page !== page) {
            cache.page = page
            states.clear()
            states.add(null)
        }
        while (states.size <= index) {
            states.add(colors(columns(page.rows[states.lastIndex]).text, states.last()).continuation)
        }
        return states[index]
    }
    private fun layout(
        value: String, prior: String? = null, label: Boolean = false, source: String = value, start: Int = 0, shades: List<Shade> = emptyList()
    ): Paragraph =
        cache.getOrPut(Key(value, prior, label, source, start, shades)) {
            val builder = ParagraphBuilder(base, fonts)
            try {
                if (label) {
                    builder.pushStyle(style(0xFF71828E.toInt(), 12 * density))
                    builder.addText(value)
                    builder.popStyle()
                } else {
                    var at = 0
                    var next = 0
                    fun appendUntil(end: Int) {
                        while (next < shades.size && shades[next].column < end) {
                            val shade = shades[next++]
                            if (at < shade.column) builder.addText(value.substring(at, shade.column))
                            builder.pushStyle(style(shade.color))
                            builder.addText(value.substring(shade.column, shade.column + 1))
                            builder.popStyle()
                            at = shade.column + 1
                        }
                        if (at < end) builder.addText(value.substring(at, end))
                        at = end
                    }
                    if (syntax.active) for (span in colors(source, prior).spans) {
                        val from = max(0, span.start - start)
                        val to = min(value.length, span.end - start)
                        if (to <= from) continue
                        appendUntil(from)
                        builder.pushStyle(style(span.color.toArgb()))
                        appendUntil(to)
                        builder.popStyle()
                    }
                    appendUntil(value.length)
                }
                builder.build().also { it.layout(1_000_000f) }
            } finally { builder.close() }
        }

    val lineHeight = max(1, ceil(max(size * (settings.lineHeight.toFloatOrNull() ?: (20f / 13)), layout("Ag汉").height)).toInt())
    val cell = ceil(max(layout("0").maxIntrinsicWidth, layout("W").maxIntrinsicWidth)).toInt().coerceAtLeast(1)
    override val tableWidth get() = (table?.stops?.lastOrNull() ?: 0) + if (table != null) 40 else 0
    private val columnCache = java.util.IdentityHashMap<Row, DisplayColumns>()
    private fun columns(row: Row): DisplayColumns {
        if (columnCache.size >= 1024) columnCache.clear()
        return columnCache.getOrPut(row) { DisplayColumns(row.text, row.tabOffset, table) }
    }

    private fun Paragraph.edge(text: String, i: Int): Int {
        if (i <= 0) return 0
        if (i >= text.length) return maxIntrinsicWidth.roundToInt()
        return getRectsForRange(0, i, RectHeightMode.MAX, RectWidthMode.TIGHT)
            .lastOrNull()?.rect?.right?.roundToInt() ?: 0
    }

    override fun xAt(row: Row, column: Int): Int {
        val map = columns(row)
        return layout(map.text).edge(map.text, map.display(column))
    }

    override fun columnAt(row: Row, x: Int): Int {
        if (x <= 0 || row.text.isEmpty()) return 0
        val map = columns(row)
        val p = layout(map.text)
        if (x >= p.maxIntrinsicWidth) return row.text.length
        val hit = p.getGlyphPositionAtCoordinate(x.toFloat(), p.height / 2).position
        return row.text.graphemeFloor(map.raw(hit))
    }

    // Overlay marks on the existing glyph boxes. Keep tabs, wrap points and
    // UTF-16 hit positions identical whether whitespace is visible or hidden.
    private fun drawWhitespace(
        canvas: Canvas, paragraph: Paragraph, map: DisplayColumns, origin: Float, center: Float,
        left: Float, right: Float, from: Int, to: Int
    ) {
        val text = map.raw
        val unit = min(density, size / 13f)
        paint.color = 0xFF91A1AD.toInt()
        paint.strokeWidth = max(1f, unit)
        val clip = paragraph.maxIntrinsicWidth > right - left && text.all { it.code < 128 }
        val first = if (clip) paragraph.getGlyphPositionAtCoordinate(left - origin, 0f).position - 1 else 0
        val last = if (clip) paragraph.getGlyphPositionAtCoordinate(right - origin, 0f).position + 1 else Int.MAX_VALUE
        var column = 0
        for ((i, ch) in text.withIndex()) {
            if (column >= last) break
            val start = column
            column = map.display(i + 1)
            if (i !in from until to || column <= first || ch != ' ' && ch != '\t' && ch != '\u3000' && ch != '\u00A0') continue
            val box = paragraph.getRectsForRange(start, column, RectHeightMode.MAX, RectWidthMode.TIGHT)
                .firstOrNull()?.rect ?: continue
            val a = origin + box.left
            val b = origin + box.right
            if (b <= left || a >= right) continue
            if (ch == '\t') {
                val inset = min(3 * unit, (b - a) / 6)
                val tip = b - inset
                canvas.drawLine(a + inset, center, tip, center, paint)
                canvas.drawLine(tip - 3 * unit, center - 3 * unit, tip, center, paint)
                canvas.drawLine(tip - 3 * unit, center + 3 * unit, tip, center, paint)
            } else {
                canvas.drawCircle((a + b) / 2, center, 1.2f * unit, paint)
            }
        }
    }

    fun caretXY(doc: DocumentState): Pair<Int, Int> {
        if (!doc.loaded(doc.caret)) return -1 to -1
        val i = doc.caretIndex
        val row = doc.page.rows[i]
        val x = doc.gutter - doc.horizontal + xAt(row, row.column(doc.caret, doc.file.charset))
        return x to ((i - doc.top) * lineHeight - doc.pixelOffset)
    }

    data class FoldHit(val header: Long, val placeholder: Boolean)
    private data class Target(val hit: FoldHit, val left: Float, val right: Float, val top: Float, val bottom: Float)
    private var stickyRows = emptyList<DocumentState.StickyRow>()
    private val stickyShades = HashMap<Long, Pair<String, List<Shade>>>()
    fun stickyPath(slot: Int) = if (slot in stickyRows.indices) stickyRows.take(slot + 1) else null

    private var stickyHeight by mutableIntStateOf(0)
    fun stickyIndex(point: Offset): Int =
        if (point.y >= 0 && point.y < stickyHeight) point.y.toInt() / lineHeight else -1

    private var targets by mutableStateOf(emptyList<Target>())
    fun foldAt(point: Offset) = targets.firstOrNull {
        point.x >= it.left && point.x < it.right && point.y >= it.top && point.y < it.bottom
    }?.hit

    private fun arrow(canvas: Canvas, x: Float, y: Float, open: Float, hovered: Boolean) {
        val unit = min(density, lineHeight / 14f)
        if (hovered) {
            val half = min(9 * density, lineHeight / 2f - density)
            if (half > 0f) {
                paint.color = tone(0xFFDCEBF3.toInt(), 0xFF3C5265)
                canvas.drawRRect(RRect.makeXYWH(x - half, y - half, half * 2, half * 2, 4 * unit), paint)
            }
        }
        paint.color = if (hovered) tone(0xFF006BB3.toInt(), 0xFF80C7FF) else tone(0xFF456478.toInt(), 0xFF98A9B8)
        paint.strokeWidth = 2f * unit
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(90f * open)
        canvas.drawLine(-2.5f * unit, -5f * unit, 2.5f * unit, 0.5f * unit, paint)
        canvas.drawLine(-2.5f * unit, 5f * unit, 2.5f * unit, -0.5f * unit, paint)
        canvas.restore()
    }

    // This renderer is recreated on font, zoom and density changes.
    private val indentPixels = hashMapOf(0 to 0)
    private var indent: IndentGuides? = null
    private var bodyIndent: IndentGuides? = null

    fun draw(
        canvas: Canvas, doc: DocumentState, blink: Boolean, problems: List<Mark>,
        hoveredSticky: Int = -1, hoveredFold: FoldHit? = null, occurrences: Occurrences? = null, caretX: Float? = null, hints: Map<Long, String> = emptyMap()
    ) {
        val motion = doc.foldMotion
        if (motion == null) bodyStates = null
        else if (bodyStates == null) bodyStates = Continuations()
        val before = motion?.before
        val closed = before?.takeIf { motion.expanding }
        val opened = before?.takeUnless { motion.expanding }
        val page = closed?.page ?: doc.page
        val source = closed?.source ?: doc.sourcePage
        val left = doc.gutter.toFloat()
        val origin = left - doc.horizontal
        val pad = 10f * density
        val codec = doc.file.charset
        val h = lineHeight.toFloat()
        val top = closed?.top ?: doc.top
        val pixels = closed?.pixels ?: doc.pixelOffset
        val hits = mutableListOf<Target>()
        fun fill(x: Float, y: Float, w: Float, height: Float, color: Int) {
            paint.color = color
            canvas.drawRect(Rect.makeXYWH(x, y, w, height), paint)
        }
        fill(0f, 0f, left - pad, doc.height.toFloat(), (theme.getOrNull(8) ?: tone(0xFFF4F7F9.toInt(), 0xFF24272C)))
        val ready = doc.featuresReady
        val showWhitespace = settings.showWhitespace || settings.spaces == "始终"
        val guides = ready && Appearance.current.guides
        val brackets = if (ready && (guides || settings.bracketLines != "关闭" || settings.horizontalLines != "关闭")) doc.bracketGuides else null
        val rainbow = if (ready && Appearance.current.rainbow) doc.bracketGuides else null
        if (coloredTree !== rainbow) {
            coloredRows.clear()
            coloredTree = rainbow
        }
        fun guidesFor(page: Page, previous: IndentGuides?): IndentGuides? {
            if (!guides) return null
            return previous?.takeIf { it.source === page && it.brackets === brackets }
                ?: IndentGuides(page, syntax.language == "python", brackets)
        }
        indent = guidesFor(source, indent)
        bodyIndent = if (motion != null) guidesFor(opened?.source ?: doc.sourcePage, bodyIndent) else null
        val activeIndent = indent?.active(doc.caret)
        val activeBodyIndent = bodyIndent?.active(doc.caret)
        val match = if (ready) doc.paintedMatch() else null
        val activePair = brackets?.enclosing(match?.first ?: doc.caret)
        val pinned = if (ready) doc.sticky() else emptyList()
        val pinnedBottom = pinned.lastOrNull()?.let { (pinned.size - 1) * lineHeight + it.visibleHeight } ?: 0
        stickyRows = pinned
        stickyHeight = pinnedBottom
        fun drawNumber(label: String, y: Float) {
            if (!settings.numbers) return
            val tag = layout(label, label = true)
            tag.paint(canvas, left - 3 * pad - tag.maxIntrinsicWidth, y + (h - tag.height) / 2)
        }
        val bodyFolds = if (motion == null) emptyMap() else (opened?.folds ?: doc.folds).associateBy { it.body }
        val cursorIndex = if (!doc.loaded(doc.caret)) -1 else closed?.page?.index(doc.caret) ?: doc.caretIndex
        val collapsed = closed?.folds ?: doc.folds
        val folds = if (collapsed.isEmpty()) emptyMap() else collapsed.associateBy { it.body }
        val openness = when {
            motion == null -> 0f
            motion.expanding -> motion.progress
            else -> 1f - motion.progress
        }

        fun drawRow(page: Page, source: Page, i: Int, y: Float, number: Long?, body: Boolean = false, clipBottom: Float = y + h) {
            val row = page.rows[i]
            val cursor = if (body) doc.loaded(doc.caret) && page === doc.page && i == doc.caretIndex else i == cursorIndex
            val label = when {
                row.continued -> "↳"
                number != null -> number.toString()
                else -> null
            }
            if (settings.changes && doc.isModified(row)) fill(1f, y, 3*density, h, 0xFF39A887.toInt())
            if (label != null) drawNumber(label, y)
            val block = when {
                !ready -> null
                row.offset == motion?.block?.header -> motion.block
                else -> doc.blockAt(row.offset)
            }
            if (settings.numbers && (block != null || ready && doc.pendingArrow(row.offset))) {
                val open = when {
                    block == null -> 1f
                    block === motion?.block -> openness
                    (if (body) bodyFolds else folds)[block.body]?.header == block.header -> 0f
                    else -> 1f
                }
                val hit = FoldHit(row.offset, false)
                arrow(canvas, left - 2 * pad, y + h / 2, open, hit == hoveredFold)
                if (!body || motion?.expanding == true) {
                    hits.add(Target(hit, left - 3 * pad, left - pad, max(pinnedBottom.toFloat(), y), clipBottom))
                }
            }
            canvas.save()
            canvas.clipRect(Rect.makeXYWH(left - pad, y, doc.width.toFloat(), h))
            val index = if (page === source) i else source.index(row.offset)
            val original = source.rows[index]
            val map = columns(row)
            val value = map.text
            val state = prior(source, index, if (body) checkNotNull(bodyStates) else mainStates)
            val shades = shades(row, codec)
            val paragraph = if (original === row || !syntax.active) layout(value, state, shades = shades)
                else layout(value, state, source = columns(original).text,
                    start = columns(original).display(original.column(row.offset, codec)), shades = shades)
            fun x(at: Long) = origin + paragraph.edge(value, map.display(row.column(at, codec)))
            if (cursor && doc.start == doc.end) fill(left - pad, y, doc.width.toFloat(), h, (theme.getOrNull(7) ?: tone(0xFFF7FAFC.toInt(), 0xFF2B3037)))
            for (column in rulers) fill(origin + column * cell, y, density, h, tone(0xFFD6DEE4.toInt(), 0xFF42454A))
            if (settings.inlineProblems && problems.any { it.start in row.offset until row.end })
                fill(left - pad, y, doc.width.toFloat(), h, 0x12E95142)
            if (occurrences != null && occurrences.source === source) {
                val spans = occurrences.rows[index]
                if (spans != null) {
                    val offset = if (original === row) 0 else original.column(row.offset, codec)
                    // Dense matches on a long, unwrapped LTR line should only
                    // generate native selection boxes for the visible columns.
                    val clip = spans.size > 12 && paragraph.maxIntrinsicWidth > doc.width && value.all { it.code < 128 }
                    val leftColumn = if (clip) paragraph.getGlyphPositionAtCoordinate(left - pad - origin, 0f).position - 1 else 0
                    val rightColumn = if (clip) paragraph.getGlyphPositionAtCoordinate(doc.width - origin, 0f).position + 1 else value.length
                    fun display(column: Int) = map.display(column)
                    for (span in spans) {
                        if (span.from >= offset + row.text.length) break
                        if (span.to <= offset) continue
                        val a = display(maxOf(0, span.from - offset))
                        if (a >= rightColumn) break
                        val b = display(minOf(row.text.length, span.to - offset))
                        if (b <= leftColumn) continue
                        for (box in paragraph.getRectsForRange(a, b, RectHeightMode.MAX, RectWidthMode.TIGHT)) {
                            val rect = box.rect
                            fill(origin + rect.left, y + density, rect.right - rect.left, h - 2 * density, occurrenceColor(span.kind))
                        }
                    }
                }
            }
            for (range in doc.secondary) {
                if (range.start >= row.end) break
                if (range.start == range.end || range.end <= row.offset) continue
                val from = x(range.start)
                val to = x(range.end) + if (range.end >= row.end && row.delimiter.isNotEmpty()) cell else 0
                fill(from, y, max(1f, to - from), h, (theme.getOrNull(6) ?: tone(0xFFBADDF8.toInt(), 0xFF304D6B)))
            }
            if (doc.start < doc.end && row.offset < doc.end && row.end > doc.start) {
                val from = x(doc.start)
                val to = x(doc.end) + if (doc.end >= row.end && row.delimiter.isNotEmpty()) cell else 0
                fill(from, y, max(1f, to - from), h, (theme.getOrNull(6) ?: tone(0xFFBADDF8.toInt(), 0xFF355577)))
            }
            if (guides && !row.continued) {
                var level = (if (body) bodyIndent else indent)?.at(index)
                val current = if (body) activeBodyIndent else activeIndent
                while (level != null) {
                    val column = level.column
                    val px = indentPixels.getOrPut(column) {
                        // Skia indexes the expanded string, including tab stops.
                        // Empty lines inherit the same x.
                        if (column < value.length) paragraph.edge(value, column)
                        else layout(" ".repeat(column)).maxIntrinsicWidth.roundToInt()
                    }
                    val guide = origin + px
                    if (guide < left - pad) break
                    val active = if (activePair == null) level === current
                        else activePair.column == column && row.offset > activePair.open && row.end <= activePair.close
                    if (guide < doc.width) fill(guide, y, 1f, h,
                        if (active && settings.highlightPair) (theme.getOrNull(12) ?: tone(0xFF898989.toInt(), 0xFF8D9299)) else (theme.getOrNull(11) ?: tone(0xFFDDDDDD.toInt(), 0xFF42444A)))
                    level = level.parent
                }
            }
            if (brackets != null && settings.bracketLines != "关闭") {
                var guide = brackets.enclosing(row.offset)
                while (guide != null) {
                    if (guide.open < row.offset && guide.close >= row.end && (guide === activePair || settings.bracketLines == "全部"))
                        fill(origin + guide.column * layout(" ").maxIntrinsicWidth, y, density, h,
                            if (guide === activePair && settings.highlightPair) (theme.getOrNull(12) ?: tone(0xFF898989.toInt(), 0xFF8D9299)) else (theme.getOrNull(11) ?: tone(0xFFDDDDDD.toInt(), 0xFF42444A)))
                    guide = guide.parent
                }
            }
            fun highlight(pos: Long) {
                if (pos < row.offset || pos >= row.end) return
                val a = x(pos)
                fill(a, y + density, max(density, x(pos + doc.unitBytes) - a), h - 2*density, (theme.getOrNull(14) ?: tone(0xFF92DFCB.toInt(), 0xFF244B46)))
            }
            if (match != null && doc.start == doc.end && settings.highlightPair) {
                highlight(match.first)
                highlight(match.second)
            }
            if (match != null && settings.horizontalLines != "关闭" && match.first in row.offset until row.end && match.second in row.offset until row.end)
                fill(x(min(match.first, match.second)), y + h - density, abs(x(match.second) - x(match.first)), density, 0xFF8796A2.toInt())
            paragraph.paint(canvas, origin, y + (h - paragraph.height) / 2)
            if (settings.colors && '#' in value) for (hit in colorPattern.findAll(value).take(64)) {
                val px = origin + paragraph.edge(value, hit.range.first)
                fill(px, y + h - 3*density, 7f * cell, 3*density, 0xFF000000.toInt() or hit.groupValues[1].toInt(16))
            }
            if (settings.controls) for (i in value.indices) {
                val c = value[i].code
                if (c in 0..31 || c == 127) {
                    val tag = layout(if (c == 127) "␡" else (0x2400 + c).toChar().toString(), label = true)
                    tag.paint(canvas, origin + paragraph.edge(value, i), y + (h - tag.height)/2)
                }
            }
            var lineEnd: Float? = null
            val folded = (if (body) bodyFolds else folds)[row.end]
            if (folded != null && folded != motion?.block) {
                val note = layout(" …  ${folded.hidden} 行 ", label = true)
                val w = note.maxIntrinsicWidth + 4 * density
                val x = origin + paragraph.maxIntrinsicWidth + 4 * density
                lineEnd = x + w
                val hit = FoldHit(folded.header, true)
                paint.color = if (hit == hoveredFold) tone(0xFFBEDDF6.toInt(), 0xFF435975) else tone(0xFFE2EDF5.toInt(), 0xFF304150)
                canvas.drawRRect(RRect.makeXYWH(x, y + density, w, h - 2 * density, 4 * density), paint)
                note.paint(canvas, x + 2 * density, y + (h - note.height) / 2)
                if (!body || motion?.expanding == true) {
                    hits.add(Target(hit, max(left - pad, x), x + w, max(pinnedBottom.toFloat(), y), clipBottom))
                }
            }
            val selectedSpaces = settings.spaces == "选中时" && doc.start < doc.end && doc.start < row.end && doc.end > row.offset
            if (showWhitespace || selectedSpaces) {
                drawWhitespace(canvas, paragraph, map, origin, y + h / 2, left - pad, doc.width.toFloat(),
                    if (showWhitespace) 0 else row.column(doc.start, codec),
                    if (showWhitespace) row.text.length else row.column(doc.end, codec))
            }
            if (settings.eolMarks && row.delimiter.isNotEmpty()) {
                val tag = layout(when (row.delimiter) { "\n" -> "↓"; "\r" -> "←"; else -> "↵" }, label = true)
                tag.paint(canvas, (lineEnd ?: (origin + paragraph.maxIntrinsicWidth)) + 3*density, y + (h - tag.height)/2)
            }
            var noteX = origin + paragraph.maxIntrinsicWidth + 24*density
            if (settings.hints) hints[row.offset]?.let {
                val note = layout(it, label = true)
                note.paint(canvas, noteX, y + (h - note.height) / 2)
                noteX += note.maxIntrinsicWidth + 12*density
            }
            for (mark in problems) if (mark.start < row.end && mark.end > row.offset) {
                if (settings.inlineProblems && mark.start >= row.offset && mark.message.isNotBlank()) {
                    val note = layout(mark.message, label = true)
                    note.paint(canvas, noteX, y + (h-note.height)/2)
                    noteX += note.maxIntrinsicWidth + 12*density
                }
                val a = x(mark.start)
                val b = max(a + 3 * density, x(mark.end))
                paint.color = mark.color
                paint.strokeWidth = density
                var px = a
                val bottom = y + h - 2 * density
                while (px < b) {
                    canvas.drawLine(px, bottom, px + 2*density, bottom - 2*density, paint)
                    canvas.drawLine(px + 2*density, bottom - 2*density, px + 4*density, bottom, paint)
                    px += 4*density
                }
            }
            fun caret(px: Float) {
                when (settings.caretStyle) {
                    "方块" -> fill(px, y + density, cell.toFloat(), h - 2*density, tone(0x7907384B, 0x55EBF5FF))
                    "下划线" -> fill(px, y + h - 3*density, cell.toFloat(), 2*density, (theme.getOrNull(10) ?: tone(0xFF07384B.toInt(), 0xFFEBF5FF)))
                    else -> fill(px, y + 2*density, max(1f, 1.5f*density), h - 4*density, (theme.getOrNull(10) ?: tone(0xFF07384B.toInt(), 0xFFEBF5FF)))
                }
            }
            if (blink && !doc.locked) for (range in doc.secondary) {
                if (range.start > row.end) break
                if (range.head in row.offset..row.end && page.index(range.head) == i)
                    caret(x(range.head))
            }
            if (blink && cursor && !doc.locked) {
                caret(caretX ?: x(doc.caret))
            }
            canvas.restore()
        }
        fun advance(row: Row): Long = if (row.delimiter.isEmpty()) 0L else 1L + (folds[row.end]?.hidden ?: 0)
        var number = (if (closed == null) doc.firstLine else closed.firstLine)?.let { first ->
            var n = first
            for (k in 0 until top) n += advance(page.rows[k])
            n
        }
        // Use the collapsed page for the suffix. Reveal visual rows from the
        // expanded page inside a moving clip, even for a many-thousand-line block.
        val expanded = opened?.page ?: doc.page
        // Near EOF the shorter page may be clamped to a different top row.
        // Keep the header and the lower edge of the reveal moving together.
        val shift = if (motion == null) 0f else {
            val header = motion.block.header
            val expandedY = (expanded.index(header) - (opened?.top ?: doc.top)) * h - (opened?.pixels ?: doc.pixelOffset)
            val collapsedY = (page.index(header) - top) * h - pixels
            expandedY - collapsedY
        }
        var y = shift * openness - pixels
        for (i in top..page.rows.lastIndex) {
            if (y >= doc.height) break
            val row = page.rows[i]
            drawRow(page, source, i, y, number)
            y += h
            if (motion != null && row.end == motion.block.body && y < doc.height) {
                val fullSource = opened?.source ?: doc.sourcePage
                val start = expanded.index(motion.block.body)
                var limit = start
                while (limit < expanded.rows.size && limit - start < doc.visibleRows &&
                    expanded.rows[limit].offset < motion.block.end) limit++
                val available = doc.height - y - shift * (1f - openness)
                val gap = min(max(0f, available), (limit - start) * h) * openness
                canvas.save()
                canvas.clipRect(Rect.makeXYWH(0f, y, doc.width.toFloat(), gap))
                var bodyNumber = number?.plus(1)
                for (j in start until limit) {
                    val dy = (j - start) * h
                    if (dy >= gap) break
                    drawRow(expanded, fullSource, j, y + dy, bodyNumber, body = true, clipBottom = y + min(gap, dy + h))
                    val line = expanded.rows[j]
                    if (line.delimiter.isNotEmpty()) {
                        val hidden = bodyFolds[line.end]?.hidden ?: 0
                        bodyNumber = bodyNumber?.plus(1 + hidden)
                    }
                }
                canvas.restore()
                y += gap
            }
            number = number?.plus(advance(row))
        }
        targets = hits
        // Keep title colors stable while the next revision's bracket index is built.
        if (rainbow != null || pinned.isEmpty()) stickyShades.clear()
        pinned.forEachIndexed { i, scope ->
            val topY = i * h
            val y = topY + scope.visibleHeight - h
            canvas.save()
            canvas.clipRect(Rect.makeXYWH(0f, topY, doc.width.toFloat(), scope.visibleHeight.toFloat()))
            fill(0f, topY, doc.width.toFloat(), h, (theme.getOrNull(13) ?: tone(0xFFF0F6F7.toInt(), 0xFF292D33)))
            if (i == hoveredSticky && doc.width > 2 * density && scope.visibleHeight > 2 * density) {
                paint.color = tone(0xFFDCEBF3.toInt(), 0xFF3C5265)
                canvas.drawRRect(RRect.makeXYWH(density, topY + density, doc.width - 2 * density,
                    scope.visibleHeight - 2 * density, 5 * density), paint)
            }
            scope.number?.let { drawNumber(it.toString(), y) }
            val pin = layout("↑", label = true)
            pin.paint(canvas, left - 2.45f * pad, y + (h - pin.height) / 2)
            canvas.clipRect(Rect.makeXYWH(left - pad, topY, doc.width.toFloat(), h))
            val header = source.rows[source.index(scope.header)]
            val inks = if (rainbow != null && header.offset == scope.header && header.text == scope.title) {
                shades(header, codec).also { stickyShades[scope.header] = scope.title to it }
            } else stickyShades[scope.header]?.takeIf { it.first == scope.title }?.second.orEmpty()
            val titleMap = DisplayColumns(scope.title)
            val title = layout(titleMap.text, shades = inks)
            title.paint(canvas, origin, y + (h - title.height) / 2)
            if (showWhitespace) drawWhitespace(canvas, title, titleMap, origin, y + h / 2, left - pad, doc.width.toFloat(), 0, titleMap.text.length)
            canvas.restore()
        }
        if (pinnedBottom > 0) fill(0f, pinnedBottom.toFloat(), doc.width.toFloat(), density, tone(0xFFB7CBCF.toInt(), 0xFF414650))
    }

    override fun close() {
        cache.values.forEach { it.close() }
        cache.clear()
        columnCache.clear()
        base.close()
        styles.values.forEach { it.close() }
        fonts.close()
        paint.close()
    }

    companion object {
        private val simple = setOf("plaintext", "log", "json", "yaml", "sql", "toml", "ini")
        private val palette = intArrayOf(0xFF965700.toInt(), 0xFF7246BD.toInt(), 0xFF00728D.toInt(),
            0xFFAC3365.toInt(), 0xFF16734A.toInt(), 0xFF2C5CBB.toInt())
    }
}

internal fun syntaxColor(ink: Int, theme: List<Int>, dark: Boolean, normal: Int) = when (ink) {
    Syntax.KEYWORD.toArgb() -> theme.getOrNull(2) ?: ink
    Syntax.STRING.toArgb() -> theme.getOrNull(3) ?: ink
    Syntax.COMMENT.toArgb() -> theme.getOrNull(4) ?: ink
    Syntax.NUMBER.toArgb() -> theme.getOrNull(5) ?: ink
    Syntax.KEY.toArgb() -> if (dark) 0xFF77BDED.toInt() else ink
    Syntax.MATCH.toArgb() -> if (dark) 0xFFEF94BD.toInt() else ink
    0xFF71828E.toInt() -> theme.getOrNull(9) ?: ink
    normal -> ink
    else -> if (dark) androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.Color(ink), androidx.compose.ui.graphics.Color.White, 0.39f).toArgb() else ink
}
