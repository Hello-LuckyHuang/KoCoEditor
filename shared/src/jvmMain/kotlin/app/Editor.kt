package com.helloluckyhuang.mytextediter.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.*
import com.helloluckyhuang.mytextediter.editor.DocumentState
import com.helloluckyhuang.mytextediter.editor.LineAction
import com.helloluckyhuang.mytextediter.editor.lines
import com.helloluckyhuang.mytextediter.editor.selectOccurrences
import com.helloluckyhuang.mytextediter.editor.Span
import com.helloluckyhuang.mytextediter.editor.transform
import com.helloluckyhuang.mytextediter.editor.Transform
import com.helloluckyhuang.mytextediter.language.lsp.Feature
import com.helloluckyhuang.mytextediter.language.lsp.LanguageServers
import com.helloluckyhuang.mytextediter.language.lsp.LanguageSnapshot
import com.helloluckyhuang.mytextediter.search.scan
import com.helloluckyhuang.mytextediter.search.SearchAction
import com.helloluckyhuang.mytextediter.search.SearchOptions
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.settings.MAX_SIZE
import com.helloluckyhuang.mytextediter.settings.MIN_SIZE
import com.helloluckyhuang.mytextediter.text.atColumn
import com.helloluckyhuang.mytextediter.text.beforeSave
import com.helloluckyhuang.mytextediter.text.column
import com.helloluckyhuang.mytextediter.text.editorPage
import com.helloluckyhuang.mytextediter.text.FULL_ANALYSIS_LIMIT
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.saveOptions
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.workspace.Workspace
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.*
import org.eclipse.lsp4j.Position

internal data class Loaded(val file: TextFile, val page: Page, val caret: Long, val error: String? = null,
    val transfer: WindowCopy? = null)
internal data class WindowCopy(val dirty: Boolean, val name: String?, val eol: String, val originalEol: String,
    val encoding: com.helloluckyhuang.mytextediter.text.Encoding, val language: String?, val readOnly: Boolean,
    val indent: String, val external: Boolean, val pinned: Boolean)
internal fun loadDocument(path: Path?, at: Long = 0, cursor: Long? = null): Loaded {
    val file = if (path == null) TextFile.empty() else TextFile.open(path)
    return Loaded(file, file.editorPage(at), cursor ?: file.bom.toLong())
}

internal enum class PaletteMode { Commands, Shortcuts, Everywhere }

internal sealed interface Prompt {
    data object Settings : Prompt
    data class Palette(val mode: PaletteMode) : Prompt
    data class Project(val clone: Boolean) : Prompt
    data class Folder(val path: Path, val dropping: Boolean, val nextFolder: (String) -> Unit) : Prompt
    data class Exit(val message: String = "确定关闭此窗口和其中的所有标签页？", val action: String = "关闭窗口", val next: () -> Unit) : Prompt
    data class Confirm(val next: () -> Unit) : Prompt
    data class Choose(val save: Boolean, val folder: Boolean = false, val accept: (Path) -> Unit) : Prompt
    data class Configure(val server: Boolean, val initial: String) : Prompt
}

internal class Editor(
    private val scope: CoroutineScope, initial: Loaded, val workspace: Workspace
) : com.helloluckyhuang.mytextediter.workspace.DockTab {
    var request: Job? = null
    var virtualName: String? = null
    var preview by mutableStateOf(false)
    var lastUsed = System.nanoTime()
    var pinned by mutableStateOf(false)
    var external by mutableStateOf(false)
    private var temporarySize by mutableStateOf<Int?>(null)
    val zoom get() = temporarySize ?: Appearance.current.size
    fun resetZoom() { temporarySize = null }
    var busy by mutableStateOf(false)
    var draftPath: Path? = null
    fun restoreDirty(path: Path) {
        draftPath = path
        contentDirty = true
    }
    fun clearDraft() {
        val backup = draftPath ?: return
        if (runCatching { Files.deleteIfExists(backup) }.isSuccess) draftPath = null
        else workspace.message("草稿未能清除：$backup")
    }
    private var baselineDirty = initial.transfer?.dirty == true
    private var contentDirty by mutableStateOf(baselineDirty)
    val dirty get() = contentDirty || doc.outputEncoding != doc.file.encoding || doc.eol != doc.originalEol
    var progress by mutableStateOf("")
        private set
    var help by mutableStateOf<String?>(null)
    var code by mutableStateOf<CodeSupport?>(null)
    var prompt by mutableStateOf<Prompt?>(null)
    val replacement by lazy(LazyThreadSafetyMode.NONE) { TextFieldState() }
    val lineNumber by lazy(LazyThreadSafetyMode.NONE) { TextFieldState() }
    var replacing by mutableStateOf(false)
    var jumping by mutableStateOf(false)
    private var found = -1L
    var search by mutableStateOf(false)
    private val searchInput = lazy(LazyThreadSafetyMode.NONE) { TextFieldState() }
    val searchField by searchInput
    private val query get() = searchField.text.toString()
    var result by mutableStateOf("")
    var focus by mutableIntStateOf(0)
    private var searchJob: Job? = null
    private var next = 0L
    private var previous = ""
    var regex by mutableStateOf(false)
    var matchCase by mutableStateOf(true)
    var wholeWord by mutableStateOf(false)
    private val options get() = SearchOptions(regex, matchCase, wholeWord)
    private var previousOptions: SearchOptions? = null

    fun toggleSearchOption(key: Key) {
        searchJob?.cancel()
        when (key) {
            Key.R -> regex = !regex
            Key.C -> matchCase = !matchCase
            Key.W -> wholeWord = !wholeWord
        }
        previous = ""
        result = ""
    }
    var keywords by mutableStateOf(emptyList<String>())
    private val views = mutableStateMapOf<Any, DocumentState>()
    var doc: DocumentState by mutableStateOf(create(initial, initial.transfer?.originalEol))
        private set
    init {
        initial.transfer?.let {
            virtualName = it.name
            doc.eol = it.eol
            doc.outputEncoding = it.encoding
            doc.setLanguage(it.language)
            doc.readOnly = it.readOnly
            doc.indentUnit = it.indent
            external = it.external
            pinned = it.pinned
        }
    }

    fun windowCopy(group: Any): Loaded {
        val source = view(group).takeIf { it.file === doc.file } ?: doc
        val page = source.sourcePage
        return Loaded(doc.file, page.copy(anchor = page.index(source.offset)), source.caret, transfer = WindowCopy(contentDirty,
            virtualName, doc.eol, doc.originalEol, doc.outputEncoding, doc.languageOverride, doc.readOnly,
            doc.indentUnit, external, pinned))
    }

    fun view(key: Any) = views[key] ?: doc
    fun moveView(from: Any, to: Any) {
        views.remove(from)?.let { views[to] = it }
    }
    fun duplicateView(from: Any, to: Any) {
        views.putIfAbsent(from, doc)
        views[to] = (view(from).takeIf { it.file === doc.file } ?: doc).forkView()
        preview = false
    }
    fun focusView(key: Any): Boolean {
        val target = view(key)
        if (target === doc) return true
        if (busy || doc.loadingEdit || doc.hasPendingCommands || target.file !== doc.file || target.loadingEdit) return false
        target.copyOptions(doc)
        doc = target
        code?.dismiss()
        return true
    }
    fun releaseView(key: Any) {
        val removed = views.remove(key) ?: return
        if (removed === doc && views.isNotEmpty()) {
            val remaining = views.entries.first()
            val next = remaining.value
            if (next.file === doc.file && !doc.loadingEdit && !doc.hasPendingCommands) {
                next.copyOptions(doc)
                doc = next
            } else {
                // Keep the authoritative revision if a background view is still catching up.
                views[remaining.key] = doc
                next.stop()
            }
        }
        if (removed !== doc) removed.stop()
        if (views.size == 1) views.clear()
    }
    private fun stopViews() {
        views.values.forEach { if (it !== doc) it.stop() }
        views.clear()
        doc.stop()
    }
    val path get() = doc.file.path
    val title get() = (if (dirty) "* " else "") + (path?.toString() ?: virtualName ?: "未命名") + "  —  " + NAME

    private fun create(data: Loaded, savedEol: String? = null): DocumentState = DocumentState(scope, data.file, data.page,
        { if (!busy) workspace.message(it) }, { edited ->
            if (edited) preview = false
            contentDirty = baselineDirty || edited || draftPath != null
            if (views.isNotEmpty()) views.values.forEach { if (it !== doc) it.mirror(doc) }
            searchJob?.cancel()
            previous = ""
            result = ""
            help = null
            code?.sync(debounce = true)
        }, data.caret, savedEol)

    fun dispose() {
        request?.cancel()
        searchJob?.cancel()
        code?.close()
        stopViews()
    }

    fun close() = workspace.closeViews(workspace.groups.current, listOf(this))

    fun confirmClose(done: () -> Unit) = doc.enqueue { guard(done) }

    fun dismiss() {
        prompt = null
        focus++
    }

    private fun guard(next: () -> Unit) {
        if (dirty) prompt = Prompt.Confirm(next) else next()
    }

    internal fun install(data: Loaded, saved: Boolean = false) {
        if (!saved || code?.path != data.file.path) stopServer()
        val oldDoc = doc
        val keys = views.keys.toList()
        val positions = views.toMap()
        val selected = keys.firstOrNull { views[it] === oldDoc }
        stopViews()
        baselineDirty = false
        doc = create(data, if (saved) oldDoc.eol else null).also {
            it.indentUnit = oldDoc.indentUnit
            it.readOnly = oldDoc.readOnly
            it.setLanguage(oldDoc.languageOverride)
        }
        if (selected != null) for (key in keys) if (key !== selected) {
            duplicateView(selected, key)
            val old = positions[key] ?: continue
            view(key).restoreView(old, saved && old.file.encoding == doc.file.encoding && old.file.size == doc.file.size)
        }
        if (saved) code?.sync(saved = true)
        help = null
        external = false
        contentDirty = false
        progress = ""
        clearDraft()
        if (searchInput.isInitialized()) searchField.edit { replace(0, length, "") }
        previous = ""
        focus++
    }

    private fun <T> work(label: String, task: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        doc.lock(true)
        progress = label
        search = false
        searchJob?.cancel()
        code?.dismiss()
        scope.launch {
            try {
                val data = withContext(Dispatchers.IO) { task() }
                busy = false
                doc.lock(false)
                done(data)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                busy = false
                doc.lock(false)
                workspace.message(e.message ?: "无法完成操作")
            }
        }
    }

    fun open(target: Path, position: Position? = null) = workspace.open(target, position)

    fun save(choose: Boolean = false, after: (() -> Unit)? = null) = doc.enqueue {
        val file = doc.file
        if (!choose && !dirty && file.path != null) {
            after?.invoke()
            return@enqueue
        }
        fun write(target: Path) {
            if (workspace.tabs.any { it !== this && it.path == target }) {
                workspace.message("该文件已在其他标签中打开")
                return
            }
            val cursor = doc.caret
            val at = doc.offset
            val format = doc.outputEncoding
            val newline = doc.eol.takeIf { it != doc.originalEol }
            val eol = doc.eol
            val language = doc.languageId
            work("正在保存…", {
                val options = saveOptions(target, language, eol)
                val (source, atCursor) = file.beforeSave(target, language, cursor, eol)
                val mapped = source.saveAs(target, format, newline, atCursor, options)
                val saved = TextFile.open(target, format)
                val viewport = if (source === file && newline == null && format == file.encoding && (!options.active || mapped == cursor)) at else mapped
                Loaded(saved, saved.editorPage(viewport), mapped)
            }) {
                install(it, true)
                after?.invoke()
            }
        }
        val dest = file.path
        if (choose || dest == null) prompt = Prompt.Choose(true, accept = ::write) else write(dest)
    }

    fun action(action: Action) {
        if (busy) return
        when (action) {
            Action.New -> workspace.newTab()
            Action.Open -> prompt = Prompt.Choose(false) { open(it) }
            Action.Save -> save()
            Action.SaveAs -> save(true)
            Action.Settings -> prompt = Prompt.Settings
            Action.Larger -> temporarySize = minOf(MAX_SIZE, zoom + 1)
            Action.Smaller -> temporarySize = maxOf(MIN_SIZE, zoom - 1)
            Action.Find -> searchMode()
        }
    }

    fun searchMode(replace: Boolean = false, line: Boolean = false) {
        searchJob?.cancel()
        if (!line && doc.start < doc.end && doc.end - doc.start <= 4096 && doc.loaded(doc.start)) {
            val row = doc.sourcePage.let { it.rows[it.index(doc.start)] }
            if (row.editable && doc.end <= row.atColumn(row.text.length, doc.file.charset)) {
                val selected = row.text.substring(row.column(doc.start, doc.file.charset), row.column(doc.end, doc.file.charset))
                searchField.edit {
                    replace(0, length, if (regex) Regex.escape(selected) else selected)
                    selection = androidx.compose.ui.text.TextRange(0, length)
                }
            }
        }
        replacing = replace
        jumping = line
        search = true
        result = ""
        focus++
    }

    fun jump() {
        val n = lineNumber.text.toString().toLongOrNull()
        if (n == null || n < 1) { searchNotice("请输入正整数"); return }
        val snapshot = doc.file
        searchJob?.cancel()
        result = "定位中…"
        searchJob = scope.launch {
            try {
                val pos = withContext(Dispatchers.IO) { snapshot.offsetOfLine(n) { ensureActive() } }
                if (snapshot !== doc.file) return@launch
                if (pos != null) {
                    doc.select(pos, pos)
                    hideSearch()
                } else searchNotice("超出文件行数")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { searchNotice(e.message ?: "定位失败") }
        }
    }

    fun replaceMatch(all: Boolean) {
        if (query.isEmpty()) return
        if (all) return scanMatches(SearchAction.ReplaceAll)
        if (previous != query || previousOptions != options || doc.start != found || doc.end != next) return find()
        if (!options.plain) return scanMatches(SearchAction.Replace)
        replaceOne(Span(found, next), replacement.text.toString())
    }

    private fun replaceOne(hit: Span, value: String) {
        val term = query
        val config = options
        val before = doc.file
        doc.enqueue {
            if (before !== doc.file || term != query || config != options || doc.start != hit.start || doc.end != hit.end)
                return@enqueue
            doc.replace(hit.start, hit.end, value)
            doc.enqueue {
                if (query == term && config == options && search && (doc.file !== before || hit.start == hit.end)) {
                    if (hit.start == hit.end) {
                        previous = term
                        previousOptions = config
                        found = doc.caret
                        next = found
                    }
                    find()
                }
            }
        }
    }

    fun selectMatches() = scanMatches(SearchAction.SelectAll)

    private fun scanMatches(action: SearchAction) {
        val term = query
        if (term.isEmpty()) return
        val config = options
        val file = doc.file
        val current = Span(doc.start, doc.end)
        val skip = previous == term && previousOptions == config && found == next && found == current.start &&
            current.start == current.end
        val replacingText = action == SearchAction.Replace || action == SearchAction.ReplaceAll
        val template = if (replacingText) replacement.text.toString() else ""
        val delimiter = doc.eol
        searchJob?.cancel()
        result = "匹配中…"
        searchJob = scope.launch {
            try {
                val match = withContext(Dispatchers.Default) {
                    file.scan(term, config, action, current, skip, template, delimiter)
                }
                if (file !== doc.file || query != term || options != config ||
                    replacingText && replacement.text.toString() != template) return@launch
                val hit = match.spans.firstOrNull()
                when {
                    match.count == 0 -> searchNotice("未找到匹配项")
                    action == SearchAction.ReplaceAll -> doc.enqueue {
                        if (file !== doc.file || query != term || options != config ||
                            replacement.text.toString() != template) return@enqueue
                        doc.replace(file.bom.toLong(), file.size, checkNotNull(match.replacement), file.bom.toLong())
                        doc.enqueue { result = "匹配 ${match.count} 处" }
                    }
                    hit == null -> searchNotice("没有其他匹配项")
                    action == SearchAction.Replace -> replaceOne(hit, checkNotNull(match.replacement))
                    action == SearchAction.SelectAll -> {
                        doc.enqueue { if (doc.file === file) doc.setCursors(match.spans) }
                        hideSearch()
                    }
                    else -> {
                        previousOptions = config
                        previous = term
                        found = hit.start
                        next = hit.end
                        doc.enqueue { if (doc.file === file) doc.select(hit.start, hit.end) }
                        result = "共 ${match.count} 处"
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: StackOverflowError) { searchNotice("表达式嵌套过深") }
            catch (e: java.util.regex.PatternSyntaxException) { searchNotice("正则错误 ${e.description} (${e.index})") }
            catch (e: Exception) { searchNotice(e.message ?: "匹配失败") }
        }
    }

    private fun searchNotice(text: String) {
        result = ""
        workspace.message(text)
    }

    fun hideSearch() {
        searchJob?.cancel()
        previous = ""
        result = ""
        search = false
        focus++
    }

    fun find() = find(false)

    fun find(backwards: Boolean) {
        if (jumping && search) return jump()
        if (!search || query.isEmpty()) return action(Action.Find)
        if (!options.plain) return scanMatches(if (backwards) SearchAction.Previous else SearchAction.Next)
        searchJob?.cancel()
        val term = query
        val file = doc.file
        val from = if (backwards) doc.start else doc.end
        result = "查找中…"
        searchJob = scope.launch {
            try {
                val pos = withContext(Dispatchers.IO) {
                    if (backwards) file.findPrevious(term, from) { !isActive }
                        ?: if (from < file.size && isActive) file.findPrevious(term, file.size) { !isActive } else null
                    else file.find(term, from) { !isActive }
                        ?: if (from > file.bom && isActive) file.find(term, file.bom.toLong()) { !isActive } else null
                }
                if (file !== doc.file || term != query) return@launch
                previousOptions = options
                previous = term
                if (pos == null) {
                    searchNotice("未找到匹配项")
                    found = -1L
                    next = 0
                } else {
                    found = pos
                    next = pos + term.toByteArray(file.charset).size
                    doc.select(pos, next)
                    result = "偏移 $pos B"
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { searchNotice(e.message ?: "查找失败") }
        }
    }

    fun configure(server: Boolean) {
        if (!server) prompt = Prompt.Configure(false, keywords.joinToString("\n"))
        else {
            try {
                val config = LanguageServers.config
                prompt = Prompt.Configure(true, if (Files.exists(config)) Files.readString(config).removePrefix("\uFEFF") else "{}")
            } catch (e: Exception) { workspace.message(e.message ?: "读取配置失败") }
        }
    }

    fun applyConfig(server: Boolean, value: String) {
        if (server) {
            LanguageServers.save(value)
            if (code != null) { stopServer(); language() }
        } else {
            val list = value.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
            require(list.size <= 64 && list.all { it.length <= 256 }) { "最多 64 个关键词，每个最多 256 个字符" }
            keywords = list
        }
    }

    fun switchLanguage(id: String?) = doc.enqueue {
        val restart = code != null
        stopServer()
        doc.setLanguage(id)
        if (restart && doc.languageId != "plaintext") language()
    }

    fun stopServer() {
        code?.close()
        code = null
        help = null
    }

    fun language(feature: Feature? = null, problem: Boolean = false) = doc.enqueue {
        val target = path
        if (target == null || doc.file.size > FULL_ANALYSIS_LIMIT) {
            workspace.message(if (target == null) "请先保存文件以识别语言" else "超过 2 MiB，仅启用本地高亮")
            return@enqueue
        }
        if (code?.failed == true) stopServer()
        val client = code ?: CodeSupport(target, scope, this).also { code = it }
        client.sync(feature)
        if (problem) client.nextProblem()
    }

    fun key(event: KeyEvent, editing: Boolean): Boolean {
        if (event.type != KeyEventType.KeyDown || busy || prompt != null) return false
        val key = event.key
        val shift = event.isShiftPressed
        val client = code
        if (client != null && client.choices.isNotEmpty()) {
            when (key) {
                Key.DirectionUp -> client.choice = (client.choice - 1).mod(client.choices.size)
                Key.DirectionDown -> client.choice = (client.choice + 1).mod(client.choices.size)
                Key.Enter, Key.Tab -> client.accept()
                Key.Escape -> client.dismiss()
                else -> { client.dismiss(); return this.key(event, editing) }
            }
            return true
        }
        if (search && !jumping && event.isAltPressed && !event.isCtrlPressed && !shift &&
            (key == Key.R || key == Key.C || key == Key.W)) {
            toggleSearchOption(key)
            return true
        }
        if (search && !jumping && event.isAltPressed && key == Key.Enter) {
            selectMatches()
            return true
        }
        if (editing && event.isCtrlPressed && event.isAltPressed) {
            when (key) {
                Key.DirectionUp -> doc.addVertical(-1)
                Key.DirectionDown -> doc.addVertical(1)
                Key.D -> doc.selectOccurrences(false)
                else -> return false
            }
            return true
        }
        if (editing && event.isAltPressed && !event.isCtrlPressed) {
            when (key) {
                Key.DirectionUp -> doc.lines(if (shift) LineAction.CopyUp else LineAction.Up)
                Key.DirectionDown -> doc.lines(if (shift) LineAction.Duplicate else LineAction.Down)
                Key.A -> if (shift) doc.transform(Transform.Block) else return false
                else -> return false
            }
            return true
        }
        if (event.isCtrlPressed && !event.isAltPressed) when (key) {
            Key.G -> searchMode(line = true)
            Key.H -> searchMode(replace = true)
            Key.N -> workspace.newTab()
            Key.O -> action(Action.Open)
            Key.S -> save(shift)
            Key.W -> close()
            Key.F -> action(Action.Find)
            Key.J, Key.Spacebar -> language(Feature.COMPLETE)
            Key.K -> if (shift && editing && Appearance.current.keymap == "VS Code") doc.lines(LineAction.Delete) else if (shift) configure(false) else return false
            Key.Equals, Key.Plus -> action(Action.Larger)
            Key.U -> if (shift) doc.unfold() else return false
            Key.Minus -> if (shift) doc.toggleFold() else action(Action.Smaller)
            Key.Zero -> resetZoom()
            Key.Comma -> action(Action.Settings)
            else -> if (!editing) return false else when (key) {
                Key.F2 -> doc.selectOccurrences(true)
                Key.Slash -> doc.lines(LineAction.Comment)
                Key.D -> if (Appearance.current.keymap == "VS Code") doc.selectOccurrences(false) else doc.lines(LineAction.Duplicate)
                Key.L -> if (shift && Appearance.current.keymap == "VS Code") doc.selectOccurrences(true) else if (shift) doc.lines(LineAction.Delete) else doc.selectCurrentLine()
                Key.Backslash -> doc.jumpPair()
                Key.A -> doc.selectAll()
                Key.X -> doc.cut()
                Key.C -> doc.copySelection()
                Key.V -> doc.paste()
                Key.Z -> if (shift) doc.redo() else doc.undo()
                Key.Y -> doc.redo()
                else -> return false
            }
        } else when (key) {
            Key.F3 -> find(shift)
            Key.F1 -> language(Feature.HOVER)
            Key.F8 -> language(problem = true)
            Key.F12 -> language(Feature.DEFINITION)
            Key.Escape -> if (help != null) help = null else if (editing && !search) doc.clearSelection() else hideSearch()
            else -> return false
        }
        return true
    }
}
