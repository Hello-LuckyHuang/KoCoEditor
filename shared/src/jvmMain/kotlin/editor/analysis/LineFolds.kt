package com.helloluckyhuang.mytextediter.editor.analysis

import com.helloluckyhuang.mytextediter.language.LineColors
import com.helloluckyhuang.mytextediter.language.Syntax

internal enum class FoldKind { Code, Comment, Imports, Region, StringLiteral, Heading, Indent }
internal class FoldLine(val number: Int, val start: Long, val end: Long, val indent: Int, val title: String)

// Providers which operate on logical lines and share the syntax highlighter's
// continuation state. No extra file reads or per-language document copies.
internal class LineFolds(private val lang: String, private val tree: CodeStructure) {
    private val regions = ArrayDeque<FoldLine>()
    private val sections = ArrayDeque<Pair<Int, FoldLine>>()
    private val indents = ArrayDeque<FoldLine>()
    private var last: FoldLine? = null
    private var lastOpensIndent = false
    private var comment: FoldLine? = null
    private var imports: FoldLine? = null
    private var multiline: FoldLine? = null
    private var fence: Pair<String, FoldLine>? = null
    private val indentBased = lang == "yaml" || lang == "plaintext" || lang == "python"
    private val keywords = ArrayDeque<Pair<String, FoldLine>>()

    private fun section(level: Int, row: FoldLine) {
        while (sections.isNotEmpty() && sections.last().first >= level)
            tree.range(sections.removeLast().second, row, FoldKind.Heading)
        if (level > 0) sections.addLast(level to row)
    }

    private fun indent(row: FoldLine) {
        val previous = last ?: return
        while (indents.isNotEmpty() && indents.last().indent >= row.indent) {
            tree.range(indents.removeLast(), previous, FoldKind.Indent, true)
        }
        if (row.indent > previous.indent && lastOpensIndent) indents.addLast(previous)
    }

    private fun group(row: FoldLine, line: Boolean, isImport: Boolean) {
        if (!line) {
            comment?.let { tree.range(it, row, FoldKind.Comment) }
            comment = null
        } else if (comment == null) comment = row
        if (!isImport) {
            imports?.let { tree.range(it, row, FoldKind.Imports) }
            imports = null
        } else if (imports == null) imports = row
    }

    fun visit(text: String, row: FoldLine, prior: String?, colors: LineColors): Boolean {
        val s = text.trimStart()
        if (lang == "markdown") {
            val active = fence
            if (active != null) {
                if (s.startsWith(active.first) && s.trimEnd().all { it == active.first[0] }) {
                    tree.range(active.second, row)
                    fence = null
                }
                return false
            }
            if (s.startsWith("~~~") || s.startsWith("```")) {
                fence = s.takeWhile { it == s[0] } to row
                return false
            }
            val level = s.takeWhile { it == '#' }.length
            if (level in 1..6 && s.getOrNull(level)?.isWhitespace() != false) section(level, row)
            return false
        }
        val first = colors.spans.firstOrNull()
        val isComment = first?.color == Syntax.COMMENT && first.start == text.length - s.length
        val marker = if (prior == null && (isComment || s.startsWith('#') || s.startsWith("<!--"))) region.find(s) else null
        if (marker != null) {
            if (marker.groupValues[1].isEmpty()) regions.addLast(row)
            else if (regions.isNotEmpty()) tree.range(regions.removeLast(), row, FoldKind.Region)
        }
        if (lang == "html" || lang == "xml") return true
        if (prior != null && (colors.continuation != prior || first?.end?.let { it < text.length } == true)) {
            multiline?.let { tree.range(it, row, if (first?.color == Syntax.COMMENT) FoldKind.Comment else FoldKind.StringLiteral,
                first?.end?.let { text.substring(it).isBlank() } == true) }
            multiline = null
        }
        if (colors.continuation != null && multiline == null) multiline = row
        val lineComment = isComment && marker == null && prior == null && colors.continuation == null &&
            (s.startsWith("//") || s.startsWith('#') || s.startsWith("--"))
        val include = prior == null && !isComment && (s.startsWith("import ") || s.startsWith("#include ") ||
            s.startsWith("using ") && lang == "csharp" || s.startsWith("from ") && lang == "python" && " import " in s)
        group(row, lineComment, include)
        if (s.isEmpty() || isComment) return true
        if (prior != null) {
            if (indentBased) {
                last = row
                lastOpensIndent = false
            }
            return true
        }
        if (indentBased) {
            indent(row)
            last = row
            val codeEnd = colors.spans.firstOrNull { it.color == Syntax.COMMENT }?.start ?: text.length
            lastOpensIndent = lang != "python" || text.take(codeEnd).trimEnd().endsWith(':')
        }
        if ((lang == "toml" || lang == "ini") && s.startsWith('[') && ']' in s) section(1, row)
        if (lang == "sql" || lang == "lua" || lang == "shellscript") {
            val token = s.takeWhile { it.isLetter() }.lowercase()
            val close = when (lang) {
                "sql" -> if (token == "begin" || token == "case") "end" else null
                "lua" -> when {
                    token == "repeat" -> "until"
                    token in luaBlocks || s.startsWith("local function ") -> "end"
                    else -> null
                }
                else -> when (token) {
                    "if" -> "fi"
                    "while", "until", "for", "select" -> "done"
                    "case" -> "esac"
                    else -> null
                }
            }
            if (close != null && !s.trimEnd(' ', ';').endsWith(" $close", ignoreCase = true)) keywords.addLast(close to row)
            else if (keywords.lastOrNull()?.first == token) tree.range(keywords.removeLast().second, row)
        }
        return marker == null
    }

    fun finish(line: Int, size: Long) {
        val eof = FoldLine(line, size, size, -1, "")
        group(eof, false, false)
        section(0, eof)
        if (indentBased) indent(eof)
        fence?.let { tree.range(it.second, eof) }
    }

    companion object {
        private val region = Regex("""^(?://+|--|<!--|/\*+)?\s*#?\s*(end)?region\b""", RegexOption.IGNORE_CASE)
        private val luaBlocks = setOf("function", "if", "while", "for", "do")
    }
}
