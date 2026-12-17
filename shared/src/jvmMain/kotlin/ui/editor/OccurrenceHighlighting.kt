package com.helloluckyhuang.mytextediter.ui.editor

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.app.CodeSupport
import com.helloluckyhuang.mytextediter.editor.DocumentState
import com.helloluckyhuang.mytextediter.editor.analysis.SymbolRange
import com.helloluckyhuang.mytextediter.editor.analysis.Occurrences
import com.helloluckyhuang.mytextediter.editor.analysis.localMatches
import com.helloluckyhuang.mytextediter.editor.analysis.semanticMatches
import com.helloluckyhuang.mytextediter.editor.analysis.wordAt
import com.helloluckyhuang.mytextediter.settings.EditorSettings
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.editorPage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

// Page is a data class. A reloaded page can compare equal but its layout and
// occurrence cache must change together, without comparing entire row lists.
private class PageKey(val page: Page) {
    override fun equals(other: Any?) = other is PageKey && page === other.page
    override fun hashCode() = System.identityHashCode(page)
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
    var marks by remember(result, snap) { mutableStateOf(emptyList<SymbolRange>()) }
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
