package com.helloluckyhuang.mytextediter.editor.analysis

import com.helloluckyhuang.mytextediter.language.AngleSyntax
import com.helloluckyhuang.mytextediter.language.CLOSE
import com.helloluckyhuang.mytextediter.language.OPEN
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.language.partner
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.text.editorPage
import com.helloluckyhuang.mytextediter.text.tabAdvance

internal data class Block(
    val header: Long, val body: Long, val end: Long, val hidden: Int, val title: String
)

internal class CodeStructure(private val entire: Boolean) {
    val guides = BracketGuides()
    val blocks = java.util.TreeMap<Long, Block>()
    class Scope(val block: Block, val line: Int, val end: Long) {
        var parent: Scope? = null
    }
    private val scopes = HashMap<Long, Scope>()
    private fun record(block: Block, line: Int, stickyEnd: Long = block.end) {
        blocks[block.header] = block
        scopes[block.header] = Scope(block, line, stickyEnd)
    }

    fun lineNumber(scope: Scope, firstLine: Long?): Long? =
        (if (entire) 1L else firstLine)?.plus(scope.line)

    // A slot can only pin the direct child of the title above it.
    fun stickyAt(at: Long, partial: Boolean, parent: Scope?): Scope? {
        val entry = if (partial) blocks.floorEntry(at) else blocks.lowerEntry(at)
        var scope = scopes[entry?.key ?: return null]
        while (scope != null && scope.parent !== parent) scope = scope.parent
        return scope?.takeIf { at < it.end }
    }
    private fun linkScopes() {
        val path = ArrayDeque<Scope>()
        for (block in blocks.values) {
            while (path.isNotEmpty() && path.last().block.end <= block.header) path.removeLast()
            val scope = scopes.getValue(block.header)
            scope.parent = path.lastOrNull()
            path.addLast(scope)
        }
    }

    private data class Token(val symbol: Char, val pos: Long, val row: Long, val body: Long, val line: Int, val title: String, val indent: Int = 0)

    fun enclosing(at: Long, count: Int): List<Block> {
        val found = ArrayList<Block>()
        var block = blocks.lowerEntry(at)?.value
        while (block != null && found.size < count) {
            if (at < block.end) found.add(block)
            block = scopes[block.header]?.parent?.block
        }
        return found.asReversed()
    }

    companion object {
        fun scan(file: TextFile, source: Page, entire: Boolean, folds: List<Block>, check: () -> Unit): CodeStructure {
            val result = CodeStructure(entire)
            val lang = languageOf(file.path)
            val syntax = Syntax(if (lang == "plaintext") "kotlin" else lang)
            val stack = ArrayDeque<Token>()
            val generics = lang == "plaintext" || lang in AngleSyntax.genericLanguages
            val markup = if (lang == "html" || lang == "xml") AngleSyntax.Markup(lang == "html", result.guides) else null
            fun discardAngles() {
                while (stack.lastOrNull()?.symbol == '<') stack.removeLast()
            }
            val codec = file.charset
            var prior: String? = null
            var line = 0
            var limit = 120_000
            val indented = ArrayDeque<Pair<Int, Token>>()
            var lastContentEnd = 0L
            fun finishIndent(level: Int, end: Long) {
                while (indented.isNotEmpty() && indented.last().first >= level) {
                    val open = indented.removeLast().second
                    if (line > open.line + 1) result.record(
                        Block(open.row, open.body, end, line - open.line - 1, open.title),
                        open.line, lastContentEnd
                    )
                }
            }
            var previousTitle = ""
            fun visit(text: String, offset: Long, end: Long) {
                check()
                val colors = syntax.line(text, prior)
                prior = colors.continuation
                val title = if (text.trim() == "{" && previousTitle.isNotBlank()) "$previousTitle {" else text.take(512)
                previousTitle = text.take(512)
                var indent = 0
                for (ch in text) {
                    if (ch != ' ' && ch != '\t') break
                    indent += if (ch == '\t') tabAdvance(indent) else 1
                }
                if (lang == "python" && text.isNotBlank() && !text.trimStart().startsWith('#')) {
                    finishIndent(indent, offset)
                    val comment = colors.spans.firstOrNull { it.color == Syntax.COMMENT }?.start ?: text.length
                    if (text.take(comment).trimEnd().endsWith(':')) {
                        indented.addLast(indent to Token(':', offset, offset, end, line, title))
                    }
                }
                if (lang == "python" && text.isNotBlank()) lastContentEnd = end
                var span = 0
                var from = 0
                var pos = offset
                for ((i, c) in text.withIndex()) {
                    val angle = c == '<' || c == '>'
                    val boundary = generics && (c == ';' || c == '{' || c == '}' ||
                        c == '&' && text.getOrNull(i + 1) == '&' || c == '|' && text.getOrNull(i + 1) == '|')
                    if (c !in OPEN && c !in CLOSE && !boundary && !(angle && (generics || markup != null))) continue
                    while (span < colors.spans.size && colors.spans[span].end <= i) span++
                    val ink = colors.spans.getOrNull(span)
                    if (ink != null && ink.start <= i &&
                        (ink.color == Syntax.STRING || ink.color == Syntax.COMMENT ||
                            ink.color == Syntax.KEY && text[ink.start] in "\"'`")) continue
                    if (boundary) {
                        discardAngles()
                        if (c != '{' && c != '}') continue
                    }
                    if (angle && generics) {
                        if (c == '<' && !AngleSyntax.generic(text, i)) continue
                        if (c == '>' && (stack.lastOrNull()?.symbol != '<' ||
                                text.getOrNull(i - 1) == '-' || text.getOrNull(i - 1) == '=')) continue
                    }
                    if (--limit < 0) return
                    pos += text.substring(from, i).toByteArray(codec).size
                    from = i
                    if (angle && markup != null) {
                        markup.accept(text, i, pos, line, indent)
                    } else if (c in OPEN || c == '<') {
                        stack.addLast(Token(c, pos, offset, end, line, if (c == '{') title else "", indent))
                    } else {
                        if (c != '>') discardAngles()
                        val open = stack.lastOrNull() ?: continue
                        if (c != '>' && open.symbol.partner() != c) continue
                        stack.removeLast()
                        result.guides.pair(open.pos, pos, stack.size)
                        if (line > open.line) {
                            result.guides.add(open.pos, pos, minOf(open.indent, indent))
                        }
                        if (c == '}' && line > open.line + 1) {
                            result.record(Block(open.row, open.body, offset, line - open.line - 1, open.title), open.line)
                        }
                    }
                }
            }
            if (entire) {
                val raw = file.selectedText(file.bom.toLong(), file.size)
                var start = 0
                var offset = file.bom.toLong()
                while (start < raw.length && limit > 0) {
                    var i = start
                    while (i < raw.length && raw[i] != '\r' && raw[i] != '\n') i++
                    val text = raw.substring(start, i)
                    val next = if (i == raw.length) i else if (raw[i] == '\r' && raw.getOrNull(i + 1) == '\n') i + 2 else i + 1
                    val end = offset + text.toByteArray(codec).size + (next - i) * if (file.bom == 2) 2 else 1
                    if (text.length > 32768) {
                        // Bound the lexer even for minified input.
                        var column = 0
                        var byte = offset
                        while (column < text.length && limit > 0) {
                            var cut = minOf(text.length, column + 32768)
                            if (cut < text.length && text[cut].isLowSurrogate()) cut--
                            val chunk = text.substring(column, cut)
                            visit(chunk, byte, end)
                            byte += chunk.toByteArray(codec).size
                            column = cut
                        }
                    } else visit(text, offset, end)
                    offset = end
                    start = next
                    line++
                }
            } else for (row in source.rows) {
                if (limit <= 0) break
                if (row.editable) visit(row.text, row.offset, row.end)
                if (row.delimiter.isNotEmpty()) line += 1 + (folds.firstOrNull { it.body == row.end }?.hidden ?: 0)
                else if (row.end == file.size && row.offset < row.end) line++
            }
            if (lang == "python" && limit > 0 && (entire || source.rows.last().end == file.size))
                finishIndent(-1, file.size)
            result.guides.link()
            result.linkScopes()
            return result
        }
    }
}

// Keep both brace lines. Skipped bytes remain untouched in the piece table.
// A far closing brace may require another bounded window.
internal fun TextFile.visiblePage(at: Long, folds: List<Block>, dragRows: Int? = null): Page {
    if (folds.isEmpty()) return editorPage(at, dragRows)
    val target = folds.firstOrNull { at in it.body until it.end }?.header ?: at
    var source = editorPage(target, dragRows)
    // When scrolling up, the left edge can land inside a skipped interval.
    // Recover the header as well so prefetch can move past the closing brace.
    for (fold in folds.asReversed()) {
        if (source.rows.first().offset in fold.body..fold.end) source = editorPage(fold.header, dragRows)
    }
    val first = source.rows.first().offset
    val number = source.firstLine
    val rows = ArrayList<Row>()
    var next = first
    for (fold in folds) {
        if (fold.end <= next) continue
        if (fold.body > source.rows.last().end) break
        rows.addAll(source.rows.filter { it.offset >= next && it.offset < fold.body })
        next = fold.end
        if (next >= source.rows.last().end || source.rows.size - source.index(next) < 48)
            source = editorPage(next, dragRows)
    }
    rows.addAll(source.rows.filter { it.offset >= next })
    if (next == size && rows.lastOrNull()?.offset != size) rows.add(Row(size, size, "", false, "", true))
    if (rows.isEmpty()) return editorPage(target)
    val anchor = rows.binarySearchBy(target) { it.offset }
    return Page(rows, if (anchor < 0) (-anchor - 2).coerceAtLeast(0) else anchor,
        number?.takeIf { rows.first().offset == first })
}
