package com.helloluckyhuang.mytextediter.text

import java.text.BreakIterator
import java.util.Locale

internal fun String.characters() = BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(this) }

internal fun String.graphemeFloor(index: Int, iterator: BreakIterator? = null): Int {
    if (index <= 0 || index >= length || this[index].code < 128 && this[index - 1].code < 128) return index
    val breaks = iterator ?: characters()
    return if (breaks.isBoundary(index)) index else breaks.preceding(index)
}

// Stay in UTF-16 until the caller converts the destination to a document byte offset.
internal fun String.adjacentBoundary(at: Int, backwards: Boolean, word: Boolean): Int {
    val limit = if (backwards) 0 else length
    if (at == limit) return at
    val step = if (backwards) -1 else 1
    val next = at + step
    if (!word && (next == 0 || next == length || this[next].code < 128 && this[next - 1].code < 128)) return next
    val breaks = characters()
    breaks.isBoundary(at)
    var pos = at
    var kind = 0
    while (pos != limit) {
        val target = if (backwards) breaks.previous() else breaks.next()
        if (target == BreakIterator.DONE) break
        if (!word) return target
        val cp = codePointAt(minOf(pos, target))
        val group = when {
            Character.isWhitespace(cp) -> 0
            wordPart(cp) -> 1
            else -> 2
        }
        if (kind != 0 && group != kind) break
        kind = group
        pos = target
    }
    return pos
}
