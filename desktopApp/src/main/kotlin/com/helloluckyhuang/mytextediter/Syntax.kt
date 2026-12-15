package com.helloluckyhuang.mytextediter

import java.awt.Color
import java.nio.file.Path

internal fun languageOf(path: Path?): String = when (path?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase()) {
    "kt", "kts" -> "kotlin"
    "py", "pyi", "pyw" -> "python"
    "js", "mjs", "cjs" -> "javascript"
    "jsx" -> "javascriptreact"
    "ts", "mts", "cts" -> "typescript"
    "tsx" -> "typescriptreact"
    "h", "c" -> "c"
    "cpp", "cc", "cxx", "hpp", "hxx" -> "cpp"
    "cs" -> "csharp"
    "rs" -> "rust"
    "ps1", "psm1" -> "powershell"
    "sh", "bash", "zsh" -> "shellscript"
    "yaml", "yml" -> "yaml"
    "java", "go", "json", "jsonc", "sql", "log", "toml", "ini", "lua", "php", "swift", "dart", "css", "html", "xml", "md" ->
        path.fileName.toString().substringAfterLast('.').lowercase().let { if (it == "md") "markdown" else it }
    else -> "plaintext"
}

private fun String.words() = split(' ').toSet()

internal data class Ink(val start: Int, val end: Int, val color: Color)
internal data class LineColors(val spans: List<Ink>, val continuation: String?)

// Immutable per-window settings. The same lexer can run on Swing and on the
// background worker which renders a new page during a scrollbar drag.
internal class Syntax(val language: String, terms: List<String> = emptyList()) {
    private val custom = terms.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    val active = language != "plaintext" || custom.isNotEmpty()
    private val hash = language in setOf("python", "yaml", "toml", "shellscript", "powershell", "ini")
    private val dash = language == "sql" || language == "lua"
    private val markup = language == "html" || language == "xml"
    private val slash = !hash && !dash && !markup && language !in setOf("plaintext", "log", "json", "markdown")
    private val plain = language == "plaintext" || language == "log"
    private val insensitive = language in setOf("sql", "log", "powershell", "yaml")
    private val keywords = when (language) {
        "python" -> "as assert async await break class continue def del elif else except False finally for from global if import in is lambda None nonlocal not or and pass raise return True try while with yield match case"
        "kotlin" -> "abstract actual annotation as break by catch class companion const constructor continue crossinline data do dynamic else enum expect external final finally for fun get if import in infix init inline inner interface internal is lateinit noinline object open operator out override package private protected public reified return sealed set super suspend tailrec this throw try typealias typeof val var vararg when where while"
        "sql" -> "add all alter and as asc begin between by case commit constraint create database default delete desc distinct drop else end exists from full group having in index inner insert into is join key left like limit not offset on or order outer primary references right rollback select set table then union unique update values view when where with"
        "json", "jsonc", "yaml", "toml", "ini", "log", "plaintext", "css", "html", "xml", "markdown" -> ""
        "powershell", "shellscript" -> "begin break case catch continue do done echo elif else end esac exit export fi finally for foreach function if in local param process return switch then throw trap try until while"
        "rust" -> "as async await break const continue crate dyn else enum extern fn for if impl in let loop match mod move mut pub ref return self Self static struct super trait type unsafe use where while"
        "go" -> "break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var"
        "lua" -> "and break do else elseif end for function goto if in local nil not or repeat return then until while"
        else -> "abstract as async await base bool boolean break byte case catch char class const continue debugger declare default delete do double else enum export extends extern final finally float for foreach from function get if implements import in instanceof int interface internal is let long namespace native new of override package private protected public readonly record return sealed set short signed sizeof static string struct super switch synchronized template this throw throws try type typedef typename typeof union unsigned using var virtual void volatile while yield"
    }.words()
    private val literals = "true false null undefined NaN Infinity".words()

    fun line(s: String, prior: String? = null): LineColors {
        if (!active) return LineColors(emptyList(), null)
        val spans = ArrayList<Ink>()
        var i = 0
        var block = prior
        while (i < s.length) {
            val a = i
            val ch = s[i]
            var color: Color? = null
            if (block == null) {
                val open = when {
                    slash && s.startsWith("/*", i) -> "*/"
                    markup && s.startsWith("<!--", i) -> "-->"
                    language in tripleQuoted && s.startsWith("\"\"\"", i) -> "\"\"\""
                    language == "python" && s.startsWith("'''", i) -> "'''"
                    else -> null
                }
                if (open != null) {
                    i += if (open == "-->") 4 else open.length
                    block = open
                }
            }
            when {
                block != null -> {
                    val close = s.indexOf(block, i)
                    color = if (block == "*/" || block == "-->") COMMENT else STRING
                    if (close < 0) i = s.length else {
                        i = close + block.length
                        block = null
                    }
                }
                hash && ch == '#' || slash && s.startsWith("//", i) || dash && s.startsWith("--", i) -> {
                    i = s.length
                    color = COMMENT
                }
                !plain && (ch == '"' || ch == '\'' || ch == 96.toChar()) -> {
                    i++
                    while (i < s.length) {
                        val c = s[i++]
                        if (c == '\\' && i < s.length) i++ else if (c == ch) break
                    }
                    color = if (s.getOrNull(i) == ':') KEY else STRING
                }
                !plain && ch.isDigit() -> {
                    i++
                    while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "._")) i++
                    color = NUMBER
                }
                ch.isLetter() || ch == '_' -> {
                    i++
                    while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                    val token = s.substring(a, i).let { if (insensitive) it.lowercase() else it }
                    color = when {
                        language == "log" -> when (token) {
                            "error", "fatal", "exception" -> ERROR
                            "warn", "warning" -> WARNING
                            "info", "debug", "trace" -> KEY
                            else -> null
                        }
                        plain -> null
                        token in keywords -> KEYWORD
                        token in literals -> NUMBER
                        markup && (s.getOrNull(a - 1) == '<' || s.getOrNull(a - 1) == '/') -> KEYWORD
                        s.getOrNull(i) == ':' || s.getOrNull(i) == '(' -> KEY
                        else -> null
                    }
                }
                else -> i++
            }
            if (color != null) spans.add(Ink(a, i, color))
        }
        if (custom.isEmpty()) return LineColors(spans, block)
        // Explicit literal matches take precedence, including inside strings and comments.
        val marks = ArrayList<IntRange>()
        i = 0
        while (i < s.length) {
            val term = custom.firstOrNull { s.startsWith(it, i) }
            if (term == null) i++ else {
                marks.add(i until i + term.length)
                i += term.length
            }
        }
        if (marks.isEmpty()) return LineColors(spans, block)
        val merged = ArrayList<Ink>()
        var index = 0
        for (span in spans) {
            var pos = span.start
            while (index < marks.size && marks[index].last < pos) index++
            var j = index
            while (j < marks.size && marks[j].first < span.end) {
                val mark = marks[j++]
                if (pos < mark.first) merged.add(Ink(pos, mark.first, span.color))
                pos = mark.last + 1
            }
            if (pos < span.end) merged.add(Ink(pos, span.end, span.color))
        }
        for (m in marks) merged.add(Ink(m.first, m.last + 1, MATCH))
        merged.sortBy { it.start }
        return LineColors(merged, block)
    }

    companion object {
        private val tripleQuoted = setOf("kotlin", "python", "java", "swift", "dart")
        val KEYWORD = Color(0x7139A6)
        val KEY = Color(0x005FA4)
        val STRING = Color(0x08704E)
        val NUMBER = Color(0xA74C00)
        val COMMENT = Color(0x607D68)
        val MATCH = Color(0xC00067)
        val ERROR = Color(0xBD2539)
        val WARNING = Color(0x965300)
    }
}
