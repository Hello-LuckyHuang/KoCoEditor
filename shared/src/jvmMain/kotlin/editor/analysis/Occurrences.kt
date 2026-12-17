package com.helloluckyhuang.mytextediter.editor.analysis

import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.column
import com.helloluckyhuang.mytextediter.text.wordPart
import kotlinx.coroutines.*
import java.nio.charset.Charset

internal enum class OccurrenceKind { Word, Selection, Write }
internal data class SymbolRange(val start: Long, val end: Long, val kind: OccurrenceKind)

internal class Occurrences(val source: Page) {
    class Span(val from: Int, val to: Int, val kind: OccurrenceKind)
    val rows = arrayOfNulls<MutableList<Span>>(source.rows.size)

    fun add(i: Int, from: Int, to: Int, kind: OccurrenceKind) {
        if (from >= to) return
        val list = rows[i] ?: ArrayList<Span>().also { rows[i] = it }
        list.add(Span(from, to, kind))
    }
}

internal fun wordAt(row: Row, at: Long, codec: Charset): String? {
    if (!row.editable) return null
    val text = row.text
    var a = row.column(at, codec)
    var b = a
    while (a > 0 && wordPart(text.codePointBefore(a))) a -= Character.charCount(text.codePointBefore(a))
    while (b < text.length && wordPart(text.codePointAt(b))) b += Character.charCount(text.codePointAt(b))
    return if (b > a) text.substring(a, b) else null
}

// Map exact matches to logical UTF-16 columns once per bounded page. Wrapping
// only clips those ranges, so a match can span several visual rows.
internal suspend fun localMatches(source: Page, needle: String, word: Boolean): Occurrences {
    val result = Occurrences(source)
    val offsets = IntArray(source.rows.size)
    val text = buildString {
        source.rows.forEachIndexed { i, row ->
            if (i > 0 && source.rows[i - 1].end != row.offset) append('\u0000')
            offsets[i] = length
            append(row.text)
            if (row.delimiter.isNotEmpty()) append('\n')
        }
    }
    val kind = if (word) OccurrenceKind.Word else OccurrenceKind.Selection
    var pos = 0
    var i = 0
    while (pos < text.length) {
        currentCoroutineContext().ensureActive()
        val start = text.indexOf(needle, pos)
        if (start < 0) break
        val end = start + needle.length
        pos = end
        if (word && (start > 0 && wordPart(text.codePointBefore(start)) ||
                end < text.length && wordPart(text.codePointAt(end)))) continue
        while (i < offsets.lastIndex && offsets[i + 1] <= start) i++
        var j = i
        while (j < offsets.size && offsets[j] < end) {
            val a = offsets[j]
            result.add(j, maxOf(0, start - a), minOf(source.rows[j].text.length, end - a), kind)
            j++
        }
    }
    return result
}

internal fun semanticMatches(source: Page, marks: List<SymbolRange>, codec: Charset): Occurrences {
    val result = Occurrences(source)
    for (mark in marks) {
        if (mark.start >= source.rows.last().end) break
        if (mark.end <= source.rows.first().offset) continue
        var i = source.index(mark.start)
        while (i < source.rows.size) {
            val row = source.rows[i]
            if (row.offset >= mark.end) break
            if (row.end > mark.start) result.add(i, row.column(mark.start, codec), row.column(mark.end, codec), mark.kind)
            i++
        }
    }
    return result
}

// Compute the local layer with the incoming page so a character edit never
// paints an empty frame while the language service is still catching up.
internal class EditedWord(val at: Long, val text: String, val matches: Occurrences)

internal suspend fun prepareEditedWord(source: Page, at: Long, codec: Charset): EditedWord? {
    val word = wordAt(source.rows[source.index(at)], at, codec) ?: return null
    return EditedWord(at, word, localMatches(source, word, true))
}
