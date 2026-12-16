package com.helloluckyhuang.mytextediter.workspace

import androidx.compose.runtime.*
import androidx.compose.ui.input.key.*
import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.editor.Span
import com.helloluckyhuang.mytextediter.language.lsp.LanguageSnapshot
import com.helloluckyhuang.mytextediter.text.*
import kotlinx.coroutines.*
import org.eclipse.lsp4j.Position
import java.nio.file.*

internal enum class Panel { Quick, Search, Replace }

internal class Workspace(
    val scope: CoroutineScope, initial: Loaded, val newWindow: () -> Unit, private val exit: () -> Unit
) {
    private fun editor(data: Loaded) = Editor(scope, data, this)
    val tabs = mutableStateListOf(editor(initial))
    var active by mutableStateOf(tabs.first())
        private set
    private val closed = ArrayDeque<Path>()
    var root by mutableStateOf<Path?>(null)
        private set
    var sidebar by mutableStateOf(false)
    var width by mutableFloatStateOf(262f)
    var panel by mutableStateOf<Panel?>(null)
    var changing by mutableStateOf(false)
    val tree by lazy { FileTree(this) }
    private var opening: Job? = null
    val blocked get() = changing || active.busy || active.prompt != null || panel != null

    fun activate(tab: Editor) {
        if (blocked || tab !in tabs) return
        if (opening?.isActive == true) opening?.cancel()
        selectTab(tab)
    }

    private fun selectTab(tab: Editor) {
        active = tab
        tab.focus++
    }

    fun newTab() {
        if (blocked) return
        val tab = editor(loadDocument(null))
        tabs.add(tab)
        activate(tab)
    }

    fun open(target: Path, position: Position? = null, hit: Span? = null, pin: Boolean = false) {
        if (blocked) return
        opening?.cancel()
        opening = scope.launch {
            try {
                val path = withContext(Dispatchers.IO) { target.toRealPath() }
                val existing = tabs.firstOrNull { it.path == path }
                val loaded = if (existing == null) withContext(Dispatchers.IO) { loadDocument(path) } else null
                if (blocked || existing != null && existing !in tabs) return@launch
                val placeholder = active.takeIf {
                    tabs.size == 1 && it.path == null && !it.pinned && !it.dirty && it.doc.file.size == 0L &&
                        !it.doc.loadingEdit && !it.doc.hasPendingCommands
                }
                val tab = existing ?: editor(checkNotNull(loaded)).also { tabs.add(it) }
                if (placeholder != null) { tabs.remove(placeholder); placeholder.dispose() }
                if (pin) tab.pinned = true
                selectTab(tab)
                val file = tab.doc.file
                val range = if (position != null && file.size <= FULL_ANALYSIS_LIMIT) withContext(Dispatchers.IO) {
                    val byte = LanguageSnapshot(file).byteAt(position)
                    Span(byte, byte)
                } else hit
                if (range != null && active === tab && file === tab.doc.file && range.end <= file.size)
                    tab.doc.select(range.start, range.end)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(e.message ?: "打开失败") }
        }
    }

    fun message(text: String) {
        if (active.prompt == null) active.prompt = Prompt.Message(text)
    }

    fun reopen() { closed.removeLastOrNull()?.let { open(it) } }

    fun closeWindow() {
        if (active.prompt != null) { active.dismiss(); return }
        closeTabs(tabs.toList(), true)
    }

    fun closeTabs(items: List<Editor>, window: Boolean = false) {
        if (blocked || items.isEmpty()) return
        opening?.cancel()
        val previous = active
        val pending = ArrayDeque(items)
        // Keep all tabs alive until every save prompt has been resolved.
        fun advance() {
            while (pending.isNotEmpty() && !pending.first().dirty && !pending.first().doc.loadingEdit &&
                !pending.first().busy && !pending.first().doc.hasPendingCommands) pending.removeFirst()
            val next = pending.removeFirstOrNull()
            if (next != null) {
                activate(next)
                next.confirmClose { scope.launch { yield(); advance() } }
                return
            }
            if (window) {
                if (root == null) { exit(); return }
                changing = true
                scope.launch {
                    try { storeSession() }
                    catch (e: Exception) { active.status = e.message ?: "会话保存失败" }
                    finally { exit() }
                }
                return
            }
            val index = tabs.indexOf(active)
            for (tab in items) {
                tab.path?.let { closed.addLast(it) }
                if (closed.size > 30) closed.removeFirst()
                tabs.remove(tab)
                tab.dispose()
            }
            if (tabs.isEmpty()) tabs.add(editor(loadDocument(null)))
            active = if (previous in tabs) previous else tabs[index.coerceIn(tabs.indices)]
            active.focus++
        }
        advance()
    }

    fun chooseFolder() = chooseFolder(null)

    private fun chooseFolder(after: Panel?) {
        active.prompt = Prompt.Choose(false, folder = true) { folder ->
            scope.launch {
                try {
                    useFolder(withContext(Dispatchers.IO) { folder.toRealPath() })
                    panel = after
                }
                catch (e: Exception) { message(e.message ?: "无法打开文件夹") }
            }
        }
    }

    fun useFolder(folder: Path?) {
        opening?.cancel()
        root = folder
        sidebar = folder != null
        tree.reset(folder)
    }

    fun show(mode: Panel) {
        if (root == null) { sidebar = true; chooseFolder(mode) } else panel = mode
    }

    fun key(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || blocked) return false
        if (event.isAltPressed && event.key == Key.One) { sidebar = !sidebar; return true }
        if (!event.isCtrlPressed || event.isAltPressed) return false
        val shift = event.isShiftPressed
        when (event.key) {
            Key.Tab -> activate(tabs[(tabs.indexOf(active) + if (shift) -1 else 1).mod(tabs.size)])
            Key.B -> sidebar = !sidebar
            Key.P -> show(Panel.Quick)
            Key.F -> if (shift) show(Panel.Search) else return false
            Key.H -> if (shift) show(Panel.Replace) else return false
            Key.O -> if (shift) chooseFolder() else return false
            Key.N -> if (shift) newWindow() else newTab()
            Key.W -> if (shift) closeWindow() else active.close()
            Key.T -> if (shift) reopen() else return false
            else -> return false
        }
        return true
    }

    fun dispose() {
        opening?.cancel()
        tabs.forEach { it.dispose() }
    }
}
