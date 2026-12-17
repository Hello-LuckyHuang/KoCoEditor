package com.helloluckyhuang.mytextediter.ui

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.window.MiuixWindow
import kotlin.test.*

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class WindowFrameTest {
    @Test fun additionalWindowsUseFullClientHeight() {
        if (!System.getProperty("os.name").startsWith("Windows") || java.awt.GraphicsEnvironment.isHeadless()) return
        val styles = mutableListOf<Int>()
        val gaps = mutableListOf<Int>()
        runBlocking {
            withTimeout(20000) {
                awaitApplication {
                    var count by remember { mutableIntStateOf(1) }
                    repeat(count) { index ->
                        key(index) {
                            val state = rememberWindowState(position = WindowPosition((-1600).dp, 30.dp),
                                width = 560.dp, height = 360.dp)
                            MiuixWindow(onCloseRequest = ::exitApplication, state = state, focusable = false) {
                                RefreshWindowFrame(window)
                                LaunchedEffect(window) {
                                    while (!window.isShowing) withFrameNanos { }
                                    delay(250)
                                    val hwnd = WinDef.HWND(Pointer(window.windowHandle))
                                    styles.add(User32.INSTANCE.GetWindowLong(hwnd, WinUser.GWL_STYLE))
                                    val outer = WinDef.RECT()
                                    val client = WinDef.RECT()
                                    check(User32.INSTANCE.GetWindowRect(hwnd, outer))
                                    check(User32.INSTANCE.GetClientRect(hwnd, client))
                                    gaps.add(outer.bottom - outer.top - client.bottom + client.top)
                                    if (index == 2) exitApplication() else count++
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(listOf(0, 0, 0), gaps)
        for (style in styles) {
            assertEquals(0, style and WinUser.WS_CAPTION)
            assertTrue(style and WinUser.WS_THICKFRAME != 0)
        }
    }
}
