package com.helloluckyhuang.mytextediter

import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

internal const val CURSOR_LIMIT = 1000
internal data class Span(val anchor: Long, val head: Long) {
    val start get() = minOf(anchor, head)
    val end get() = maxOf(anchor, head)
}

// Primary first, remaining ranges in document order. Touching selections stay distinct.
internal fun mergeSpans(values: List<Span>): List<Span> {
    if (values.size < 2) return values
    val result = ArrayList<Span>()
    var primary = 0
    for (range in values.sortedBy { it.start }) {
        val last = result.lastOrNull()
        if (last != null && (range.start < last.end ||
                range.start == last.end && (last.start == last.end || range.start == range.end))) {
            val end = maxOf(last.end, range.end)
            val direction = if (range === values.first()) range else last
            result[result.lastIndex] = if (direction.anchor <= direction.head) Span(last.start, end) else Span(end, last.start)
        } else result.add(range)
        if (range === values.first()) primary = result.lastIndex
    }
    if (primary > 0) result.add(0, result.removeAt(primary))
    return result
}

private class Rows(val file: TextFile, var page: Page) {
    fun at(pos: Long): Row {
        if (pos < page.rows.first().offset || pos >= page.rows.last().end && page.rows.last().end < file.size ||
            pos > page.rows[page.index(pos)].end) page = file.editorPage(pos)
        val row = page.rows[page.index(pos)]
        require(row.editable) { "当前行无法编辑" }
        return row
    }

    fun adjacent(pos: Long, back: Boolean, word: Boolean): Long {
        val row = at(pos)
        val col = row.column(pos, file.charset)
        if (back && col == 0 && pos > file.bom) {
            val prev = at(pos - 1)
            if (!row.continued) return prev.atColumn(prev.text.length, file.charset)
            return prev.atColumn(prev.text.adjacentBoundary(prev.text.length, true, word), file.charset)
        }
        if (!back && col == row.text.length) return row.end
        return row.atColumn(row.text.adjacentBoundary(col, back, word), file.charset)
    }
}

internal fun DocumentState.navigateMany(key: Key, extend: Boolean, ctrl: Boolean, metrics: LineMetrics,
                                        visual: Page, visible: Int) {
    val old = selections
    if (key == Key.DirectionLeft || key == Key.DirectionRight) {
        val page = sourcePage
        readForEdit({ snapshot ->
            val rows = Rows(snapshot, page)
            val left = key == Key.DirectionLeft
            old.map {
                val pos = if (!extend && it.start != it.end) {
                    if (left) it.start else it.end
                } else rows.adjacent(it.head, left, ctrl)
                Span(if (extend) it.anchor else pos, pos)
            }
        }) { setCursors(it) }
        return
    }
    if (old.any { !loaded(it.head) }) return report("垂直移动要求全部光标位于当前读取范围")
    setCursors(old.map {
        val i = visual.index(it.head)
        val row = visual.rows[i]
        val pos = when (key) {
            Key.MoveHome -> {
                val indent = row.text.indexOfFirst { c -> !c.isWhitespace() }.coerceAtLeast(0)
                val first = row.atColumn(indent, file.charset)
                if (it.head == first) row.offset else first
            }
            Key.MoveEnd -> row.atColumn(row.text.length, file.charset)
            else -> {
                val step = when (key) {
                    Key.DirectionUp -> -1
                    Key.DirectionDown -> 1
                    Key.PageUp -> 1 - visible
                    else -> visible - 1
                }
                val target = visual.rows[(i + step).coerceIn(visual.rows.indices)]
                val x = metrics.xAt(row, row.column(it.head, file.charset))
                target.atColumn(metrics.columnAt(target, x), file.charset)
            }
        }
        Span(if (extend) it.anchor else pos, pos)
    })
}

private data class Change(val span: Span, val text: String, val inside: Int = 0, val surround: Boolean = false)
private data class Batch(val file: TextFile, val cursors: List<Span>, val from: Long, val to: Long)

internal fun DocumentState.editMany(value: String, backwards: Boolean? = null, word: Boolean = false,
                                    typing: Boolean = false, paste: Boolean = false, newline: Boolean = false) {
    val old = selections
    val source = sourcePage
    val pair = typing && Appearance.current.pairs
    val pairedDelete = backwards == true && !word && Appearance.current.pairs
    readForEdit({ snapshot ->
        val rows = Rows(snapshot, source)
        val codec = snapshot.charset
        val parts = if (paste) value.lineSequence().take(old.size + 2).toList() else emptyList()
        val split = parts.size == old.size || parts.size == old.size + 1 && parts.last().isEmpty()
        val common = if (paste && !split) value.replace("\r\n", "\n").replace('\r', '\n').replace("\n", eol) else value
        fun String.bytes() = toByteArray(codec).size
        val c = if (pair) value.singleOrNull() else null
        val close = c?.let { it.quoteEnd() ?: it.partner() }
        var total = 0L
        val changes = old.sortedBy { it.start }.mapIndexed { i, span ->
            currentCoroutineContext().ensureActive()
            val empty = span.start == span.end
            val at = span.start
            val change = when {
                backwards != null && empty -> {
                    val row = rows.at(at)
                    val col = row.column(at, codec)
                    val prev = row.text.getOrNull(col - 1)
                    val next = row.text.getOrNull(col)
                    val both = pairedDelete && prev != null && next != null &&
                        (prev.partner() == next || prev.quoteEnd() == next && !row.text.escapedAt(col - 1))
                    val other = rows.adjacent(at, backwards, word)
                    Change(Span(other, if (both) rows.adjacent(at, false, false) else at), "")
                }
                newline -> {
                    val row = rows.at(at)
                    val prefix = row.text.take(row.column(at, codec))
                    val pad = prefix.takeWhile { it == ' ' || it == '\t' }
                    val closer = prefix.trimEnd().lastOrNull()?.partner()
                    val extra = if (closer != null || prefix.trimEnd().endsWith(':'))
                        if ('\t' in pad) "\t" else "    " else ""
                    val tail = if (closer != null && empty && row.text.getOrNull(prefix.length) == closer) eol + pad else ""
                    Change(span, eol + pad + extra + tail, tail.bytes())
                }
                c != null && !empty && close != null -> {
                    require(span.end - at <= 8L * 1024 * 1024) { "包裹选区过大" }
                    Change(span, value + snapshot.selectedText(at, span.end) + close, close.toString().bytes(), true)
                }
                c != null && empty -> {
                    val row = rows.at(at)
                    val col = row.column(at, codec)
                    when {
                        c.quoteEnd() != null && row.text.escapedAt(col) -> Change(span, value)
                        (c in CLOSE || c == close) && row.text.getOrNull(col) == c ->
                            Change(span, "", -value.bytes())
                        c == '\'' && row.text.getOrNull(col - 1)?.isLetterOrDigit() == true -> Change(span, value)
                        close != null -> Change(span, value + close, close.toString().bytes())
                        else -> Change(span, value)
                    }
                }
                else -> Change(span, if (split) parts[i] else common)
            }
            total += change.text.length
            require(total <= 16L * 1024 * 1024) { "多光标编辑内容超过限制" }
            change
        }
        val edits = if (backwards == null) changes else mergeSpans(changes.map { it.span })
            .sortedBy { it.start }.map { Change(it, "") }
        var updated = snapshot
        for (edit in edits.asReversed()) {
            currentCoroutineContext().ensureActive()
            if (edit.span.start != edit.span.end || edit.text.isNotEmpty())
                updated = updated.replace(edit.span.start, edit.span.end, edit.text)
        }
        var shift = 0L
        var primary = 0
        val cursors = edits.mapIndexed { i, edit ->
            val span = edit.span
            if (old.first().start in span.start..span.end && (span.start == old.first().start || backwards != null)) primary = i
            val end = span.start + shift + edit.text.bytes() - edit.inside
            shift += edit.text.bytes() - (span.end - span.start)
            val start = if (edit.surround) end - (span.end - span.start) else end
            if (span.anchor <= span.head) Span(start, end) else Span(end, start)
        }.toMutableList()
        if (primary > 0) cursors.add(0, cursors.removeAt(primary))
        Batch(updated, mergeSpans(cursors), edits.first().span.start, edits.last().span.end)
    }) { batch ->
        val first = batch.cursors.first()
        if (batch.file === file) setCursors(batch.cursors)
        else commit(batch.file, first.head, first.anchor, batch.from, batch.to, batch.cursors.drop(1))
    }
}

internal fun DocumentState.copyMany(cut: Boolean) {
    val ranges = selections.sortedBy { it.start }
    val lines = ranges.all { it.start == it.end }
    readForEdit({ snapshot ->
        val spans = if (lines) ranges.map { snapshot.boundsAt(it.start) }.distinct().map { Span(it.first, it.second) } else ranges
        require(spans.sumOf { it.end - it.start } <= 32L * 1024 * 1024) { "复制内容超过 32 MiB" }
        val text = spans.joinToString(eol) {
            val part = snapshot.selectedText(it.start, it.end)
            if (lines) part.trimEnd('\r', '\n') else part
        }
        spans to text
    }) { (spans, text) ->
        writeClipboard(text)
        columnClipboard = if (columnMode && !lines) text else null
        if (cut) {
            if (lines) setCursors(spans, false)
            editMany("")
        }
    }
}

internal fun DocumentState.selectOccurrences(all: Boolean) = enqueue {
    val old = selections
    val at = old.first()
    val delimiter = eol
    readForEdit({ snapshot ->
        var seed = at
        val word = at.start == at.end
        if (word) {
            val row = snapshot.editorPage(at.head).let { it.rows[it.index(at.head)] }
            var a = row.column(at.head, snapshot.charset)
            var b = a
            while (a > 0 && wordPart(row.text.codePointBefore(a))) a -= Character.charCount(row.text.codePointBefore(a))
            while (b < row.text.length && wordPart(row.text.codePointAt(b))) b += Character.charCount(row.text.codePointAt(b))
            seed = Span(row.atColumn(a, snapshot.charset), row.atColumn(b, snapshot.charset))
        }
        require(seed.start < seed.end && seed.end - seed.start <= 65536) { "请选择 64 KiB 以内的文本" }
        if (!all && word) return@readForEdit listOf(seed) + old.drop(1)
        val term = snapshot.selectedText(seed.start, seed.end)
        val config = SearchOptions(false, true, word)
        if (all) {
            val hits = snapshot.scan(term, config, SearchAction.SelectAll, seed, false, "", delimiter).spans
            listOf(seed) + hits.filterNot { it.start < seed.end && it.end > seed.start }
        } else {
            require(old.size < CURSOR_LIMIT) { "最多支持 $CURSOR_LIMIT 个光标" }
            val context = currentCoroutineContext()
            val sorted = old.sortedBy { it.start }
            var pos = sorted.last().end
            var wrapped = false
            var result = old
            while (true) {
                context.ensureActive()
                val found = snapshot.find(term, pos) { !context.isActive }
                if (found == null) {
                    if (wrapped) break
                    pos = snapshot.bom.toLong()
                    wrapped = true
                    continue
                }
                if (wrapped && found >= sorted.last().end) break
                val next = Span(found, found + seed.end - seed.start)
                val overlap = sorted.firstOrNull { it.start < next.end && it.end > next.start }
                if (overlap == null) {
                    result = old + next
                    break
                }
                pos = maxOf(overlap.end, next.end)
            }
            result
        }
    }) { setCursors(it) }
}

// A rectangular copy retains its geometry for a subsequent single-caret paste.
// Resolve font-dependent x positions on the UI thread, then edit an immutable
// snapshot in reverse order so each insertion still uses its original byte range.
internal fun DocumentState.pasteColumn(value: String, metrics: LineMetrics) {
    val parts = value.lines()
    val source = sourcePage
    val first = source.index(start)
    val rows = source.rows
    val base = rows[first]
    val codec = file.charset
    val x = metrics.xAt(base, base.column(start, codec))
    val cell = metrics.xAt(Row(0, 1, " ", false, "", true), 1).coerceAtLeast(1)
    val edits = ArrayList<Change>()
    var total = 0L
    for ((i, part) in parts.withIndex()) {
        val row = rows.getOrNull(first + i)
        val at: Long
        val padding: Int
        if (row == null) {
            if (rows.last().end != file.size) return report("列粘贴超出当前读取范围")
            at = file.size
            padding = x / cell
        } else {
            if (!row.editable || row.continued || row.delimiter.isEmpty() && row.end != file.size ||
                i > 0 && rows[first + i - 1].end != row.offset) return report("请先展开折叠或选择完整行")
            val col = metrics.columnAt(row, x)
            at = if (i == 0) start else row.atColumn(col, codec)
            padding = if (i == 0 || col < row.text.length) 0 else (x - metrics.xAt(row, col)).coerceAtLeast(0) / cell
        }
        total += padding + part.length
        if (total > 16 * 1024 * 1024) return report("列粘贴结果过大")
        val insert = (if (row == null) eol else "") + " ".repeat(padding) + part
        edits.add(Change(Span(at, if (i == 0) end else at), insert))
    }
    readForEdit({ snapshot ->
        var updated = snapshot
        for ((range, text) in edits.asReversed()) updated = updated.replace(range.start, range.end, text)
        updated
    }) { updated ->
        val pos = edits.first().span.start + edits.first().text.toByteArray(codec).size
        commit(updated, pos, pos, edits.first().span.start, edits.last().span.end)
    }
}
