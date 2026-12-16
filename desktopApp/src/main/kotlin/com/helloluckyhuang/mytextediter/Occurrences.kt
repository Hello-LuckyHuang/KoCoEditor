package com.helloluckyhuang.mytextediter

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.nio.charset.Charset

internal class Occurrences(val source: Page) {
    class Span(val from: Int, val to: Int, val color: Int)
    val rows = arrayOfNulls<MutableList<Span>>(source.rows.size)

    fun add(i: Int, from: Int, to: Int, color: Int) {
        if (from >= to) return
        val list = rows[i] ?: ArrayList<Span>().also { rows[i] = it }
        list.add(Span(from, to, color))
    }
}

internal fun wordPart(cp: Int) = cp == '$'.code || (Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp))

// Page is a data class. A reloaded page can compare equal but its layout and
// occurrence cache must change together, without comparing entire row lists.
private class PageKey(val page: Page) {
    override fun equals(other: Any?) = other is PageKey && page === other.page
    override fun hashCode() = System.identityHashCode(page)
}

private fun wordAt(row: Row, at: Long, codec: Charset): String? {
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
private suspend fun localMatches(source: Page, needle: String, word: Boolean): Occurrences {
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
    val color = if (word) 0xFFD2EAF8.toInt() else 0xFFFFE5A8.toInt()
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
            result.add(j, maxOf(0, start - a), minOf(source.rows[j].text.length, end - a), color)
            j++
        }
    }
    return result
}

private fun semanticMatches(source: Page, marks: List<Mark>, codec: Charset): Occurrences {
    val result = Occurrences(source)
    for (mark in marks) {
        if (mark.start >= source.rows.last().end) break
        if (mark.end <= source.rows.first().offset) continue
        var i = source.index(mark.start)
        while (i < source.rows.size) {
            val row = source.rows[i]
            if (row.offset >= mark.end) break
            if (row.end > mark.start) result.add(i, row.column(mark.start, codec), row.column(mark.end, codec), mark.color)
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

@Composable
internal fun rememberOccurrences(doc: DocumentState, code: CodeSupport?, settings: EditorSettings): State<Occurrences?> {
    val file = doc.file
    val from = doc.start
    val to = doc.end
    val word = from == to
    val prepared = doc.editedWord?.takeIf {
        word && settings.occurrences && it.at == from && it.matches.source === doc.sourcePage
    }
    val result = remember(doc, file, from, to, settings, code) { mutableStateOf(prepared?.matches) }
    val enabled = if (word) settings.occurrences else settings.selection
    if (!enabled || to - from > 8192L) return result

    var needle by remember(result) { mutableStateOf(prepared?.text) }
    if (prepared == null) LaunchedEffect(result) {
        delay(if (word) 70L else 35L)
        snapshotFlow { doc.loadingEdit }.first { !it }
        val source = doc.sourcePage
        needle = try {
            withContext(Dispatchers.IO) {
                if (word) {
                    val page = if (from in source.rows.first().offset..source.rows.last().end) source else file.editorPage(from)
                    wordAt(page.rows[page.index(from)], from, file.charset)
                } else file.selectedText(from, to).replace("\r\n", "\n").replace('\r', '\n')
            }?.takeUnless { it.isBlank() || '\u0000' in it }
        } catch (e: CancellationException) { throw e }
        catch (_: java.io.IOException) { null }
        catch (_: IllegalStateException) { null }
    }
    val text = needle ?: return result
    val snap = code?.snapshot?.takeIf { word && it.file === file && !code.failed }
    var marks by remember(result, snap) { mutableStateOf(emptyList<Mark>()) }
    if (snap != null) LaunchedEffect(result, snap) {
        delay(100)
        marks = code.highlights(snap, from)
    }
    val source = doc.sourcePage
    val ranges = marks
    LaunchedEffect(result, PageKey(source), text, ranges) {
        result.value = withContext(Dispatchers.Default) {
            when {
                ranges.isNotEmpty() -> semanticMatches(source, ranges, file.charset)
                prepared != null -> prepared.matches
                else -> localMatches(source, text, word)
            }
        }
    }
    return result
}
