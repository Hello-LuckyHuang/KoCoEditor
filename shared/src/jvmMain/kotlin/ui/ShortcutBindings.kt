package com.helloluckyhuang.mytextediter.ui

import androidx.compose.ui.input.key.*
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.workspace.Workspace

internal class ShortcutBindings {
    private var first = ""
    private var until = 0L
    private var source = ""
    private var bindings = emptyMap<String, String>()

    fun handle(event: KeyEvent, ws: Workspace): Boolean {
        val settings = Appearance.current
        if (ws.blocked || event.type != KeyEventType.KeyDown || settings.bindings.isBlank()) return false
        if (source != settings.bindings) {
            source = settings.bindings
            bindings = source.split(';').mapNotNull {
                val key = it.substringBefore('=').trim().uppercase()
                val name = it.substringAfter('=', "").trim().removeSuffix("…")
                if (key.isBlank() || name.isBlank()) null else key to name
            }.toMap()
            first = ""
        }
        if (System.nanoTime() > until) first = ""
        val code = event.key.nativeKeyCode
        if (code in 16..18) return false
        if (!event.isCtrlPressed && !event.isAltPressed && first.isEmpty() && code !in 112..123) return false
        val key = buildString {
            if (event.isCtrlPressed) append("CTRL+")
            if (event.isAltPressed) append("ALT+")
            if (event.isShiftPressed) append("SHIFT+")
            append(java.awt.event.KeyEvent.getKeyText(code).uppercase())
        }
        val stroke = if (first.isEmpty()) key else "$first $key"
        first = ""
        val command = bindings[stroke]
        if (command != null) {
            val row = commandRows(ws, false).firstOrNull { it.title.removeSuffix("…") == command || uiText(it.title).removeSuffix("…") == command }
            if (row == null) ws.message("命令不存在或当前不可用：$command") else row.run()
            return true
        }
        if (bindings.keys.none { it.startsWith("$stroke ") }) return false
        first = stroke
        until = System.nanoTime() + (settings.chordTimeout.toLongOrNull() ?: 1000).coerceIn(0, 60000) * 1_000_000
        return true
    }
}
