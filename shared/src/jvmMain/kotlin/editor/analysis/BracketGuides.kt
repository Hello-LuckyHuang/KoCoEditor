package com.helloluckyhuang.mytextediter.editor.analysis

import com.helloluckyhuang.mytextediter.editor.TextEdit
import com.helloluckyhuang.mytextediter.text.Page

// Indexed by actual delimiter offsets, independent of foldable line ranges.
// Parent links let a viewport start inside a scope without scanning from line 1.
internal class BracketGuides(private val enabled: Boolean = true) {
    class Endpoint(val mate: Long, val depth: Int)
    val tokens = java.util.TreeMap<Long, Endpoint>()

    fun pair(open: Long, close: Long, depth: Int) {
        if (!enabled || tokens.size >= 120_000) return
        tokens[open] = Endpoint(close, depth)
        tokens[close] = Endpoint(open, depth)
    }

    class Guide(val open: Long, val close: Long, val column: Int) {
        var parent: Guide? = null
    }

    private val openings = java.util.TreeMap<Long, Guide>()

    fun add(open: Long, close: Long, column: Int) {
        if (!enabled || openings.size >= 60_000) return
        openings[open] = Guide(open, close, column)
    }

    fun link() {
        var parent: Guide? = null
        for (guide in openings.values) {
            while (parent != null && parent.close < guide.open) parent = parent.parent
            guide.parent = parent
            parent = guide
        }
    }

    // Carry only pairs touching the previous page across a pending edit.
    // Rebase both endpoints, dropping a pair if either delimiter was replaced.
    fun shifted(page: Page, edit: TextEdit): BracketGuides {
        val next = BracketGuides()
        val start = page.rows.first().offset
        val end = page.rows.last().end
        for ((at, token) in tokens.subMap(start, end)) {
            if (at > token.mate && token.mate >= start) continue
            val a = edit.map(at) ?: continue
            val b = edit.map(token.mate) ?: continue
            next.pair(a, b, token.depth)
        }
        fun copy(guide: Guide) {
            val a = edit.map(guide.open) ?: return
            val b = edit.map(guide.close) ?: return
            next.add(a, b, guide.column)
        }
        var parent = enclosing(start)
        while (parent != null) {
            copy(parent)
            parent = parent.parent
        }
        for (guide in openings.subMap(start, end).values) copy(guide)
        next.link()
        return next
    }

    fun enclosing(at: Long): Guide? {
        var guide = openings.floorEntry(at)?.value
        while (guide != null && guide.close < at) guide = guide.parent
        return guide
    }
}
