package com.helloluckyhuang.mytextediter.terminal

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import com.helloluckyhuang.mytextediter.app.Editor
import java.nio.file.Path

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

    fun open(path: Path? = null, shell: Shell = Shell.PowerShell) {
        val directory = path ?: ws.root ?: ws.active?.path?.parent ?: Path.of(System.getProperty("user.home"))
        val session = TerminalSession(++serial, shell, directory)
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
