package com.helloluckyhuang.mytextediter

// Indexed by actual delimiter offsets, independent of foldable line ranges.
// Parent links let a viewport start inside a scope without scanning from line 1.
internal class BracketGuides {
    class Endpoint(val mate: Long, val depth: Int)
    val tokens = java.util.TreeMap<Long, Endpoint>()

    fun pair(open: Long, close: Long, depth: Int) {
        tokens[open] = Endpoint(close, depth)
        tokens[close] = Endpoint(open, depth)
    }

    class Guide(val open: Long, val close: Long, val column: Int, val depth: Int) {
        var parent: Guide? = null
        var lane = 0
    }

    private val openings = java.util.TreeMap<Long, Guide>()

    val hasScopes get() = openings.isNotEmpty()

    fun add(open: Long, close: Long, column: Int, depth: Int) {
        openings[open] = Guide(open, close, column, depth)
    }

    fun link() {
        var parent: Guide? = null
        for (guide in openings.values) {
            while (parent != null && parent.close < guide.open) parent = parent.parent
            guide.parent = parent
            // Adjacent pairs with identical indentation still need distinct rails.
            if (parent != null && guide.column == parent.column) guide.lane = (parent.lane + 1) % 4
            parent = guide
        }
    }

    fun enclosing(at: Long): Guide? {
        var guide = openings.floorEntry(at)?.value
        while (guide != null && guide.close < at) guide = guide.parent
        return guide
    }

    fun outerColumn(at: Long): Int? {
        var guide = enclosing(at) ?: return null
        while (true) guide = guide.parent ?: return guide.column
    }

    // A line such as "} else {" can finish one scope and start its sibling.
    fun visit(row: Row, draw: (Guide) -> Unit) {
        var guide = enclosing(row.offset)
        while (guide != null) {
            draw(guide)
            guide = guide.parent
        }
        var next = openings.higherEntry(row.offset)
        while (next != null && next.key < row.end) {
            draw(next.value)
            next = openings.higherEntry(next.key)
        }
    }
}
