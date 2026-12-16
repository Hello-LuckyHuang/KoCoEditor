package com.helloluckyhuang.mytextediter

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.*
import kotlinx.coroutines.future.await
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import java.net.URI
import java.nio.file.Path

internal const val LSP_LIMIT = 2L * 1024 * 1024

// Conversion belongs to the LSP boundary, never to viewport rendering. Only a
// live language service creates this bounded map between bytes and UTF-16.
internal class LanguageSnapshot(val file: TextFile) {
    init { require(file.size <= LSP_LIMIT) }
    private val raw = file.selectedText(file.bom.toLong(), file.size)
    val text = raw.replace("\r\n", "\n").replace('\r', '\n')
    private val offsets = IntArray(text.length + 1)
    private val lines = ArrayList<Int>()

    init {
        lines.add(0)
        var n = file.bom
        var j = 0
        val two = file.bom == 2
        val utf8 = file.charset == Charsets.UTF_8
        for (i in raw.indices) {
            val c = raw[i]
            offsets[j] = n
            n += when {
                two -> 2
                c.code < 128 -> 1
                !utf8 -> c.toString().toByteArray(file.charset).size
                c.isHighSurrogate() -> 4
                c.isLowSurrogate() -> 0
                c.code < 2048 -> 2
                else -> 3
            }
            if (c == '\r' && raw.getOrNull(i + 1) == '\n') {
                continue
            }
            if (c == '\n' && raw.getOrNull(i - 1) == '\r') offsets[j] -= if (two) 2 else 1
            j++
            if (c == '\n' || c == '\r') lines.add(j)
        }
        offsets[j] = n
    }

    fun index(byte: Long): Int {
        var a = 0
        var b = offsets.size
        while (a < b) {
            val mid = (a + b) ushr 1
            if (offsets[mid] <= byte) a = mid + 1 else b = mid
        }
        return maxOf(0, a - 1)
    }

    fun symbolPosition(at: Long): Position {
        var column = index(at)
        // The caret at the right edge still identifies the preceding token.
        if (column > 0 && (column == text.length || !wordPart(text.codePointAt(column)))) {
            column = text.offsetByCodePoints(column, -1)
        }
        val line = lines.binarySearch(column).let { if (it < 0) -it - 2 else it }
        return Position(line, column - lines[line])
    }

    fun byteAt(index: Int) = offsets[index.coerceIn(0, text.length)].toLong()
    fun byteAt(pos: Position): Long {
        val row = pos.line.coerceIn(lines.indices)
        val start = lines[row]
        val end = lines.getOrNull(row + 1)?.minus(1) ?: text.length
        return byteAt(start + pos.character.coerceIn(0, end - start))
    }
}

internal data class Suggestion(val label: String, val from: Long, val to: Long, val insert: String)

internal class CodeSupport(
    val path: Path, private val scope: CoroutineScope, private val editor: Editor
) : LspEvents, AutoCloseable {
    private val session = LspSession(path, languageOf(path), this)
    var snapshot by mutableStateOf<LanguageSnapshot?>(null)
        private set
    private var pending: Job? = null
    private var closed = false
    private var revision = 0
    private var serial = 0
    var failed by mutableStateOf(false)
        private set
    var badge by mutableStateOf("LSP 启动中")
        private set
    var problems by mutableStateOf(emptyList<Mark>())
        private set
    private var items = emptyList<Diagnostic>()
    private var diagnosticFile: TextFile? = null
    var choices by mutableStateOf(emptyList<Suggestion>())
        private set
    var choice by mutableIntStateOf(0)

    private fun ui(block: () -> Unit) {
        scope.launch { if (!closed) block() }
    }
    override fun connected() = ui { badge = "LSP 就绪" }
    override fun error(reason: String, fatal: Boolean) = ui {
        if (fatal) {
            failed = true
            badge = "LSP 不可用"
            problems = emptyList()
            items = emptyList()
            pending?.cancel()
        }
        editor.status = reason
    }

    override fun diagnostics(version: Int, items: List<Diagnostic>) = ui {
        val snap = snapshot ?: return@ui
        if (version != revision || failed || snap.file !== editor.doc.file) return@ui
        diagnosticFile = snap.file
        this.items = items.sortedBy { snap.byteAt(it.range.start) }
        problems = this.items.map {
            val color = when (it.severity) {
                DiagnosticSeverity.Error -> Syntax.ERROR
                DiagnosticSeverity.Warning -> Syntax.WARNING
                else -> Syntax.KEY
            }
            val start = snap.byteAt(it.range.start)
            Mark(start, maxOf(start + 1, snap.byteAt(it.range.end)), color.toArgb())
        }
        badge = if (items.isEmpty()) "LSP 就绪" else "LSP · ${items.size} 个问题"
    }

    suspend fun highlights(snap: LanguageSnapshot, at: Long): List<Mark> {
        if (closed || failed || snapshot !== snap) return emptyList()
        val items = session.highlights(snap.symbolPosition(at), revision).await()
        if (closed || failed || snapshot !== snap) return emptyList()
        return withContext(Dispatchers.Default) {
            items.mapNotNull { item ->
                val range = item.range ?: return@mapNotNull null
                val start = snap.byteAt(range.start)
                val end = snap.byteAt(range.end)
                if (end <= start) return@mapNotNull null
                Mark(start, end, if (item.kind == DocumentHighlightKind.Write) 0xFFFFE0AE.toInt() else 0xFFCDE9F7.toInt())
            }.sortedBy { it.start }
        }
    }

    fun nextProblem() {
        if (items.isEmpty()) { editor.status = "暂无诊断"; return }
        val i = problems.indexOfFirst { it.start > editor.doc.caret }.coerceAtLeast(0)
        val at = problems[i].start
        editor.doc.select(at, at)
        editor.help = items[i].message
    }

    fun dismiss() {
        serial++
        choices = emptyList()
    }

    fun accept() {
        val item = choices.getOrNull(choice) ?: return
        dismiss()
        editor.doc.replaceRange(item.from, item.to, item.insert)
    }

    fun sync(feature: Feature? = null, saved: Boolean = false, debounce: Boolean = false) {
        if (closed || failed) return
        pending?.cancel()
        dismiss()
        val document = editor.doc
        val file = document.file
        val at = document.caret
        val token = serial
        if (file.size > LSP_LIMIT) {
            session.close()
            error("文档超过 2 MiB，已停止向语言服务同步全文", true)
            return
        }
        if (diagnosticFile !== file) {
            // Keep untouched diagnostics until the server publishes a new set.
            val edit = document.lastEdit.takeIf { debounce }
            val kept = ArrayList<Diagnostic>()
            problems = problems.mapIndexedNotNull { i, mark ->
                val next = when {
                    edit == null -> return@mapIndexedNotNull null
                    mark.end <= edit.from -> mark
                    mark.start >= edit.to -> mark.copy(start = mark.start + edit.delta, end = mark.end + edit.delta)
                    else -> return@mapIndexedNotNull null
                }
                kept.add(items[i])
                next
            }
            items = kept
            diagnosticFile = file
        }
        pending = scope.launch {
            if (debounce) delay(180)
            val snap = snapshot?.takeIf { it.file === file } ?: try {
                withContext(Dispatchers.Default) { LanguageSnapshot(file) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error(e.message ?: "无法读取文档", true)
                session.close()
                return@launch
            }
            if (closed || editor.doc.file !== file) return@launch
            if (snapshot !== snap || saved) {
                snapshot = snap
                revision++
                if (revision == 1) session.start(snap.text, revision) else session.sync(snap.text, revision, saved)
            }
            if (feature == null || serial != token) return@launch
            val index = snap.index(at)
            session.request(feature, snap.text.positionAt(index)) { answer -> ui {
                if (serial != token || document !== editor.doc || document.file !== file ||
                    document.caret != at || document.locked) return@ui
                when (answer) {
                    is Answer.Help -> editor.help = answer.text.trim().take(16384).ifBlank { "没有可用的说明" }
                    is Answer.Target -> if (sameDocument(answer.uri, path)) {
                        val to = snap.byteAt(answer.start)
                        document.select(to, to)
                    } else {
                        val target = runCatching { Path.of(URI(answer.uri)) }.getOrNull()
                        if (target != null && target.isAbsolute && !target.toString().startsWith("\\\\"))
                            editor.open(target, answer.start)
                        else editor.status = "无法打开该定义位置"
                    }
                    is Answer.Choices -> {
                        var start = index
                        while (start > 0 && snap.text[start - 1].isJavaIdentifierPart()) start--
                        val prefix = snap.text.substring(start, index)
                        choices = answer.items.asSequence().filter {
                            (it.filterText ?: it.label).startsWith(prefix, ignoreCase = true)
                        }.sortedBy { it.sortText ?: it.label }.distinctBy { it.label }.take(12).map { item ->
                            val edit = item.textEdit
                            val range = edit?.left?.range ?: edit?.right?.replace
                            val insert = edit?.left?.newText ?: edit?.right?.newText ?: item.insertText ?: item.label
                            Suggestion(item.label.take(88), range?.let { snap.byteAt(it.start) } ?: snap.byteAt(start),
                                range?.let { snap.byteAt(it.end) } ?: at, insert.replace("\r\n", "\n").replace("\n", document.eol))
                        }.filter { it.from <= it.to }.toList()
                        choice = 0
                        if (choices.isEmpty()) editor.status = "没有匹配的补全项"
                    }
                    Answer.Empty -> editor.status = "未找到定义"
                }
            } }
        }
    }

    override fun close() {
        closed = true
        pending?.cancel()
        session.close()
    }
}
