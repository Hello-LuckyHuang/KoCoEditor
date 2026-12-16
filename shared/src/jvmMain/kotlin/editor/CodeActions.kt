package com.helloluckyhuang.mytextediter.editor

import com.helloluckyhuang.mytextediter.language.CLOSE
import com.helloluckyhuang.mytextediter.language.escapedAt
import com.helloluckyhuang.mytextediter.language.partner
import com.helloluckyhuang.mytextediter.language.quoteEnd
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.atColumn
import com.helloluckyhuang.mytextediter.text.column

private const val chineseOpen = "（【《「『〈〔"
internal const val chineseClose = "）】》」』〉〕"
internal fun Char.pairedEnd() = partner() ?: chineseClose.getOrNull(chineseOpen.indexOf(this))
internal fun DocumentState.pairEnabled(c: Char) = when {
    c in chineseOpen || c in chineseClose || c in "“”‘’" -> Appearance.current.chinese && languageId == "markdown"
    c.quoteEnd() != null -> Appearance.current.quotes
    else -> Appearance.current.pairs
}

internal fun DocumentState.typeText(value: String) = enqueue {
    if (secondary.isNotEmpty()) return@enqueue editMany(value, typing = true)
    val c = value.singleOrNull()
    if (c == null || !pairEnabled(c)) return@enqueue insertNow(value)
    val quote = c.quoteEnd()
    val close = quote ?: c.pairedEnd()
    val closing = c in CLOSE || c in chineseClose || c == '”' || c == '’' || quote == c
    when {
        close != null && start < end -> surround(c, close)
        start < end || close == null && !closing -> insertNow(value)
        else -> atCaret { _, _ ->
            val row = sourcePage.rows[sourcePage.index(caret)]
            val col = row.column(caret, file.charset)
            val next = row.text.getOrNull(col)
            val bytes = value.toByteArray(file.charset).size
            when {
                (quote != null || c == '”' || c == '’') && row.text.escapedAt(col) -> insertNow(value)
                closing && next == c -> move(caret + bytes, false)
                c == '\'' && row.text.getOrNull(col - 1)?.isLetterOrDigit() == true -> insertNow(value)
                close != null -> replace(caret, caret, value + close, caret + bytes)
                else -> insertNow(value)
            }
        }
    }
}

internal fun DocumentState.newLine() = enqueue {
    if (secondary.isNotEmpty()) return@enqueue editMany(eol, newline = true)
    if (!loaded(start)) return@enqueue insertNow(eol)
    val row = sourcePage.rows[sourcePage.index(start)]
    val prefix = row.text.take(row.column(start, file.charset))
    val indent = prefix.takeWhile { it == ' ' || it == '\t' }
    val closing = prefix.trimEnd().lastOrNull()?.partner()
    val inner = if (closing != null || prefix.trimEnd().endsWith(':'))
        indent + indentUnit else indent
    val before = eol + inner
    val after = if (start == end && closing != null && row.text.getOrNull(prefix.length) == closing) eol + indent else ""
    replace(start, end, before + after, start + before.toByteArray(file.charset).size)
}

internal enum class LineAction { Indent, Outdent, Comment, CopyUp, Duplicate, Delete, Up, Down }

internal fun DocumentState.lines(action: LineAction, tab: Boolean = false) = enqueue {
    if (secondary.isNotEmpty()) {
        if (tab && action == LineAction.Indent) return@enqueue editMany(indentUnit)
        return@enqueue report("请按 Esc 退出多光标后执行行操作")
    }
    if (tab && action == LineAction.Indent && start == end) return@enqueue insertNow(indentUnit)
    if (!loaded(start) || !loaded(end)) return@enqueue report("所选行超出当前读取范围")
    val rows = sourcePage.rows
    val a = sourcePage.index(start)
    val b = sourcePage.index(if (end > start) end - 1 else end)
    val lo = if (action == LineAction.Up) a - 1 else a
    val hi = if (action == LineAction.Down) b + 1 else b
    if (lo < 0 || hi > rows.lastIndex) return@enqueue
    val block = rows.subList(lo, hi + 1)
    if (block.any { !it.editable || it.continued || it.delimiter.isEmpty() && it.end != file.size } ||
        block.zipWithNext().any { (x,y) -> x.end != y.offset }) return@enqueue report("请先展开折叠或选取完整行")
    val first = block.first()
    val last = block.last()
    val codec = file.charset
    val text = block.map { it.text }.toMutableList()
    val marker = when (languageId) {
        "python", "toml", "yaml", "powershell", "shellscript" -> "#"
        "sql", "lua" -> "--"
        "html", "xml", "markdown" -> "<!--"
        else -> "//"
    }
    val uncomment = text.all { it.isBlank() || it.trimStart().startsWith(marker) }
    when (action) {
        LineAction.Delete -> {
            val from = if (last.end == file.size && last.delimiter.isEmpty() && lo > 0 && rows[lo-1].end == first.offset)
                first.offset - rows[lo-1].delimiter.toByteArray(codec).size else first.offset
            return@enqueue replace(from, last.end, "")
        }
        LineAction.CopyUp, LineAction.Duplicate -> {
            val copy = block.joinToString("") { it.text + it.delimiter }
            val sep = if (last.delimiter.isEmpty()) eol else ""
            val shift = if (action == LineAction.CopyUp) 0L else last.end + sep.toByteArray(codec).size - first.offset
            val anchor = if (caret == start) end else start
            return@enqueue replace(last.end, last.end, sep + copy, caret + shift, anchor + shift)
        }
        LineAction.Up -> text.add(text.removeAt(0))
        LineAction.Down -> text.add(0, text.removeAt(text.lastIndex))
        else -> for (i in text.indices) {
            val s = text[i]
            val pad = s.takeWhile { it == ' ' || it == '\t' }
            val code = s.drop(pad.length)
            text[i] = when (action) {
                LineAction.Indent -> indentUnit + s
                LineAction.Outdent -> if (s.startsWith('\t')) s.drop(1) else s.drop(s.takeWhile { it == ' ' }.length.coerceAtMost(if (indentUnit == "\t") 4 else indentUnit.length))
                else -> when {
                    code.isEmpty() -> s
                    uncomment -> pad + code.removePrefix(marker).removePrefix(" ").let {
                        if (marker == "<!--") it.removeSuffix(" -->") else it
                    }
                    else -> "$pad$marker $code" + if (marker == "<!--") " -->" else ""
                }
            }
        }
    }
    val parts = text.mapIndexed { i, s -> s + block[i].delimiter }
    val delta = when (action) { LineAction.Down -> 1; LineAction.Up -> -1; else -> 0 }
    val left = a - lo + delta
    val right = b - lo + delta
    val at = first.offset + parts.take(left).sumOf { it.toByteArray(codec).size }
    val to = if (start == end) {
        val old = rows[a]
        val col = (old.column(caret, codec) + text[left].length - old.text.length).coerceIn(0, text[left].length)
        at + text[left].take(col).toByteArray(codec).size
    } else at + parts.subList(left, right + 1).sumOf { it.toByteArray(codec).size }
    replace(first.offset, last.end, parts.joinToString(""), to, if (start == end) to else at)
}

internal fun DocumentState.insertLine(above: Boolean) = enqueue {
    if (secondary.isNotEmpty()) return@enqueue report("多光标换行请使用 Enter")
    atCaret { _, _ ->
        val row = sourcePage.rows[sourcePage.index(caret)]
        if (row.continued || row.delimiter.isEmpty() && row.end != file.size)
            return@atCaret report("当前行过长，无法自动插行")
        val indent = row.text.takeWhile { it == ' ' || it == '\t' }
        val at = if (above) row.offset else row.atColumn(row.text.length, file.charset)
        if (above) replace(at, at, indent + eol, at + indent.toByteArray(file.charset).size)
        else replace(at, at, eol + indent)
    }
}
