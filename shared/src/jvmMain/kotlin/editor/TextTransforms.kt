package com.helloluckyhuang.mytextediter.editor

import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.text.atColumn
import com.helloluckyhuang.mytextediter.text.column
import com.helloluckyhuang.mytextediter.text.editorPage
import com.helloluckyhuang.mytextediter.text.graphemeFloor
import com.helloluckyhuang.mytextediter.text.wordPart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun TextFile.boundsAt(at: Long): Pair<Long, Long> {
    val context = currentCoroutineContext()
    return lineBounds(Row(at, at, "", true, "", true)) { context.ensureActive() }
}

private val TextFile.unitBytes get() = if (bom == 2) 2 else 1

// Inspect only ASCII delimiters. The code point before a newline may be multibyte.
internal fun TextFile.beforeDelimiter(at: Long): Long {
    val step = unitBytes
    if (at <= bom) return at
    val prev = at - step
    val crlf = prev - step >= bom && selectedText(prev, at) == "\n" &&
        runCatching { selectedText(prev - step, prev) }.getOrNull() == "\r"
    return if (crlf) prev - step else prev
}

internal enum class Transform(val label: String) {
    Ascending("按行升序排列"), Descending("按行降序排列"), Reverse("反转行顺序"), Unique("删除重复行"),
    Trim("删除行尾空白"), Join("合并行"), Upper("大写"), Lower("小写"), Camel("小驼峰命名"),
    Pascal("大驼峰命名"), Snake("下划线命名"), Kebab("短横线命名"), Block("切换块注释")
}

private val separators = Regex("""[^\p{L}\p{M}\p{N}]+|(?<=[\p{Ll}\p{N}])(?=\p{Lu})|(?<=\p{Lu})(?=\p{Lu}\p{Ll})""")
private fun Transform.identifier(value: String): String {
    val words = value.split(separators).filter { it.isNotEmpty() }.map { it.lowercase() }
    if (words.isEmpty()) return value
    return when (this) {
        Transform.Snake -> words.joinToString("_")
        Transform.Kebab -> words.joinToString("-")
        else -> words.mapIndexed { i, word ->
            if (i == 0 && this == Transform.Camel) word else word.replaceFirstChar { it.titlecase() }
        }.joinToString("")
    }
}

private fun StringBuilder.trimPadding() {
    while (isNotEmpty() && (last() == ' ' || last() == '\t')) setLength(length - 1)
}

private val newline = Regex("""\r\n?|\n""")
private fun Transform.rewrite(value: String): String {
    when (this) {
        Transform.Upper -> return value.uppercase()
        Transform.Lower -> return value.lowercase()
        Transform.Camel, Transform.Pascal, Transform.Snake, Transform.Kebab -> return identifier(value)
        Transform.Trim -> return buildString(value.length) {
            for (ch in value) {
                if (ch == '\r' || ch == '\n') trimPadding()
                append(ch)
            }
            trimPadding()
        }
        else -> Unit
    }
    val lines = ArrayList<String>()
    val delimiters = ArrayList<String>()
    var at = 0
    for (match in newline.findAll(value)) {
        require(lines.size < 200_000) { "一次最多处理 20 万行，请缩小选区" }
        lines.add(value.substring(at, match.range.first))
        delimiters.add(match.value)
        at = match.range.last + 1
    }
    if (at < value.length) lines.add(value.substring(at))
    if (lines.size < 2) return value
    val tail = if (lines.size == delimiters.size) delimiters.last() else ""
    val result = when (this) {
        Transform.Ascending -> lines.sorted()
        Transform.Descending -> lines.sortedDescending()
        Transform.Reverse -> lines.asReversed()
        Transform.Unique -> lines.distinct()
        Transform.Join -> return buildString {
            append(lines.first())
            for (i in 1..lines.lastIndex) {
                val next = lines[i].trimStart(' ', '\t')
                if (next.isEmpty()) continue
                if (isNotEmpty() && !last().isWhitespace()) append(' ')
                append(next)
            }
            append(tail)
        }
        else -> error("Expected a line operation")
    }
    return buildString {
        result.forEachIndexed { i, line ->
            if (i > 0) append(delimiters[i - 1])
            append(line)
        }
        append(tail)
    }
}

private data class Replacement(val from: Long, val to: Long, val text: String, val left: Long, val right: Long)

internal fun DocumentState.transform(action: Transform) = enqueue {
    if (secondary.isNotEmpty()) return@enqueue report("请按 Esc 退出多光标后执行转换")
    val a = start
    val b = end
    val selected = a != b
    val forward = caret == b
    val lineMode = action in setOf(Transform.Ascending, Transform.Descending, Transform.Reverse,
        Transform.Unique, Transform.Trim, Transform.Join)
    val xml = languageOf(file.path) in setOf("html", "xml", "markdown")
    readForEdit({ snapshot ->
        var from = a
        var to = b
        if (lineMode) {
            if (!selected && action != Transform.Join) {
                from = snapshot.bom.toLong()
                to = snapshot.size
            } else {
                val bounds = snapshot.boundsAt(a)
                from = bounds.first
                to = if (!selected) snapshot.boundsAt(bounds.second).second else {
                    val last = snapshot.boundsAt(b)
                    if (last.first == b) b else last.second
                }
            }
        } else if (!selected && action != Transform.Block) {
            val row = snapshot.editorPage(a).let { it.rows[it.index(a)] }
            var i = row.column(a, snapshot.charset)
            var j = i
            while (i > 0 && wordPart(row.text.codePointBefore(i))) i -= Character.charCount(row.text.codePointBefore(i))
            while (j < row.text.length && wordPart(row.text.codePointAt(j))) j += Character.charCount(row.text.codePointAt(j))
            from = row.atColumn(i, snapshot.charset)
            to = row.atColumn(j, snapshot.charset)
        }
        require(to - from <= 8L * 1024 * 1024) { "一次最多转换 8 MiB，请缩小选区" }
        val old = snapshot.selectedText(from, to)
        if (action in setOf(Transform.Camel, Transform.Pascal, Transform.Snake, Transform.Kebab))
            require(old.length <= 65536) { "命名转换最多支持 65536 个字符" }
        fun String.bytes() = toByteArray(snapshot.charset).size
        if (action == Transform.Block) {
            val (open, close) = if (xml) "<!--" to "-->" else "/*" to "*/"
            if (old.length >= open.length + close.length && old.startsWith(open) && old.endsWith(close)) {
                val plain = old.removePrefix(open).removeSuffix(close)
                Replacement(from, to, plain, from, from + plain.bytes())
            } else {
                val left = from - open.bytes()
                val right = to + close.bytes()
                if (left >= snapshot.bom && right <= snapshot.size &&
                    runCatching { snapshot.selectedText(left, right) }.getOrNull() == open + old + close)
                    Replacement(left, right, old, left, left + old.bytes())
                else Replacement(from, to, open + old + close, from + open.bytes(), to + open.bytes())
            }
        } else {
            val text = action.rewrite(old)
            if (text == old) null else {
                val last = from + text.bytes()
                if (lineMode && !selected) {
                    val pos = if (action == Transform.Join) from + old.takeWhile { it != '\n' && it != '\r' }.bytes()
                        else from + text.take(mappedColumn(text, a - from, snapshot)).bytes()
                    Replacement(from, to, text, pos, pos)
                } else Replacement(from, to, text, from, last)
            }
        }
    }) { result ->
        if (result != null) with(result) {
            replace(from, to, text, if (forward) right else left, if (forward) left else right)
        }
    }
}

// Keep the same logical line and column after a document-wide edit.
private fun mappedColumn(text: String, byteOffset: Long, file: TextFile): Int {
    val prefix = file.selectedText(file.bom.toLong(), file.bom + byteOffset)
    var line = 0
    var start = 0
    for (match in newline.findAll(prefix)) {
        line++
        start = match.range.last + 1
    }
    var target = 0
    for (match in newline.findAll(text)) {
        if (line-- == 0) return text.graphemeFloor(minOf(match.range.first, target + prefix.length - start))
        target = match.range.last + 1
    }
    return text.graphemeFloor(minOf(text.length, target + prefix.length - start))
}
