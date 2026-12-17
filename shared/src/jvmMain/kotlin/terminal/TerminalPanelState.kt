package com.helloluckyhuang.mytextediter.terminal

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import com.helloluckyhuang.mytextediter.app.Editor
import java.nio.file.Path
import com.helloluckyhuang.mytextediter.app.Prompt
import com.helloluckyhuang.mytextediter.settings.Appearance
import kotlinx.coroutines.*

internal class TerminalPanelState(private val ws: Workspace) {
    private val groups get() = ws.groups
    private val bottom get() = groups.bottom
    private var expanded by mutableStateOf(false)
    val visible get() = expanded && bottom.items.isNotEmpty()
    var height by mutableFloatStateOf(240f)
    var focusedSession by mutableStateOf<TerminalSession?>(null)
    val focused get() = focusedSession != null
    var requested by mutableStateOf<TerminalSession?>(null)
        private set
    val current get() = focusedSession ?: requested ?: bottom.active as? TerminalSession
        ?: groups.current.active as? TerminalSession
    var focus by mutableIntStateOf(0)
        private set
    private var serial = 0

    private val sessions get() = groups.all.flatMap { it.items.filterIsInstance<TerminalSession>() }
    val confirmClose get() = Appearance.current.terminalConfirm && sessions.any { it.running }
    private val history by lazy { TerminalHistory() }
    private var pending: Job? = null
    private var generation = 0
    private val loaded = mutableSetOf<Path>()

    private suspend fun persist(root: Path, tabs: List<TerminalSession>) {
        try {
            withContext(Dispatchers.IO) {
                val outputs = if (!Appearance.current.terminalRestore) emptyList() else tabs.map {
                    TerminalOutput(it.label, it.recentOutput())
                }.filter { it.lines.isNotEmpty() }
                history.save(root, outputs)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { ws.message("无法保存终端输出：" + e.message) }
    }

    suspend fun store() {
        pending?.join()
        val tabs = sessions.groupBy { it.project }
        for (root in (tabs.keys + ws.root).filterNotNull())
            persist(root, tabs[root].orEmpty())
    }

    fun switchFolder(previous: Path?, folder: Path?) {
        if (previous == folder) return
        val old = sessions.filter { it.project == previous }
        old.filter { it.restored != null }.forEach { remove(it) }
        val ticket = ++generation
        val prior = pending
        pending = ws.scope.launch {
            prior?.join()
            if (previous != null && (old.isNotEmpty() || previous in loaded)) persist(previous, old)
            if (ticket != generation || folder == null || ws.root != folder || !Appearance.current.terminalRestore ||
                sessions.any { it.project == folder }) return@launch
            val outputs = try { withContext(Dispatchers.IO) { history.read(folder) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { ws.message("无法读取终端输出：" + e.message); return@launch }
            if (ticket != generation || ws.root != folder || !Appearance.current.terminalRestore) return@launch
            loaded.add(folder)
            for (output in outputs) {
                bottom.add(TerminalSession(++serial, Shell.Cmd, folder, project = folder,
                    restored = output.lines, label = output.label))
            }
        }
    }

    fun open(path: Path? = null, shell: Shell? = null) {
        val prefs = Appearance.current
        val session = try {
            val directory = path ?: ws.root ?: terminalDirectory(prefs.terminalDirectory)
            val profile = shell?.let { TerminalProfile(it) } ?: terminalProfile(prefs.terminalShell)
            TerminalSession(++serial, profile.shell, directory, ws.root, profile)
        } catch (e: Exception) {
            ws.message("无法打开终端：" + e.message)
            return
        }
        bottom.add(session)
        select(session)
    }

    fun editorSelected() {
        requested = null
        if (groups.current === bottom) expanded = true
    }

    fun select(session: TerminalSession) {
        val group = groups.owner(session) ?: return
        if (group === bottom) expanded = true
        group.active = session
        if (group !== bottom || groups.current === bottom) {
            groups.current = if (group === bottom) groups.leaves.first() else group
            groups.secondary = false
        }
        requested = session
        focus++
    }

    fun toggle() {
        if (visible) {
            expanded = false
            val main = groups.current.takeUnless { it === bottom } ?: groups.leaves.first()
            if (groups.current !== main) groups.secondary = false
            groups.current = main
            when (val tab = main.active) {
                is TerminalSession -> select(tab)
                is Editor -> ws.focusGroup(main, tab)
                else -> requested = null
            }
        } else when (val tab = bottom.active) {
            is TerminalSession -> select(tab)
            is Editor -> ws.focusGroup(bottom, tab)
            else -> open()
        }
    }

    fun kill(session: TerminalSession) {
        if (Appearance.current.terminalConfirm && session.running)
            ws.prompt = Prompt.Exit("“${session.name}”仍在运行。关闭将终止其中的程序，是否继续？", "关闭终端") { remove(session) }
        else remove(session)
    }

    private fun remove(session: TerminalSession) {
        val group = groups.owner(session) ?: return
        val selected = group.active === session
        groups.remove(group, session)
        if (focusedSession === session) focusedSession = null
        if (requested === session) requested = null
        session.close()
        if (selected) {
            val next = if (group.items.isEmpty()) groups.current else group
            when (val tab = next.active) {
                is TerminalSession -> select(tab)
                is Editor -> ws.focusGroup(next, tab)
                else -> Unit
            }
        }
    }

    fun dispose() = groups.all.forEach { group ->
        group.items.filterIsInstance<TerminalSession>().forEach { it.close() }
    }
}
