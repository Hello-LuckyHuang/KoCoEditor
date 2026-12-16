package com.helloluckyhuang.mytextediter.text

import com.helloluckyhuang.mytextediter.settings.Appearance

// Bound full-document syntax analysis and language server snapshots alike.
internal const val FULL_ANALYSIS_LIMIT = 2L * 1024 * 1024

// The byte reader deliberately bounds each chunk, even in a file with no
// newlines. Reassemble complete lines before applying the user's wrap choice.
// Keep pathological lines bounded and enough context on either side of a seek.
internal fun TextFile.editorPage(at: Long, dragRows: Int? = null): Page {
    val source = if (dragRows == null) page(at) else page(at, dragRows)
    val input = source.rows
    if (input.none { it.continued }) return source
    val whole = input.first().offset == bom.toLong() && input.last().end == size
    val limit = if (Appearance.current.longLines) 2L * 1024 * 1024 else if (whole) 16384L else 2048L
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
