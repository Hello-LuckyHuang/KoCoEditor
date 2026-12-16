package com.helloluckyhuang.mytextediter.editor.analysis

import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.tabAdvance

// Each line inherits the actual columns of its less-indented ancestors.
// For example, 0 -> 2 -> 6 -> 10 produces guides at 0, 2 and 6.
internal class IndentGuides(val source: Page, python: Boolean, val brackets: BracketGuides?) {
    class Level(val column: Int, val parent: Level?)

    private val rows = source.rows
    private val guides = arrayOfNulls<Level>(rows.size)
    private val widths = IntArray(rows.size) { i ->
        var width = 0
        val row = rows[i]
        if (!row.continued) for (c in row.text) {
            when (c) {
                ' ' -> width++
                '\t' -> width += tabAdvance(width)
                else -> return@IntArray width
            }
        }
        -1
    }

    // A bounded page may start in the middle of a block. Recover the missing
    // outer columns from known scopes or the first dedents on this page.
    private fun ancestors(first: Int): Level? {
        val width = widths[first]
        if (width == 0) return null
        var parent: Level? = Level(0, null)
        val columns = sortedSetOf<Int>()
        var scope = brackets?.enclosing(rows[first].offset)
        while (scope != null) {
            if (scope.column in 1 until width) columns.add(scope.column)
            scope = scope.parent
        }
        if (columns.isEmpty() && first == 0) {
            var smallest = width
            for (w in widths) {
                if (w == 0) break
                if (w in 1 until smallest) {
                    columns.add(w)
                    smallest = w
                }
            }
        }
        for (column in columns) parent = Level(column, parent)
        return parent
    }

    init {
        var previous: Level? = null
        var above = -1
        for (i in rows.indices) {
            val width = widths[i]
            if (width < 0) continue
            var parent = previous ?: ancestors(i)
            while (parent != null && parent.column > width) parent = parent.parent
            val equal = parent?.takeIf { it.column == width }
            if (equal != null) parent = equal.parent
            guides[i] = parent
            if (above >= 0 && above + 1 < i) {
                // Keep the inner line through blank space before a closing brace.
                val bridge = if (!python && widths[above] > width) equal ?: parent else parent
                guides.fill(bridge, above + 1, i)
            }
            previous = Level(width, parent)
            above = i
        }
    }

    fun at(index: Int) = guides[index]

    fun active(caret: Long): Level? {
        if (caret !in rows.first().offset..rows.last().end) return null
        val i = source.index(caret)
        val width = widths[i]
        if (width >= 0) {
            val next = guides.getOrNull(i + 1)
            if (next?.column == width) return next
            val prior = guides.getOrNull(i - 1)
            if (prior?.column == width && rows[i].text.trimStart().firstOrNull() in listOf('}', ']', ')')) return prior
        }
        return guides[i]
    }
}
