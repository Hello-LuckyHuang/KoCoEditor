package com.helloluckyhuang.mytextediter.ui

import androidx.compose.ui.input.key.*
import com.helloluckyhuang.mytextediter.workspace.Workspace

// Observe at window level so this also works on the empty page and in the tree.
// Only two short, unmodified press/release pairs count. Never consume Shift down.
internal class DoubleShift {
    private var held: Key? = null
    private var pressedAt = 0L
    private var releasedAt: Long? = null

    fun handle(event: KeyEvent, ws: Workspace): Boolean {
        val key = event.key
        if (key != Key.ShiftLeft && key != Key.ShiftRight || event.isAltPressed ||
            event.isCtrlPressed || event.isMetaPressed || ws.blocked) {
            held = null
            releasedAt = null
            return false
        }
        val now = System.nanoTime()
        if (event.type == KeyEventType.KeyDown) {
            if (held == null) {
                held = key
                pressedAt = now
            } else if (key != held) {
                held = null
                releasedAt = null
            }
        } else if (event.type == KeyEventType.KeyUp) {
            val tap = key == held && now - pressedAt < 300_000_000L
            held = null
            val last = releasedAt
            if (tap && last != null && now - last < 450_000_000L) {
                releasedAt = null
                ws.searchEverywhere()
                return true
            }
            releasedAt = if (tap) now else null
        }
        return false
    }
}
