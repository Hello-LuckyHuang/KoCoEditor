package com.helloluckyhuang.mytextediter

import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.paragraph.*
import java.nio.charset.Charset

// The byte reader deliberately bounds each chunk, even in a file with no
// newlines. Reassemble complete lines before applying the user's wrap choice.
// Keep pathological lines bounded and enough context on either side of a seek.
internal fun TextFile.editorPage(at: Long, dragRows: Int? = null): Page {
    val source = if (dragRows == null) page(at) else page(at, dragRows)
    val input = source.rows
    if (input.none { it.continued }) return source
    val whole = input.first().offset == bom.toLong() && input.last().end == size
    val limit = if (whole) 16384L else 2048L
    val result = ArrayList<Row>()
    var anchor = 0
    var i = 0
    while (i < input.size) {
        val first = input[i]
        var j = i + 1
        while (j < input.size && input[j].continued) j++
        val last = input[j - 1]
        val join = j > i + 1 && !first.continued && last.end - first.offset <= limit &&
            (last.delimiter.isNotEmpty() || last.end == size) && (i until j).all { input[it].editable }
        if (source.anchor in i until j) anchor = result.size + if (join) 0 else source.anchor - i
        if (join) {
            val value = buildString { for (k in i until j) append(input[k].text) }
            result.add(first.copy(end = last.end, text = value, delimiter = last.delimiter))
        } else for (k in i until j) result.add(input[k])
        i = j
    }
    if (result.size == input.size) return source
    if (!whole && dragRows != null && result.size - anchor < dragRows - 8 && input.last().end < size)
        return editorPage(at)
    return Page(result, anchor, source.firstLine)
}

internal fun fontFallbacks(family: String) =
    arrayOf(family, DEFAULT_FONT, "Microsoft YaHei UI", "Segoe UI Emoji").distinct().toTypedArray()

// Native objects belong to a single layout pass. Only UTF-16 break positions
// are cached between worker threads, never a Paragraph or a FontCollection.
internal class TextLayout(font: String, size: Float) : AutoCloseable {
    private val fonts = FontCollection().setDefaultFontManager(FontMgr.default)
    private val text = TextStyle().apply {
        fontFamilies = fontFallbacks(font)
        fontSize = size
        color = 0xFF203241.toInt()
    }
    private val style = ParagraphStyle().apply {
        textStyle = text
        maxLinesCount = Int.MAX_VALUE
    }

    fun paragraph(value: String, width: Float): Paragraph {
        val builder = ParagraphBuilder(style, fonts)
        try {
            builder.addText(value)
            return builder.build().also { it.layout(width) }
        } finally { builder.close() }
    }

    override fun close() {
        style.close()
        text.close()
        fonts.close()
    }
}

internal data class WrapLayout(val family: String, val size: Float, val width: Int) {
    private val cache = object : LinkedHashMap<String, IntArray>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>) = this.size > 1024
    }

    private fun breaks(text: String, layout: TextLayout): IntArray {
        synchronized(cache) { cache[text]?.let { return it } }
        val map = DisplayColumns(text)
        val expanded = map.text
        val p = layout.paragraph(expanded, width.toFloat())
        val result = try {
            val cuts = ArrayList<Int>()
            val boundaries = if (text.any { it.code >= 128 }) text.characters() else null
            for (line in p.lineMetrics) {
                val cut = text.graphemeFloor(map.raw(line.startIndex, nearest = false), boundaries)
                if (cut in 1 until text.length && cuts.lastOrNull() != cut) cuts.add(cut)
            }
            cuts.toIntArray()
        } finally { p.close() }
        synchronized(cache) { cache[text] = result }
        return result
    }

    fun project(source: Page, codec: Charset, checkActive: () -> Unit): Page {
        val rows = ArrayList<Row>(source.rows.size)
        var anchor = 0
        TextLayout(family, size).use { layout ->
            for ((index, row) in source.rows.withIndex()) {
                checkActive()
                if (index == source.anchor) anchor = rows.size
                if (row.text.length < 2 || !row.editable) {
                    rows.add(row)
                    continue
                }
                val cuts = breaks(row.text, layout)
                var tabOffset = 0
                var from = 0
                var offset = row.offset
                for (cut in cuts) {
                    val segment = row.text.substring(from, cut)
                    val end = offset + segment.toByteArray(codec).size
                    rows.add(Row(offset, end, segment, row.continued || from > 0, "", true, tabOffset))
                    tabOffset = segment.visualEnd(tabOffset) % TAB_SIZE
                    from = cut
                    offset = end
                }
                rows.add(if (from == 0) row else row.copy(offset = offset, text = row.text.substring(from), continued = true, tabOffset = tabOffset))
            }
        }
        return if (rows.size == source.rows.size) source else Page(rows, anchor, source.firstLine)
    }
}
