package com.helloluckyhuang.mytextediter.text

import com.helloluckyhuang.mytextediter.settings.Appearance

internal val TAB_SIZE get() = Appearance.current.tabSize.toIntOrNull()?.coerceIn(1, 16) ?: 4
internal fun tabAdvance(column: Int) = TAB_SIZE - column % TAB_SIZE

// Document offsets are bytes, Skia uses UTF-16, tab stops use screen cells.
// Keep the integer cell calculation independent of fonts and native rendering.
internal fun String.visualEnd(initial: Int = 0): Int {
    var column = initial
    var i = 0
    while (i < length) {
        val cp = codePointAt(i)
        column += cellAdvance(cp, column)
        i += Character.charCount(cp)
    }
    return column
}

internal fun cellAdvance(cp: Int, column: Int): Int = when {
    cp == 9 -> tabAdvance(column)
    cp < 128 -> 1
    cp == 0x200D || Character.getType(cp) == Character.NON_SPACING_MARK.toInt() -> 0
    cp in 0x1100..0x115F || cp in 0x2E80..0xA4CF || cp in 0xAC00..0xD7A3 ||
        cp in 0xF900..0xFAFF || cp in 0xFE10..0xFE6F || cp in 0xFF01..0xFF60 ||
        cp in 0x1F300..0x1FAFF || cp in 0x20000..0x3FFFD -> 2
    else -> 1
}

internal data class TableColumns(val delimiter: Char, val stops: List<Int>) {
    companion object {
        fun measure(page: Page, delimiter: Char): TableColumns {
            val widths = IntArray(128)
            for (row in page.rows.take(2000)) {
                if (row.continued || row.text.length > 8192) continue
                var index = 0
                var quoted = false
                var start = 0
                row.text.forEachIndexed { i, c ->
                    if (c == '"') quoted = !quoted
                    if (c == delimiter && !quoted && index < widths.size) {
                        val width = row.text.substring(start, i).visualEnd().coerceAtMost(128)
                        widths[index] = maxOf(widths[index], width + 2)
                        start = i + 1
                        index++
                    }
                }
            }
            var total = 0
            return TableColumns(delimiter, widths.takeWhile { it > 0 }.map { total += it; total })
        }
    }
}

internal class DisplayColumns(val raw: String, initial: Int = 0, table: TableColumns? = null) {
    private val offsets = if ('\t' in raw || table != null) IntArray(raw.length + 1) else null
    val text = if (offsets == null) raw else buildString {
        var field = 0
        var quoted = false
        var cell = initial
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            if (cp == 34) quoted = !quoted
            if (table != null && !quoted && cp == table.delimiter.code && field < table.stops.size) {
                if (cp != 9) { appendCodePoint(cp); cell++ }
                val spaces = maxOf(1, table.stops[field++] - cell)
                repeat(spaces) { append(' ') }
                cell += spaces
            } else {
                val width = cellAdvance(cp, cell)
                cell += width
                if (cp == 9) repeat(width) { append(' ') }
                else appendCodePoint(cp)
            }
            if (Character.isSupplementaryCodePoint(cp)) offsets[++i] = length - 1
            offsets[++i] = length
        }
    }

    fun display(rawIndex: Int) = offsets?.get(rawIndex) ?: rawIndex
    fun raw(displayIndex: Int, nearest: Boolean = true): Int {
        val pos = displayIndex.coerceIn(0, text.length)
        val index = offsets?.binarySearch(pos) ?: return pos
        if (index >= 0) return index
        val after = -index - 1
        return if (nearest && pos - offsets[after - 1] >= offsets[after] - pos) after else after - 1
    }
}
