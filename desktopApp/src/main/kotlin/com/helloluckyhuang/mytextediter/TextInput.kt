package com.helloluckyhuang.mytextediter

import java.awt.FontMetrics
import java.awt.Rectangle
import java.awt.event.InputMethodEvent
import java.awt.event.InputMethodListener
import java.awt.font.TextHitInfo
import java.awt.im.InputMethodRequests
import java.nio.charset.Charset
import java.text.AttributedCharacterIterator
import java.text.AttributedString
import javax.swing.JComponent

// Screen columns are UTF-16 indices within one bounded display row. Document
// positions are byte offsets; never split surrogate pairs or a CRLF delimiter.
internal fun Row.atColumn(column: Int, codec: Charset): Long =
    offset + text.substring(0, column).toByteArray(codec).size

internal fun Row.column(at: Long, codec: Charset): Int {
    if (at <= offset) return 0
    if (at >= end || !editable) return text.length
    if (codec != Charsets.UTF_8) return ((at - offset) / 2).toInt().coerceAtMost(text.length)
    var remaining = at - offset
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        remaining -= when {
            cp < 128 -> 1
            cp < 2048 -> 2
            cp < 65536 -> 3
            else -> 4
        }
        if (remaining < 0) break
        i += Character.charCount(cp)
    }
    return i
}

internal fun Row.xAt(column: Int, fm: FontMetrics) =
    fm.stringWidth(text.substring(0, column).replace("\t", "    "))

internal fun Row.columnAt(x: Int, fm: FontMetrics): Int {
    var lo = 0
    var hi = text.length
    while (lo < hi) {
        var i = (lo + hi) ushr 1
        if (text[i].isLowSurrogate() && i > 0) i--
        val next = text.offsetByCodePoints(i, 1)
        if (2 * x < xAt(i, fm) + xAt(next, fm)) hi = i else lo = next
    }
    return lo
}

// The IME owns pre-edit text. Only committed characters enter the undo history.
internal class TextInput(
    val component: JComponent, val caretBounds: () -> Rectangle, val commit: (String) -> Unit
) : InputMethodRequests, InputMethodListener {
    var composition = ""
        private set

    override fun inputMethodTextChanged(event: InputMethodEvent) {
        val content = buildString {
            event.text?.let { iter ->
                var c = iter.first()
                while (c != AttributedCharacterIterator.DONE) {
                    append(c)
                    c = iter.next()
                }
            }
        }
        val n = event.committedCharacterCount
        composition = content.drop(n)
        if (n > 0) commit(content.take(n))
        component.repaint()
        event.consume()
    }

    override fun caretPositionChanged(event: InputMethodEvent) = event.consume()
    override fun getTextLocation(offset: TextHitInfo?): Rectangle = caretBounds().apply {
        if (component.isShowing) {
            val p = component.locationOnScreen
            translate(p.x, p.y)
        }
    }
    override fun getLocationOffset(x: Int, y: Int): TextHitInfo? = null
    override fun getInsertPositionOffset() = 0
    override fun getCommittedTextLength() = 0
    override fun getCommittedText(begin: Int, end: Int, attributes: Array<out AttributedCharacterIterator.Attribute>?) =
        AttributedString("").iterator
    override fun cancelLatestCommittedText(attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator? = null
    override fun getSelectedText(attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator? = null
}
