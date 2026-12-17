package com.helloluckyhuang.mytextediter.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser

@Composable
internal fun RefreshWindowFrame(window: ComposeWindow) {
    if (!System.getProperty("os.name").startsWith("Windows")) return
    LaunchedEffect(window) {
        // Miuix has installed its WM_NCCALCSIZE handler by now. A new window
        // at the saved size may otherwise keep the original non-client area.
        while (!window.isShowing) withFrameNanos { }
        val hwnd = HWND(Pointer(window.windowHandle))
        val user32 = User32.INSTANCE
        val style = user32.GetWindowLong(hwnd, WinUser.GWL_STYLE)
        // Keep WS_THICKFRAME and the minimize/maximize capabilities used by Miuix.
        if (style and WinUser.WS_CAPTION != 0)
            user32.SetWindowLong(hwnd, WinUser.GWL_STYLE, style and WinUser.WS_CAPTION.inv())
        val flags = WinUser.SWP_FRAMECHANGED or WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE or
            WinUser.SWP_NOZORDER or WinUser.SWP_NOACTIVATE
        user32.SetWindowPos(hwnd, null, 0, 0, 0, 0, flags)
    }
}
