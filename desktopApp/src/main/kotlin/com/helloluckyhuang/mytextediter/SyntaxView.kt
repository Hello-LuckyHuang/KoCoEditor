package com.helloluckyhuang.mytextediter

import java.awt.Color
import java.awt.Graphics2D
import java.awt.Shape
import javax.swing.event.DocumentEvent
import javax.swing.plaf.basic.BasicTextAreaUI
import javax.swing.text.*

// Keep the native text document, IME, tab stops, selection, and undo manager.
// Colour is a paint attribute only and never results in a document edit.
internal class SyntaxUI(private var syntax: Syntax) : BasicTextAreaUI() {
    fun updateSyntax(value: Syntax) {
        syntax = value
        // Rebuild the view only. Reinstalling the UI delegate also replaces the
        // highlighter, dropping LSP diagnostics, and resets the caret.
        modelChanged()
    }

    override fun create(elem: Element): View = if (syntax.active && elem.document.getProperty("i18n") != true)
        SyntaxView(elem, syntax) else super.create(elem)
}

private class SyntaxView(element: Element, private val syntax: Syntax) : PlainView(element) {
    private val cache = ArrayList<LineColors>()

    override fun updateDamage(event: DocumentEvent, shape: Shape?, factory: ViewFactory?) {
        val from = element.getElementIndex(event.offset)
        if (from < cache.size) cache.subList(from, cache.size).clear()
        super.updateDamage(event, shape, factory)
        container?.repaint()
    }

    override fun drawUnselectedText(g: Graphics2D, x: Float, y: Float, p0: Int, p1: Int): Float {
        val index = element.getElementIndex(p0)
        while (cache.size <= index) {
            val line = element.getElement(cache.size)
            val length = minOf(document.length, line.endOffset) - line.startOffset
            cache.add(syntax.line(document.getText(line.startOffset, length), cache.lastOrNull()?.continuation))
        }
        val base = element.getElement(index).startOffset
        val normal = container.foreground
        var left = x
        var at = p0
        val segment = Segment()
        fun draw(to: Int, color: Color) {
            if (to <= at) return
            document.getText(at, to - at, segment)
            g.color = color
            left = Utilities.drawTabbedText(segment, left, y, g, this, at)
            at = to
        }
        for (span in cache[index].spans) {
            if (base + span.start >= p1) break
            if (base + span.end <= p0) continue
            draw(base + span.start, normal)
            draw(minOf(p1, base + span.end), span.color)
        }
        draw(p1, normal)
        return left
    }
}
