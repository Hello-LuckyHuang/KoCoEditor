package com.helloluckyhuang.mytextediter

import androidx.compose.ui.graphics.toArgb
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.paragraph.*
import kotlin.math.*

internal data class Mark(val start: Long, val end: Long, val color: Int)

// One layout per visible line, shared between painting, hit-testing and the IME.
// All coordinates are device pixels. SkParagraph indices are UTF-16, just like Kotlin strings.
internal class SkiaLines(
    val size: Float, val density: Float, private val syntax: Syntax, family: String = DEFAULT_FONT
) : LineMetrics, AutoCloseable {
    private val families = fontFallbacks(family)
    private val fonts = FontCollection().setDefaultFontManager(FontMgr.default)
    private val styles = HashMap<Pair<Int, Float>, TextStyle>()
    private val normal = 0xFF203241.toInt()
    private fun style(ink: Int, px: Float = size) = styles.getOrPut(ink to px) {
        TextStyle().apply {
            fontFamilies = if (px == size) families else fontFallbacks(DEFAULT_FONT)
            fontSize = px
            color = ink
        }
    }
    private val base = ParagraphStyle().apply {
        textStyle = style(normal)
        maxLinesCount = 1
    }
    private val paint = Paint()
    private data class Key(val value: String, val prior: String?, val label: Boolean, val source: String, val start: Int)
    private val cache = object : LinkedHashMap<Key, Paragraph>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Paragraph>): Boolean {
            if (size <= 512) return false
            eldest.value.close()
            return true
        }
    }
    private var current: Page? = null
    private val states = arrayListOf<String?>(null)
    // The next row needs the continuation already computed while painting
    // this one. Reuse those tokens, including across soft wraps.
    private var lastText: String? = null
    private var lastPrior: String? = null
    private lateinit var lastColors: LineColors
    private fun colors(text: String, prior: String?): LineColors {
        if (text != lastText || prior != lastPrior) {
            lastColors = syntax.line(text, prior)
            lastText = text
            lastPrior = prior
        }
        return lastColors
    }

    private fun prior(page: Page, index: Int): String? {
        if (!syntax.active || syntax.language in simple) return null
        if (current !== page) {
            current = page
            states.clear()
            states.add(null)
        }
        while (states.size <= index) {
            states.add(colors(page.rows[states.lastIndex].text.expand(), states.last()).continuation)
        }
        return states[index]
    }
    private fun layout(
        value: String, prior: String? = null, label: Boolean = false, source: String = value, start: Int = 0
    ): Paragraph =
        cache.getOrPut(Key(value, prior, label, source, start)) {
            val builder = ParagraphBuilder(base, fonts)
            try {
                if (label) {
                    builder.pushStyle(style(0xFF71828E.toInt(), 12 * density))
                    builder.addText(value)
                    builder.popStyle()
                } else {
                    var at = 0
                    if (syntax.active) for (span in colors(source, prior).spans) {
                        val from = max(0, span.start - start)
                        val to = min(value.length, span.end - start)
                        if (to <= from) continue
                        if (at < from) builder.addText(value.substring(at, from))
                        builder.pushStyle(style(span.color.toArgb()))
                        builder.addText(value.substring(from, to))
                        builder.popStyle()
                        at = to
                    }
                    if (at < value.length) builder.addText(value.substring(at))
                }
                builder.build().also { it.layout(1_000_000f) }
            } finally { builder.close() }
        }

    val lineHeight = max(1, ceil(max(size * 1.5f, layout("Ag汉").height)).toInt())
    val cell = ceil(max(layout("0").maxIntrinsicWidth, layout("W").maxIntrinsicWidth)).toInt().coerceAtLeast(1)
    private fun String.expand() = replace("\t", "    ")
    private fun String.expandedIndex(i: Int): Int {
        if ('\t' !in this) return i
        var n = i
        for (k in 0 until i) if (this[k] == '\t') n += 3
        return n
    }

    private fun Paragraph.edge(text: String, column: Int): Int {
        if (column <= 0) return 0
        if (column >= text.length) return maxIntrinsicWidth.roundToInt()
        val i = text.expandedIndex(column)
        return getRectsForRange(0, i, RectHeightMode.MAX, RectWidthMode.TIGHT)
            .lastOrNull()?.rect?.right?.roundToInt() ?: 0
    }

    override fun xAt(row: Row, column: Int) = layout(row.text.expand()).edge(row.text, column)
    override fun columnAt(row: Row, x: Int): Int {
        if (x <= 0 || row.text.isEmpty()) return 0
        val p = layout(row.text.expand())
        if (x >= p.maxIntrinsicWidth) return row.text.length
        val hit = p.getGlyphPositionAtCoordinate(x.toFloat(), p.height / 2).position
        var raw = 0
        var display = 0
        while (raw < row.text.length && display < hit) {
            if (row.text[raw] == '\t') {
                if (hit - display < 2) break
                display += 4
            } else display++
            raw++
        }
        if (raw < row.text.length && row.text[raw].isLowSurrogate() && raw > 0) raw--
        return raw
    }

    fun caretXY(doc: DocumentState): Pair<Int, Int> {
        if (!doc.loaded(doc.caret)) return -1 to -1
        val i = doc.caretIndex
        val row = doc.page.rows[i]
        val x = doc.gutter - doc.horizontal + xAt(row, row.column(doc.caret, doc.file.charset))
        return x to ((i - doc.top) * lineHeight - doc.pixelOffset)
    }

    fun draw(canvas: Canvas, doc: DocumentState, blink: Boolean, problems: List<Mark>) {
        val page = doc.page
        val left = doc.gutter.toFloat()
        val origin = left - doc.horizontal
        val pad = 10f * density
        val codec = doc.file.charset
        val h = lineHeight.toFloat()
        val top = doc.top
        val last = min(page.rows.lastIndex, top + doc.visibleRows + 1)
        val cursor = if (doc.loaded(doc.caret)) doc.caretIndex else -1
        fun fill(x: Float, y: Float, w: Float, height: Float, color: Int) {
            paint.color = color
            canvas.drawRect(Rect.makeXYWH(x, y, w, height), paint)
        }
        fill(0f, 0f, left - pad, doc.height.toFloat(), 0xFFF4F7F9.toInt())
        val ready = doc.featuresReady
        val guides = ready && Appearance.current.guides
        val spaceWidth = if (guides) layout(" ").maxIntrinsicWidth else 0f
        val match = if (ready) doc.match() else null
        val folds = if (doc.folds.isEmpty()) emptyMap() else doc.folds.associateBy { it.body }
        fun advance(row: Row): Long = if (row.delimiter.isEmpty()) 0L else 1L + (folds[row.end]?.hidden ?: 0)
        var number = doc.firstLine?.let { first ->
            var n = first
            for (k in 0 until top) n += advance(page.rows[k])
            n
        }
        for (i in top..last) {
            val row = page.rows[i]
            val y = (i - top) * h - doc.pixelOffset
            if (y >= doc.height) break
            val label = when {
                row.continued -> "↳"
                number != null -> number.toString()
                else -> null
            }
            if (label != null) {
                val tag = layout(label, label = true)
                tag.paint(canvas, left - 3 * pad - tag.maxIntrinsicWidth, y + (h - tag.height) / 2)
            }
            if (number != null) number += advance(row)
            val block = if (ready) doc.blockAt(row.offset) else null
            if (block != null) {
                val icon = layout(if (block in doc.folds) "▸" else "▾", label = true)
                icon.paint(canvas, left - 2.45f * pad, y + (h - icon.height) / 2)
            }
            canvas.save()
            canvas.clipRect(Rect.makeXYWH(left - pad, y, doc.width.toFloat(), h))
            val source = doc.sourcePage
            val index = if (page === source) i else source.index(row.offset)
            val original = source.rows[index]
            val value = row.text.expand()
            val paragraph = if (original === row || !syntax.active) layout(value, prior(source, index))
                else layout(value, prior(source, index), source = original.text.expand(),
                    start = original.text.expandedIndex(original.column(row.offset, codec)))
            fun x(at: Long) = origin + paragraph.edge(row.text, row.column(at, codec))
            if (i == cursor && doc.start == doc.end) fill(left - pad, y, doc.width.toFloat(), h, 0xFFF7FAFC.toInt())
            if (doc.start < doc.end && row.offset < doc.end && row.end > doc.start) {
                val from = x(doc.start)
                val to = x(doc.end) + if (doc.end >= row.end && row.delimiter.isNotEmpty()) cell else 0
                fill(from, y, max(1f, to - from), h, 0xFFBADDF8.toInt())
            }
            if (guides && !row.continued) {
                var spaces = 0
                for (c in row.text) {
                    if (c != ' ' && c != '\t') break
                    if (spaces % 4 == 0) {
                        val guide = origin + spaces * spaceWidth
                        if (guide > doc.width) break
                        fill(guide, y, density, h, 0xFFD8E2E8.toInt())
                    }
                    spaces += if (c == '\t') 4 else 1
                }
            }
            fun highlight(pos: Long) {
                if (pos < row.offset || pos >= row.end) return
                val a = x(pos)
                fill(a, y + density, max(density, x(pos + doc.unitBytes) - a), h - 2*density, 0xFF92DFCB.toInt())
            }
            if (match != null && doc.start == doc.end) {
                highlight(match.first)
                highlight(match.second)
            }
            paragraph.paint(canvas, origin, y + (h - paragraph.height) / 2)
            folds[row.end]?.let {
                val note = layout("  …  ${it.hidden} 行", label = true)
                note.paint(canvas, origin + paragraph.maxIntrinsicWidth, y + (h - note.height) / 2)
            }
            for (mark in problems) if (mark.start < row.end && mark.end > row.offset) {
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
            if (blink && i == cursor && !doc.locked) {
                fill(x(doc.caret), y + 2*density, max(1f, 1.5f*density), h - 4*density, 0xFF07384B.toInt())
            }
            canvas.restore()
        }
        val pinned = if (ready) doc.sticky() else emptyList()
        pinned.forEachIndexed { i, scope ->
            val y = i * h
            fill(0f, y, doc.width.toFloat(), h, 0xFFF0F6F7.toInt())
            val title = layout(scope.title.expand())
            title.paint(canvas, left, y + (h - title.height) / 2)
            val pin = layout("↑", label = true)
            pin.paint(canvas, left - 2.45f * pad, y + (h - pin.height) / 2)
        }
        if (pinned.isNotEmpty()) fill(0f, h * pinned.size, doc.width.toFloat(), density, 0xFFB7CBCF.toInt())
    }

    override fun close() {
        cache.values.forEach { it.close() }
        cache.clear()
        base.close()
        styles.values.forEach { it.close() }
        fonts.close()
        paint.close()
    }

    companion object { private val simple = setOf("plaintext", "log", "json", "yaml", "sql", "toml", "ini") }
}
