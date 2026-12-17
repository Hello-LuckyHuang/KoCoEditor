package com.helloluckyhuang.mytextediter.editor.analysis

import com.helloluckyhuang.mytextediter.language.AngleSyntax
import com.helloluckyhuang.mytextediter.language.CLOSE
import com.helloluckyhuang.mytextediter.language.OPEN
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.language.LineColors
import com.helloluckyhuang.mytextediter.text.FULL_ANALYSIS_LIMIT
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.language.partner
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.text.editorPage
import com.helloluckyhuang.mytextediter.text.tabAdvance

internal data class Block(
    val header: Long, val body: Long, val end: Long, val hidden: Int, val title: String,
    val kind: FoldKind = FoldKind.Code
)

// Outermost ranges are disjoint and sorted by both start and end. These lookups
// run for every rendered row, including when thousands of siblings are collapsed.
internal fun List<Block>.atBody(at: Long) = getOrNull(binarySearchBy(at) { it.body })
internal fun List<Block>.hiding(at: Long): Block? {
    val index = binarySearchBy(at) { it.body }.let { if (it < 0) -it - 2 else it }
    return getOrNull(index)?.takeIf { at < it.end }
}

internal class CodeStructure(private val entire: Boolean, collectGuides: Boolean) {
    val guides = BracketGuides(collectGuides)
    val blocks = java.util.TreeMap<Long, Block>()
    class Scope(val block: Block, val line: Int, val end: Long) {
        var parent: Scope? = null
        var level = 1
    }
    private val scopes = HashMap<Long, Scope>()
    fun range(open: FoldLine, close: FoldLine, kind: FoldKind = FoldKind.Code, includeLast: Boolean = false) {
        val end = if (includeLast) close.end else close.start
        val hidden = close.number - open.number - if (includeLast) 0 else 1
        if (hidden <= 0 || open.end <= open.start || end <= open.end) return
        val old = blocks[open.start]
        if (old == null && blocks.size >= 60_000) {
            if (open.start > blocks.lastKey()) return
            scopes.remove(blocks.pollLastEntry().key)
        }
        if (old != null && (kind == FoldKind.Indent || old.kind != FoldKind.Indent && old.end >= end)) return
        val block = Block(open.start, open.end, end, hidden, open.title, kind)
        blocks[open.start] = block
        scopes[open.start] = Scope(block, open.number, end)
    }

    // Preserve delimiter lines for locally paired ranges. The server supplies
    // additional language-specific ranges, replacing indentation guesses.
    fun supplemented(extra: List<Pair<Block, Int>>): CodeStructure {
        val result = CodeStructure(entire, false)
        for ((header, scope) in scopes) {
            result.blocks[header] = scope.block
            result.scopes[header] = Scope(scope.block, scope.line, scope.end)
        }
        for ((block, line) in extra) {
            val local = blocks[block.header]
            if (local != null && local.kind != FoldKind.Indent) continue
            result.blocks[block.header] = block
            result.scopes[block.header] = Scope(block, line, block.end)
        }
        result.linkScopes()
        return result
    }

    fun level(block: Block): Int = scopes[block.header]?.level ?: 1

    fun lineNumber(scope: Scope, firstLine: Long?): Long? =
        (if (entire) 1L else firstLine)?.plus(scope.line)

    // A slot can only pin the direct child of the title above it.
    fun stickyAt(at: Long, partial: Boolean, parent: Scope?): Scope? {
        val entry = if (partial) blocks.floorEntry(at) else blocks.lowerEntry(at)
        var scope = scopes[entry?.key ?: return null]
        while (scope != null && scope.parent !== parent) scope = scope.parent
        return scope?.takeIf { at < it.end && it.block.kind != FoldKind.Comment && it.block.kind != FoldKind.Imports }
    }
    private fun linkScopes() {
        val path = ArrayDeque<Scope>()
        val entries = blocks.values.iterator()
        while (entries.hasNext()) {
            val block = entries.next()
            while (path.isNotEmpty() && path.last().block.end <= block.header) path.removeLast()
            if (path.isNotEmpty() && block.end > path.last().block.end) {
                entries.remove()
                scopes.remove(block.header)
                continue
            }
            val scope = scopes.getValue(block.header)
            scope.level = path.size + 1
            scope.parent = path.lastOrNull()
            path.addLast(scope)
        }
    }

    private class Token(val symbol: Char, val pos: Long, val row: FoldLine)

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
        fun scan(file: TextFile, source: Page, entire: Boolean, folds: List<Block>, lang: String = languageOf(file.path), check: () -> Unit): CodeStructure {
            val collectGuides = !entire || file.size <= FULL_ANALYSIS_LIMIT
            val result = CodeStructure(entire, collectGuides)
            val syntax = Syntax(if (lang == "plaintext") "kotlin" else lang)
            val stack = ArrayDeque<Token>()
            val generics = lang == "plaintext" || lang in AngleSyntax.genericLanguages
            val markup = if (lang == "html" || lang == "xml") MarkupFolds(lang == "html", file.charset, result) else null
            val jsx = if (lang == "javascriptreact" || lang == "typescriptreact") MarkupFolds(false, file.charset, result, fragments = true) else null
            val lines = LineFolds(lang, result)
            val embedded = if (markup != null) Syntax("javascript") else null
            var embeddedPrior: String? = null
            fun discardAngles() {
                while (stack.lastOrNull()?.symbol == '<') stack.removeLast()
            }
            val codec = file.charset
            var prior: String? = null
            var line = 0
            var previousTitle = ""
            fun scanCode(text: String, offset: Long, row: FoldLine, colors: LineColors) {
                var span = 0
                var from = 0
                var pos = offset
                for ((i, c) in text.withIndex()) {
                    val angle = c == '<' || c == '>'
                    val boundary = generics && (c == ';' || c == '{' || c == '}' ||
                        c == '&' && text.getOrNull(i + 1) == '&' || c == '|' && text.getOrNull(i + 1) == '|')
                    if (c !in OPEN && c !in CLOSE && !boundary && !(angle && generics)) continue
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
                    if (collectGuides) pos += text.substring(from, i).toByteArray(codec).size
                    from = i
                    if (c in OPEN || c == '<') {
                        if (stack.size < 8192) stack.addLast(Token(c, pos, row))
                    } else {
                        if (c != '>') discardAngles()
                        val open = stack.lastOrNull() ?: continue
                        if (c != '>' && open.symbol.partner() != c) continue
                        stack.removeLast()
                        result.guides.pair(open.pos, pos, stack.size)
                        if (line > open.row.number) {
                            result.guides.add(open.pos, pos, minOf(open.row.indent, row.indent))
                            result.range(open.row, row)
                        }
                    }
                }
            }
            fun visit(text: String, offset: Long, end: Long, header: Long = offset) {
                check()
                val title = if (text.trim() == "{" && previousTitle.isNotBlank()) "$previousTitle {" else text.take(512)
                previousTitle = text.take(512)
                var indent = 0
                for (ch in text) {
                    if (ch != ' ' && ch != '\t') break
                    indent += if (ch == '\t') tabAdvance(indent) else 1
                }
                val row = FoldLine(line, header, end, indent, title)
                val colors = syntax.line(text, prior)
                val scan = lines.visit(text, row, prior, colors)
                prior = colors.continuation
                if (!scan) return
                if (markup != null) {
                    var inCode = false
                    markup.scan(text, row, offset) { part, byte, _ ->
                        val tokens = embedded!!.line(part, embeddedPrior)
                        embeddedPrior = tokens.continuation
                        inCode = true
                        scanCode(part, byte, row, tokens)
                    }
                    if (!inCode && text.isNotBlank()) embeddedPrior = null
                } else {
                    if (jsx != null && (text.contains('<') || text.contains('>'))) {
                        val masked = StringBuilder(text)
                        for (ink in colors.spans) if (ink.color == Syntax.COMMENT || ink.color == Syntax.STRING) {
                            for (i in ink.start until ink.end) if (text[i] == '<' || text[i] == '>') masked[i] = ' '
                        }
                        jsx.scan(masked.toString(), row, offset) { _, _, _ -> }
                    }
                    scanCode(text, offset, row, colors)
                }
            }
            if (entire) {
                file.scanLines(check) { text, offset, end ->
                    if (text.length > 32768) {
                        // Bound the lexer even for minified input.
                        var column = 0
                        var byte = offset
                        while (column < text.length) {
                            var cut = minOf(text.length, column + 32768)
                            if (cut < text.length && text[cut].isLowSurrogate()) cut--
                            val chunk = text.substring(column, cut)
                            visit(chunk, byte, end, offset)
                            byte += chunk.toByteArray(codec).size
                            column = cut
                        }
                    } else visit(text, offset, end)
                    line++
                }
            } else for (row in source.rows) {
                if (row.editable) visit(row.text, row.offset, row.end)
                if (row.delimiter.isNotEmpty()) line += 1 + (folds.atBody(row.end)?.hidden ?: 0)
                else if (row.end == file.size && row.offset < row.end) line++
            }
            if (entire || source.rows.last().end == file.size) lines.finish(line, file.size)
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
    fun containing(pos: Long): Block? {
        val index = folds.binarySearchBy(pos) { it.body }.let { if (it < 0) -it - 2 else it }
        return folds.getOrNull(index)?.takeIf { pos <= it.end }
    }
    val target = containing(at)?.takeIf { at < it.end }?.header ?: at
    var source = editorPage(target, dragRows)
    // When scrolling up, the left edge can land inside a skipped interval.
    // Recover the header as well so prefetch can move past the closing brace.
    containing(source.rows.first().offset)?.let { fold ->
        source = editorPage(fold.header, dragRows)
        // Do not repeatedly page backwards through thousands of adjacent folds.
        val skip = containing(source.rows.first().offset)
        if (skip != null && skip.end > source.rows.first().offset) {
            val rows = source.rows.dropWhile { it.offset < skip.end }
            if (rows.isNotEmpty()) source = Page(rows, 0)
        }
    }
    val first = source.rows.first().offset
    val number = source.firstLine
    val rows = ArrayList<Row>()
    var next = first
    val firstFold = folds.binarySearchBy(first) { it.header }.let { if (it < 0) -it - 1 else it }
    for (i in firstFold until folds.size) {
        val fold = folds[i]
        if (fold.end <= next) continue
        if (rows.size > 800 && fold.header > target) return Page(rows, rows.indexOfLast { it.offset <= target }.coerceAtLeast(0), number)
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
