package com.helloluckyhuang.mytextediter.editor

internal const val CURSOR_LIMIT = 1000
internal data class Span(val anchor: Long, val head: Long) {
    val start get() = minOf(anchor, head)
    val end get() = maxOf(anchor, head)
}

// Primary first, remaining ranges in document order. Touching selections stay distinct.
internal fun mergeSpans(values: List<Span>): List<Span> {
    if (values.size < 2) return values
    val result = ArrayList<Span>()
    var primary = 0
    for (range in values.sortedBy { it.start }) {
        val last = result.lastOrNull()
        if (last != null && (range.start < last.end ||
                range.start == last.end && (last.start == last.end || range.start == range.end))) {
            val end = maxOf(last.end, range.end)
            val direction = if (range === values.first()) range else last
            result[result.lastIndex] = if (direction.anchor <= direction.head) Span(last.start, end) else Span(end, last.start)
        } else result.add(range)
        if (range === values.first()) primary = result.lastIndex
    }
    if (primary > 0) result.add(0, result.removeAt(primary))
    return result
}
