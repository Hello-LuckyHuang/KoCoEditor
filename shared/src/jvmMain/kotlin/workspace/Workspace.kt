package com.helloluckyhuang.mytextediter.workspace

import androidx.compose.runtime.*
import androidx.compose.ui.input.key.*
import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.editor.Span
import com.helloluckyhuang.mytextediter.language.lsp.LanguageSnapshot
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.*
import java.nio.file.*
import kotlinx.coroutines.*
import org.eclipse.lsp4j.Position

internal class Notice(val text: String)

internal enum class Panel { Quick, Search, Replace }

internal class Workspace(
    val scope: CoroutineScope, initial: Loaded, val newWindow: () -> Unit, private val exit: () -> Unit,
    private val external: ((Loaded) -> Unit)? = null,
    private val projectWindow: ((Path) -> Unit)? = null
) {
    val notices = mutableStateListOf<Notice>()
    init { initial.error?.let(::message) }

    private fun editor(data: Loaded) = Editor(scope, data, this)
    val tabs = mutableStateListOf<Editor>().apply {
        if (initial.file.path != null || initial.transfer != null) add(editor(initial))
    }
    val groups = EditorGroups(tabs)
    val active get() = groups.current.selected
    fun register(tab: Editor) {
        tabs.add(tab)
        groups.current.add(tab)
    }
    fun unregister(tab: Editor) {
        groups.forget(tab)
        tabs.remove(tab)
    }
    private var emptyPrompt by mutableStateOf<Prompt?>(null)
    var prompt: Prompt?
        get() = active?.prompt ?: emptyPrompt
        set(value) {
            val tab = active
            if (tab == null) emptyPrompt = value else tab.prompt = value
        }

    fun dismiss() {
        emptyPrompt = null
        active?.dismiss()
    }

    fun chooseFile() { prompt = Prompt.Choose(false) { open(it) } }
    fun settings() { prompt = Prompt.Settings }
    fun refocus() { active?.let { it.focus++ } }
    private val closed = ArrayDeque<Path>()
    var canReopen by mutableStateOf(false)
        private set
    var root by mutableStateOf<Path?>(null)
        private set
    var folderChanged = false
        private set
    var sidebar by mutableStateOf(false)
    var width by mutableFloatStateOf(262f)
    var panel by mutableStateOf<Panel?>(null)
    var changing by mutableStateOf(false)
    val tree by lazy { FileTree(this) }
    val terminal = com.helloluckyhuang.mytextediter.terminal.TerminalPanelState(this)
    private var opening: Job? = null
    val blocked get() = changing || active?.busy == true || prompt != null || panel != null

    fun activate(tab: Editor) {
        if (blocked || tab !in tabs) return
        if (opening?.isActive == true) opening?.cancel()
        selectTab(tab)
    }

    fun focusGroup(group: EditorGroup, tab: Editor, secondary: Boolean = false) {
        if (blocked || tab !in tabs) return
        opening?.cancel()
        selectTab(tab, group, secondary)
    }

    private fun selectTab(tab: Editor, group: EditorGroup = groups.owner(tab) ?: groups.current, secondary: Boolean = false) {
        if (!groups.select(group, tab, secondary)) return
        terminal.editorSelected()
        tab.lastUsed = System.nanoTime()
        tab.focus++
    }

    private fun trimTabs(replacePreview: Boolean = false) {
        val limit = Appearance.current.tabLimit.toIntOrNull() ?: 0
        val candidates = tabs.filter { it !== active && !groups.shared(it) && groups.owner(it)?.selected !== it && !it.pinned && !it.busy && !it.dirty &&
            !it.doc.loadingEdit && !it.doc.hasPendingCommands && it.prompt == null }
            .sortedBy { it.lastUsed }
        val remove = candidates.filter { replacePreview && it.preview && it in groups.current.tabs }.toMutableList()
        if (limit > 0) remove += (candidates - remove.toSet()).take((tabs.size - limit - remove.size).coerceAtLeast(0))
        if (remove.isNotEmpty()) {
            remove.forEach(::unregister)
            remove.forEach { it.dispose() }
        }
    }

    fun newTab() {
        if (blocked) return
        val tab = editor(loadDocument(null))
        register(tab)
        activate(tab)
        trimTabs()
    }

    fun open(target: Path, position: Position? = null, hit: Span? = null, pin: Boolean = false,
             expected: TextFile? = null, preview: Boolean = false) {
        if (blocked) return
        opening?.cancel()
        opening = scope.launch {
            try {
                val path = withContext(Dispatchers.IO) { target.toRealPath() }
                openResolved(path, position, hit, pin, expected, preview)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(e.message ?: "打开失败") }
        }
    }

    fun openDropped(paths: List<Path>) {
        if (blocked || paths.isEmpty()) return
        // A normal open supersedes the previous request. Keep a drop in one job
        // so files from the same gesture cannot cancel one another.
        opening?.cancel()
        opening = scope.launch {
            var folder: Path? = null
            val failures = mutableListOf<String>()
            val seen = mutableSetOf<Path>()
            for (target in paths) {
                ensureActive()
                if (blocked) return@launch
                try {
                    val (path, directory) = withContext(Dispatchers.IO) {
                        val real = target.toRealPath()
                        real to Files.isDirectory(real)
                    }
                    if (!seen.add(path)) continue
                    if (directory) {
                        if (folder == null) folder = path
                    } else {
                        openResolved(path)
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { failures += "${target.fileName} — ${e.message ?: "打开失败"}" }
            }
            if (blocked) return@launch
            if (failures.isNotEmpty()) message(failures.joinToString("\n", prefix = "以下文件无法打开：\n", limit = 8))
            else folder?.let(::dropped)
        }
    }

    private suspend fun openResolved(path: Path, position: Position? = null, hit: Span? = null, pin: Boolean = false,
                                     expected: TextFile? = null, preview: Boolean = false) {
        val existing = tabs.firstOrNull { it.path == path }
        val loaded = if (existing == null) withContext(Dispatchers.IO) { loadDocument(path) } else null
        if (blocked || existing != null && existing !in tabs) return
        if (expected != null) {
            val current = existing?.doc?.file ?: loaded?.file ?: return
            val valid = withContext(Dispatchers.IO) { expected.unchanged() && current.unchanged() }
            if (blocked || existing != null && existing !in tabs) return
            if (!valid || current.encoding != expected.encoding || existing != null &&
                (existing.dirty || existing.doc.file !== current || existing.doc.loadingEdit || existing.doc.hasPendingCommands)) {
                message("文件已更改或有未保存的编辑，请保存并重新搜索")
                return
            }
        }
        if (loaded != null && external != null && Appearance.current.externalWindow &&
            root?.let { !path.startsWith(it) } == true && hit == null && position == null) {
            external(loaded)
            return
        }
        val placeholder = active?.takeIf {
            tabs.size == 1 && groups.leaves.size == 1 && it !in groups.current.paired && it.path == null && !it.pinned && !it.dirty && it.doc.file.size == 0L &&
                !it.doc.loadingEdit && !it.doc.hasPendingCommands
        }
        val tab = existing ?: editor(checkNotNull(loaded)).also { register(it) }
        if (placeholder != null) { unregister(placeholder); placeholder.dispose() }
        if (pin) tab.pinned = true
        if (existing == null || !preview || pin) tab.preview = preview && !pin
        selectTab(tab)
        trimTabs(tab.preview)
        val file = tab.doc.file
        val range = if (position != null && file.size <= FULL_ANALYSIS_LIMIT) withContext(Dispatchers.IO) {
            val byte = LanguageSnapshot(file).byteAt(position)
            Span(byte, byte)
        } else hit
        if (range != null && active === tab && file === tab.doc.file && range.end <= file.size)
            tab.doc.select(range.start, range.end)
    }

    fun message(text: String) {
        if (text.isBlank() || Appearance.current.quietNotifications) return
        notices.removeAll { it.text == text }
        if (notices.size >= 3) notices.removeAt(0)
        notices.add(Notice(text))
    }

    fun reopen() {
        closed.removeLastOrNull()?.let { open(it) }
        canReopen = closed.isNotEmpty()
    }

    fun closeWindow() {
        if (prompt != null) { dismiss(); return }
        if (terminal.confirmClose) prompt = Prompt.Exit("终端仍在运行。关闭窗口将终止其中的程序，是否继续？") { closeTabs(tabs.toList(), true) }
        else if (Appearance.current.confirmExit) prompt = Prompt.Exit { closeTabs(tabs.toList(), true) }
        else closeTabs(tabs.toList(), true)
    }

    fun closeViews(group: EditorGroup, items: List<Editor>) {
        if (blocked || group !in groups.all) return
        val targets = items.filter { it in group.tabs }
        val (shared, last) = targets.partition { groups.shared(it) }
        if (shared.any { it.busy || it.doc.loadingEdit || it.doc.hasPendingCommands }) return
        fun finish() {
            shared.forEach { groups.remove(group, it) }
            active?.let { selectTab(it, groups.current, groups.secondary) }
        }
        if (last.isEmpty()) finish() else closeTabs(last, afterClose = ::finish)
    }

    fun transfer(group: EditorGroup, tab: Editor, move: Boolean) {
        if (blocked || tab !in group.tabs || tab.busy || tab.doc.loadingEdit || tab.doc.hasPendingCommands) return
        val openWindow = external ?: return
        openWindow(tab.windowCopy(group))
        if (!move) return
        groups.remove(group, tab)
        if (groups.owner(tab) == null) {
            tabs.remove(tab)
            tab.clearDraft()
            tab.dispose()
        }
        active?.let { selectTab(it, groups.current, groups.secondary) }
    }

    fun closeTabs(items: List<Editor>, window: Boolean = false, afterClose: () -> Unit = {}) {
        if (blocked || !window && items.isEmpty()) return
        opening?.cancel()
        val previous = active
        val recover = window && Appearance.current.hotExit
        val pending = ArrayDeque(items)
        fun skip(tab: Editor) = !tab.dirty || !window && Appearance.current.discard ||
            recover && !tab.external && tab.doc.file.size <= DRAFT_LIMIT
        // Keep all tabs alive until every save prompt has been resolved.
        fun advance() {
            while (pending.isNotEmpty() && skip(pending.first()) && !pending.first().doc.loadingEdit &&
                !pending.first().busy && !pending.first().doc.hasPendingCommands) pending.removeFirst()
            val next = pending.removeFirstOrNull()
            if (next != null) {
                activate(next)
                next.confirmClose { scope.launch { yield(); advance() } }
                return
            }
            if (window) {
                if (!folderChanged && tabs.isEmpty() && !Appearance.current.restore) { exit(); return }
                changing = true
                tabs.forEach { it.doc.lock(true) }
                scope.launch {
                    try {
                        val drafts = tabs.filter { it.dirty && recover && skip(it) }
                        drafts.forEach { it.storeDraft() }
                        storeSession()
                        tabs.filter { it !in drafts }.forEach { it.clearDraft() }
                        exit()
                    } catch (e: Exception) {
                        changing = false
                        tabs.forEach { it.doc.lock(false) }
                        message("未能保存会话，窗口已保留：" + e.message.orEmpty())
                    }
                }
                return
            }
            detachTabs(items, previous)
            for (tab in items) {
                tab.path?.let { closed.addLast(it) }
                if (closed.size > 30) closed.removeFirst()
                tab.clearDraft()
                tab.dispose()
            }
            canReopen = closed.isNotEmpty()
            afterClose()
            if (groups.all.all { it.items.isEmpty() } && root == null && Appearance.current.closeEmpty) closeTabs(emptyList(), true) else refocus()
        }
        advance()
    }

    private fun detachTabs(items: List<Editor>, previous: Editor?) {
        val restore = previous?.let { groups.owner(it) }
        items.forEach(::unregister)
        if (previous != null && previous in tabs && restore != null) selectTab(previous, restore)
        else active?.let { selectTab(it) }
    }

    fun tabsUnder(paths: List<Path>) = tabs.filter { tab -> paths.any { tab.path?.startsWith(it) == true } }

    fun moveToTrash(paths: List<Path>) {
        val base = root ?: return
        if (blocked || paths.isEmpty()) return
        val affected = tabsUnder(paths)
        if (affected.any { it.busy || it.doc.loadingEdit || it.doc.hasPendingCommands }) {
            message("文件正在写入，请稍后重试")
            return
        }
        opening?.cancel()
        val previous = active
        val order = tabs.toList()
        changing = true
        affected.forEach { it.doc.lock(true) }
        detachTabs(affected, previous)
        scope.launch {
            // Keep the detached editors alive until the shell confirms each move.
            val moved = mutableListOf<Path>()
            var failure: String? = null
            try {
                withContext(Dispatchers.IO) {
                    require(base.toRealPath() == base) { "项目目录已改变" }
                    for (path in paths) {
                        require(path != base && path.normalize() == path && path.startsWith(base) &&
                            path.parent.toRealPath() == path.parent) { "无法删除项目目录或链接目录下的文件：$path" }
                        recycle(path)
                        moved.add(path)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: "无法移到回收站" }
            finally {
                fun deleted(file: Path) = moved.any { file.startsWith(it) }
                val (discard, restore) = affected.partition { tab -> tab.path?.let(::deleted) == true }
                discard.forEach { it.clearDraft(); it.dispose() }
                if (restore.isNotEmpty()) {
                    restore.forEach { it.doc.lock(false) }
                    val remaining = order.filterNot { it in discard }
                    remaining.forEachIndexed { i, tab -> if (tab in restore) { tabs.add(i, tab); groups.current.add(tab) } }
                    if (previous != null && previous in restore) selectTab(previous)
                }
                closed.removeAll { deleted(it) }
                canReopen = closed.isNotEmpty()
                tree.forgetRemoved(moved)
                changing = false
                tree.refresh()
                refocus()
            }
            failure?.let(::message)
        }
    }

    fun chooseFolder() = chooseFolder(null)

    private fun chooseFolder(after: Panel?) {
        prompt = Prompt.Choose(false, folder = true) { folder -> openProject(folder, after) }
    }

    fun dropped(folder: Path) {
        if (blocked) return
        when (Appearance.current.folderDrop) {
            "打开" -> openProject(folder)
            "忽略" -> return
            else -> prompt = Prompt.Folder(folder, true) { if (it == "打开") openProject(folder) }
        }
    }

    fun openProject(folder: Path, after: Panel? = null) {
        if (blocked) return
        if (root != null && root != folder && projectWindow != null && after == null) {
            when (Appearance.current.folderWindow) {
                "当前窗口" -> Unit
                "新窗口" -> return projectWindow.invoke(folder)
                else -> {
                    prompt = Prompt.Folder(folder, false) {
                        if (it == "新窗口") projectWindow.invoke(folder) else openHere(folder, null)
                    }
                    return
                }
            }
        }
        openHere(folder, after)
    }

    private fun openHere(folder: Path, after: Panel?) {
        changing = true
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    folder.toRealPath().also { require(Files.isDirectory(it)) { "项目目录不可用：$folder" } }
                }
                useFolder(target)
                panel = after
                refocus()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message("无法打开项目：$folder\n${e.message.orEmpty()}") }
            finally { changing = false }
        }
    }

    fun useFolder(folder: Path?) {
        opening?.cancel()
        val previous = root
        if (folder != previous) folderChanged = true
        root = folder
        terminal.switchFolder(previous, folder)
        sidebar = folder != null
        tree.reset(folder)
        if (folder != null && Appearance.current.recentDirs) scope.launch {
            try { ProjectHistory.record(folder) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message("无法记录最近项目：${e.message.orEmpty()}") }
        }
    }

    fun show(mode: Panel) {
        if (root == null) { sidebar = true; chooseFolder(mode) } else panel = mode
    }

    fun searchEverywhere() {
        if (!blocked) prompt = Prompt.Palette(PaletteMode.Everywhere)
    }

    fun cycleTab(step: Int) {
        val local = groups.current.tabs
        active?.let { activate(local[(local.indexOf(it) + step).mod(local.size)]) }
    }

    private var chordUntil = 0L
    private fun tabKey(event: KeyEvent, tab: Editor): Boolean {
        val key = event.key
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        val group = groups.current
        if (key.nativeKeyCode in 16..18) return false
        val chord = System.nanoTime() < chordUntil
        chordUntil = 0
        if (event.isAltPressed) {
            if (ctrl || !shift) return false
            when (key) {
                Key.C -> copyPath(tab)
                Key.R -> tab.path?.let { tree.system(it, "reveal") }
                else -> return false
            }
        } else if (chord) {
            val closable = group.tabs.filterNot { it.pinned }
            when {
                key == Key.Enter -> if (shift) tab.togglePin() else tab.preview = false
                key == Key.Zero && ctrl -> tab.doc.foldRanges()
                key == Key.J && ctrl -> tab.doc.unfold()
                key == Key.Comma && ctrl -> tab.doc.foldSelection()
                ctrl && key.nativeKeyCode in 49..55 -> tab.doc.foldRanges(level = key.nativeKeyCode - 48)
                key == Key.W && !ctrl -> closeViews(group, closable)
                key == Key.U && !ctrl -> closeViews(group, closable.filter { it.savedTab() })
                key == Key.O && !ctrl -> transfer(group, tab, move = false)
                key == Key.C && ctrl && shift -> copyPath(tab, true)
                key == Key.Backslash && ctrl -> if (shift) toggleInner(group, tab) else divide(group, tab, Direction.Up)
                else -> return false
            }
        } else if (ctrl && !shift) when (key) {
            Key.K -> chordUntil = System.nanoTime() + (Appearance.current.chordTimeout.toLongOrNull() ?: 1000L)
                .coerceIn(0L, 60000L) * 1_000_000
            Key.F4 -> tab.close()
            Key.Backslash -> divide(group, tab, Direction.Right)
            else -> return false
        } else return false
        return true
    }

    fun key(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || blocked) return false
        if (!terminal.focused && active?.let { tabKey(event, it) } == true) return true
        if (event.isAltPressed && event.key == Key.One) { sidebar = !sidebar; return true }
        if (!event.isCtrlPressed || event.isAltPressed) return false
        val shift = event.isShiftPressed
        when (event.key) {
            Key.Tab -> cycleTab(if (shift) -1 else 1)
            Key.B -> sidebar = !sidebar
            Key.P -> if (shift) prompt = Prompt.Palette(PaletteMode.Commands) else show(Panel.Quick)
            Key.F -> if (shift) show(Panel.Search) else return false
            Key.H -> if (shift) show(Panel.Replace) else return false
            Key.O -> if (shift) chooseFolder() else chooseFile()
            Key.Comma -> settings()
            Key.N -> if (shift) newWindow() else newTab()
            Key.W -> if (shift) closeWindow() else active?.close()
            Key.T -> if (shift) reopen() else return false
            else -> return false
        }
        return true
    }

    fun dispose() {
        terminal.dispose()
        opening?.cancel()
        tabs.forEach { it.dispose() }
    }
}

internal fun Editor.savedTab() = !dirty && !busy && !doc.loadingEdit && !doc.hasPendingCommands
internal fun Editor.togglePin() {
    pinned = !pinned
    if (pinned) preview = false
}

internal fun Workspace.copyPath(tab: Editor, relative: Boolean = false) {
    val path = tab.path ?: return
    val value = if (relative) root?.takeIf { path.startsWith(it) }?.relativize(path) ?: return else path
    val separator = if (relative) Appearance.current.relativeStyle else Appearance.current.pathStyle
    val text = if (separator == "/" || separator == "\\") value.toString().replace(java.io.File.separator, separator) else value.toString()
    active?.doc?.writeClipboard?.invoke(text)
}
