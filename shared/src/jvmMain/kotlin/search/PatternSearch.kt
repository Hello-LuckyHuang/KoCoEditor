package com.helloluckyhuang.mytextediter.search

import com.helloluckyhuang.mytextediter.editor.CURSOR_LIMIT
import com.helloluckyhuang.mytextediter.editor.Span
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.text.wordPart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.regex.Matcher
import java.util.regex.Pattern

// Java's backtracking matcher doesn't honor interruption. Check cancellation
// and the work deadline even inside one expensive find().
private class SearchInput(val raw: String, val check: () -> Unit) : CharSequence {
    private var reads = 0
    override val length get() = raw.length
    override fun get(index: Int): Char {
        if (++reads % 4096 == 0) check()
        return raw[index]
    }
    override fun subSequence(startIndex: Int, endIndex: Int) = raw.subSequence(startIndex, endIndex)
    override fun toString() = raw
}

private const val MAX_RESULT = 16 * 1024 * 1024
private fun StringBuilder.put(value: String) {
    require(length + value.length <= MAX_RESULT) { "替换结果过大" }
    append(value)
}

private fun Matcher.expand(template: String, eol: String): String = buildString {
    var i = 0
    var mode = ' '
    while (i < template.length) {
        val c = template[i++]
        val next = template.getOrNull(i)
        when {
            c == '\\' && next != null -> {
                i++
                when (next) {
                    'n' -> put(eol)
                    't' -> append('\t')
                    'r' -> append('\r')
                    '\\' -> append('\\')
                    'u', 'l', 'U', 'L' -> mode = next
                    else -> append('\\').append(next)
                }
            }
            c == '$' && next == '$' -> { append('$'); i++ }
            c == '$' && next != null && (next in '0'..'9' || next == '&') -> {
                i++
                var group = next.digitToIntOrNull() ?: 0
                val second = template.getOrNull(i)?.digitToIntOrNull()
                if (second != null && next != '&' && group * 10 + second <= groupCount()) {
                    group = group * 10 + second
                    i++
                }
                if (group > groupCount()) { append('$').append(next); continue }
                val value = group(group).orEmpty()
                put(when (mode) {
                    'u' -> value.replaceFirstChar { it.uppercase() }
                    'l' -> value.replaceFirstChar { it.lowercase() }
                    'U' -> value.uppercase()
                    'L' -> value.lowercase()
                    else -> value
                })
                mode = ' '
            }
            else -> append(c)
        }
    }
}

internal suspend fun TextFile.scan(term: String, options: SearchOptions, action: SearchAction,
                                   current: Span, skipEmpty: Boolean, template: String, eol: String,
                                   previewLimit: Int? = null): SearchResult {
    require(size - bom <= 8L * 1024 * 1024) { "此操作限 8 MiB，较大文件可用区分大小写的字面查找" }
    require(term.isNotEmpty()) { "请输入查找内容" }
    val original = selectedText(bom.toLong(), size)
    if (previewLimit != null) require('\u0000' !in original) { "二进制内容" }
    // A regex \n should match a Windows line break. Keep untouched bytes in
    // the original text, including mixed endings. Explicit \r uses raw mode.
    val normalize = options.regex && "\\r" !in term && '\r' in original
    val raw = if (normalize) original.replace("\r\n", "\n").replace('\r', '\n') else original
    var mapped = 0
    var sourceIndex = 0
    fun originalIndex(index: Int): Int {
        if (!normalize) return index
        while (mapped < index) {
            if (original[sourceIndex++] == '\r' && original.getOrNull(sourceIndex) == '\n') sourceIndex++
            mapped++
        }
        return sourceIndex
    }
    val flags = Pattern.MULTILINE or if (options.matchCase) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    val source = if (options.regex) term else Pattern.quote(term)
    val context = currentCoroutineContext()
    val deadline = System.nanoTime() + 3_000_000_000L
    fun checkTime() {
        context.ensureActive()
        require(System.nanoTime() < deadline) { "匹配超时，请简化表达式" }
    }
    val matcher = Pattern.compile(source, flags).matcher(SearchInput(raw, ::checkTime))
    val all = action == SearchAction.ReplaceAll
    val output = if (all) StringBuilder() else null
    fun boundary(i: Int) = i == 0 || i == raw.length ||
        !raw[i].isLowSurrogate() && !(raw[i] == '\n' && raw[i - 1] == '\r')
    val backward = action == SearchAction.Previous
    val target = if (all || action == SearchAction.SelectAll) 0 else
        selectedText(bom.toLong(), if (backward) current.start else current.end).let {
            if (normalize) it.replace("\r\n", "\n").length else it.length
        }
    var first = -1
    var last = -1
    var chosen = -1
    var chosenEnd = -1
    var count = 0
    var copied = 0
    var byte = bom.toLong()
    var column = 0
    fun offset(i: Int): Long {
        val index = originalIndex(i)
        byte += original.substring(column, index).toByteArray(charset).size
        column = index
        return byte
    }
    fun span(a: Int, b: Int) = Span(offset(a), offset(b))
    fun replacement(): String {
        if (!options.regex) return template
        val value = matcher.expand(template, if (normalize) "\n" else eol)
        return if (normalize) value.replace("\r\n", "\n").replace("\n", eol) else value
    }
    val spans = ArrayList<Span>()
    while (matcher.find()) {
        if (count % 1024 == 0) checkTime()
        val a = matcher.start()
        val b = matcher.end()
        if (!boundary(a) || !boundary(b)) continue
        if (options.wholeWord && (a > 0 && wordPart(raw.codePointBefore(a)) ||
                b < raw.length && wordPart(raw.codePointAt(b)))) continue
        count++
        when (action) {
            SearchAction.ReplaceAll -> {
                output!!.put(original.substring(copied, originalIndex(a)))
                output.put(replacement())
                copied = originalIndex(b)
            }
            SearchAction.SelectAll -> {
                if (previewLimit != null && count > previewLimit) continue
                require(count <= CURSOR_LIMIT) { "匹配超过 $CURSOR_LIMIT 处，请缩小匹配范围" }
                spans.add(span(a, b))
            }
            SearchAction.Replace -> {
                if (a == target || b == target) {
                    val hit = span(a, b)
                    if (hit == current) return SearchResult(listOf(hit), 1,
                        replacement())
                }
            }
            else -> {
                if (skipEmpty && a == b && a == target) continue
                if (first < 0 || backward) { first = a; last = b }
                if (if (backward) b <= target else a >= target && chosen < 0) {
                    chosen = a
                    chosenEnd = b
                }
            }
        }
    }
    if (output != null) {
        output.put(original.substring(copied))
        return SearchResult(emptyList(), count, output.toString())
    }
    if (chosen >= 0) spans.add(span(chosen, chosenEnd))
    else if (first >= 0) spans.add(span(first, last))
    return SearchResult(spans, count)
}
