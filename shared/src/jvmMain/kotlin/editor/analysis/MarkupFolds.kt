package com.helloluckyhuang.mytextediter.editor.analysis

import java.nio.charset.Charset

// Track only real tags. Text, quoted attributes, comments and raw script content
// each have different rules for interpreting '<' and '>'.
internal class MarkupFolds(
    private val html: Boolean, private val codec: Charset, private val tree: CodeStructure,
    private val fragments: Boolean = false
) {
    private class Tag(val name: String, val close: Boolean, val pos: Long, val row: FoldLine)
    private val tags = ArrayDeque<Tag>()
    private val names = HashMap<String, Int>()
    private var pending: Tag? = null
    private var quote: Char? = null
    private var opaque: Pair<String, FoldLine>? = null
    private var raw: String? = null

    private fun pop(): Tag {
        val tag = tags.removeLast()
        val count = names.getValue(tag.name)
        if (count == 1) names.remove(tag.name) else names[tag.name] = count - 1
        return tag
    }

    private fun finish(tag: Tag, pos: Long, row: FoldLine, selfClosing: Boolean) {
        val open = if (tag.close && tag.name in names) {
            // Recover at a matching ancestor even when a child end tag was omitted.
            while (tags.last().name != tag.name) {
                val child = pop()
                if (html && child.name in optional) tree.range(child.row, row)
            }
            pop()
        } else null
        tree.guides.pair(tag.pos, pos, tags.size)
        if (tag.row.number < row.number) {
            tree.guides.add(tag.pos, pos, tag.row.indent)
            if (!tag.close) tree.range(tag.row, row)
        }
        if (open != null) {
            if (open.row.number < row.number) tree.guides.add(open.pos, pos, minOf(open.row.indent, tag.row.indent))
            tree.range(open.row, tag.row)
        } else if (!tag.close && !selfClosing && !(html && tag.name in void)) {
            if (html && tag.name in optional && tags.lastOrNull()?.name == tag.name)
                tree.range(pop().row, tag.row)
            if (tags.size >= 8192) return
            tags.addLast(tag)
            names[tag.name] = (names[tag.name] ?: 0) + 1
            if (html && tag.name in rawNames) raw = tag.name
        }
    }

    fun scan(text: String, row: FoldLine, startByte: Long, code: (String, Long, String) -> Unit) {
        var i = 0
        var from = 0
        var byte = startByte
        fun position(index: Int): Long {
            byte += text.substring(from, index).toByteArray(codec).size
            from = index
            return byte
        }
        while (i < text.length) {
            val mode = raw
            if (mode != null) {
                var stop = text.indexOf("</$mode", i, ignoreCase = true)
                while (stop >= 0 && text.getOrNull(stop + mode.length + 2)?.let { !it.isWhitespace() && it != '>' } == true)
                    stop = text.indexOf("</$mode", stop + 2, ignoreCase = true)
                val end = if (stop < 0) text.length else stop
                if (mode == "script" || mode == "style") code(text.substring(i, end), position(i), mode)
                if (stop < 0) return
                raw = null
                i = stop
            }
            val skip = opaque
            if (skip != null) {
                val stop = text.indexOf(skip.first, i)
                if (stop < 0) return
                opaque = null
                tree.range(skip.second, row, if (skip.first == "-->") FoldKind.Comment else FoldKind.Code, true)
                i = stop + skip.first.length
                continue
            }
            val tag = pending
            if (tag != null) {
                val c = text[i]
                when {
                    quote != null -> if (c == quote) quote = null
                    c == '"' || c == '\'' -> quote = c
                    c == '>' -> {
                        finish(tag, position(i), row, text.getOrNull(i - 1) == '/')
                        pending = null
                    }
                    c == '<' -> { pending = null; continue }
                }
                i++
                continue
            }
            i = text.indexOf('<', i)
            if (i < 0) return
            when {
                text.startsWith("<!--", i) -> { opaque = "-->" to row; i += 4; continue }
                text.startsWith("<![CDATA[", i) -> { opaque = "]]>" to row; i += 9; continue }
                text.startsWith("<?", i) -> { opaque = "?>" to row; i += 2; continue }
            }
            val closing = text.getOrNull(i + 1) == '/'
            val start = i + if (closing) 2 else 1
            val first = text.getOrNull(start) ?: return
            if (fragments && first == '>') {
                finish(Tag("", closing, position(i), row), position(start), row, false)
                i = start + 1
                continue
            }
            if (!first.isLetter() && first != '_') { i++; continue }
            var end = start + 1
            while (end < text.length && (text[end].isLetterOrDigit() || text[end] in "_:.-")) end++
            val name = text.substring(start, end)
            pending = Tag(if (html) name.lowercase() else name, closing, position(i), row)
            i = end
        }
    }

    companion object {
        private val void = setOf("area","base","br","col","embed","hr","img","input","link","meta","param","source","track","wbr")
        private val optional = setOf("li","dt","dd","tr","td","th","option","p","thead","tbody","tfoot")
        private val rawNames = setOf("script","style","textarea","title")
    }
}
