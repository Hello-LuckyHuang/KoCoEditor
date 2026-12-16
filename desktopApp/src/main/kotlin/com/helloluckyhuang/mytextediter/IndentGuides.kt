package com.helloluckyhuang.mytextediter

// Source rows retain logical indent across soft wraps. All widths refer to
// the same four-space tab expansion used by text layout and hit testing.
internal class IndentGuides(val source: Page, python: Boolean) {
    private val rows = source.rows
    private val depth = IntArray(rows.size)
    val step: Int
    private var lastCaret = -1
    private var first = 0
    private var last = -1
    private var active = 0

    init {
        var previous = 0
        var two = 0
        var four = 0
        for ((i, row) in rows.withIndex()) {
            var width = 0
            var content = false
            for (c in row.text) {
                when (c) {
                    ' ' -> width++
                    '\t' -> width += 4
                    else -> { content = true; break }
                }
            }
            if (!content || row.continued) {
                depth[i] = -1
                continue
            }
            when (width - previous) {
                2 -> two++
                4 -> four++
            }
            previous = width
            depth[i] = width
        }
        step = if (two > four) 2 else 4
        var above = -1
        for (i in rows.indices) {
            val width = depth[i]
            if (width < 0) continue
            val level = (width + step - 1) / step
            if (above >= 0 && above + 1 < i) {
                val prior = depth[above]
                val bridge = when {
                    prior < level -> prior + 1
                    prior > level && !python -> level + 1
                    else -> level
                }
                depth.fill(bridge, above + 1, i)
            }
            depth[i] = level
            above = i
        }
    }

    fun update(caret: Long) {
        val at = if (caret in rows.first().offset..rows.last().end) source.index(caret) else -1
        if (at == lastCaret) return
        lastCaret = at
        last = -1
        if (at < 0) return
        val level = depth[at]
        val anchor = when {
            at < rows.lastIndex && depth[at + 1] > level -> at + 1
            at > 0 && depth[at - 1] > level && rows[at].text.trimStart().firstOrNull() in listOf('}', ']', ')') -> at - 1
            else -> at
        }
        if (depth[anchor] <= 0) return
        active = if (anchor == at) level else level + 1
        first = anchor
        last = anchor
        while (first > 0 && depth[first - 1] >= active) first--
        while (last < rows.lastIndex && depth[last + 1] >= active) last++
    }

    fun count(index: Int) = depth[index]
    fun isActive(index: Int, level: Int) = level == active && index in first..last
}
