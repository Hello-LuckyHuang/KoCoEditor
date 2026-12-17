package com.helloluckyhuang.mytextediter.terminal

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import java.nio.file.Path

internal class TerminalPanelState(private val ws: Workspace) {
    val sessions = mutableStateListOf<TerminalSession>()
    var current by mutableStateOf<TerminalSession?>(null)
        private set
    var visible by mutableStateOf(false)
        private set
    var height by mutableFloatStateOf(240f)
    var focused by mutableStateOf(false)
    var focus by mutableIntStateOf(0)
    private var serial = 0

    fun open(path: Path? = null, shell: Shell = Shell.PowerShell) {
        val directory = path ?: ws.root ?: ws.active?.path?.parent ?: Path.of(System.getProperty("user.home"))
        val session = TerminalSession(++serial, shell, directory)
        sessions.add(session)
        select(session)
    }

    fun select(session: TerminalSession) {
        current = session
        visible = true
        focus++
    }

    fun toggle() {
        if (visible) {
            visible = false
            focused = false
            ws.refocus()
        } else current?.let(::select) ?: open()
    }

    fun kill(session: TerminalSession) {
        val index = sessions.indexOf(session)
        if (index < 0) return
        sessions.removeAt(index)
        session.close()
        if (sessions.isEmpty()) {
            current = null
            if (visible) toggle()
        } else select(if (session === current) sessions[index.coerceAtMost(sessions.lastIndex)] else current!!)
    }

    fun dispose() = sessions.forEach { it.close() }
}
