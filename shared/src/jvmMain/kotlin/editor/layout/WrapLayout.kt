package com.helloluckyhuang.mytextediter.editor.layout

import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.settings.DEFAULT_FONT
import com.helloluckyhuang.mytextediter.settings.EditorSettings
import com.helloluckyhuang.mytextediter.text.characters
import com.helloluckyhuang.mytextediter.text.DisplayColumns
import com.helloluckyhuang.mytextediter.text.graphemeFloor
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.TAB_SIZE
import com.helloluckyhuang.mytextediter.text.visualEnd
import java.nio.charset.Charset
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.paragraph.*

internal fun fontFallbacks(family: String) =
    arrayOf(family, DEFAULT_FONT, "Microsoft YaHei UI", "Segoe UI Emoji").distinct().toTypedArray()

internal fun TextStyle.applyTypography(comment: Boolean, settings: EditorSettings = Appearance.current) {
    fontStyle = org.jetbrains.skia.FontStyle(when (settings.weight) {
        "300" -> org.jetbrains.skia.FontWeight.LIGHT
        "500" -> org.jetbrains.skia.FontWeight.MEDIUM
        "600" -> org.jetbrains.skia.FontWeight.SEMI_BOLD
        "700" -> org.jetbrains.skia.FontWeight.BOLD
        else -> org.jetbrains.skia.FontWeight.NORMAL
    }, org.jetbrains.skia.FontWidth.NORMAL,
        if (comment && settings.italic) org.jetbrains.skia.FontSlant.ITALIC else org.jetbrains.skia.FontSlant.UPRIGHT)
    addFontFeature(org.jetbrains.skia.FontFeature("liga", settings.ligatures))
    addFontFeature(org.jetbrains.skia.FontFeature("calt", settings.ligatures))
}

// Native objects belong to a single layout pass. Only UTF-16 break positions
// are cached between worker threads, never a Paragraph or a FontCollection.
internal class TextLayout(font: String, size: Float, settings: EditorSettings = Appearance.current,
                          ink: Int = 0xFF203241.toInt()) : AutoCloseable {
    private val fonts = FontCollection().setDefaultFontManager(FontMgr.default)
    private val text = TextStyle().apply {
        fontFamilies = fontFallbacks(font)
        fontSize = size
        applyTypography(false, settings)
        color = ink
    }
    private val style = ParagraphStyle().apply {
        textStyle = text
        maxLinesCount = Int.MAX_VALUE
    }

    fun paragraph(value: String, width: Float): Paragraph {
        val builder = ParagraphBuilder(style, fonts)
        try {
            builder.pushStyle(text)
            builder.addText(value)
            builder.popStyle()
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
