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

    class Guide(val open: Long, val close: Long, val column: Int) {
        var parent: Guide? = null
    }

    private val openings = java.util.TreeMap<Long, Guide>()

    fun add(open: Long, close: Long, column: Int) {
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

    fun enclosing(at: Long): Guide? {
        var guide = openings.floorEntry(at)?.value
        while (guide != null && guide.close < at) guide = guide.parent
        return guide
    }
}
