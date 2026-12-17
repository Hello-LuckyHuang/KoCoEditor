package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.loadDocument
import com.helloluckyhuang.mytextediter.app.Loaded
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.AppIcon
import com.helloluckyhuang.mytextediter.ui.components.LocalUiStyle
import com.helloluckyhuang.mytextediter.ui.components.Palette
import com.helloluckyhuang.mytextediter.ui.settings.editorColors
import com.helloluckyhuang.mytextediter.ui.settings.useDarkTheme
import com.helloluckyhuang.mytextediter.workspace.restoreSession
import com.helloluckyhuang.mytextediter.workspace.restoreStartupFolder
import com.helloluckyhuang.mytextediter.workspace.Workspace
import java.nio.file.Path
import org.jetbrains.skia.impl.Library
import top.yukonga.miuix.kmp.window.MiuixWindow
import top.yukonga.miuix.kmp.window.MiuixWindowProperties

private class EditorWindowState(val initial: Loaded, val trace: StartupTrace? = null, val startup: Boolean = false, val folder: Path? = null)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
fun launchEditor(args: Array<String>) {
    val trace = StartupTrace.fromEnvironment()
    val read = java.util.concurrent.CompletableFuture.supplyAsync {
        // Read persisted display settings alongside native library startup.
        Appearance.current
        try { loadDocument(args.firstOrNull()?.takeIf { it.isNotBlank() }?.let { Path.of(it) }) }
        catch (e: Exception) { loadDocument(null).copy(error = e.message ?: "无法打开文件") }
    }
    Library.staticLoad()
    application {
        val prefs = Appearance.current
        val dark = prefs.useDarkTheme()
        val colors = prefs.editorColors(dark)
        SideEffect { Palette.dark = dark; Palette.editor = colors }
        // Apply zoom to the whole frame so native hit testing and caption insets
        // use the same density as the editor and the menu popups.
        val scale = (prefs.zoom.removeSuffix("%").toIntOrNull() ?: 100).coerceIn(75, 200) / 100f
        val frame = MiuixWindowProperties.default(
            minSize = DpSize(480.dp, 320.dp),
            captionBarHeight = 36.dp,
            captionButtonIsDarkTheme = dark,
            backgroundIsDarkTheme = dark,
            extraDisplayScale = scale
        )
        val projects = remember { mutableStateMapOf<Workspace, () -> Unit>() }
        val windows = remember { mutableStateListOf(EditorWindowState(read.join(), trace, startup = true)) }
        if (windows.isEmpty()) exitApplication()
        for (tab in windows) key(tab) {
            val scope = rememberCoroutineScope()
            val workspace = remember {
                Workspace(scope, tab.initial, { windows.add(EditorWindowState(loadDocument(null))) }, { windows.remove(tab) },
                    { windows.add(EditorWindowState(it)) },
                    { windows.add(EditorWindowState(loadDocument(null), folder = it)) })
            }
            DisposableEffect(workspace) { onDispose { workspace.dispose() } }
            val bounds = remember {
                if (Appearance.current.rememberBounds) Appearance.bounds() else null
            }
            val windowState = rememberWindowState(
                width = (bounds?.width ?: 1060).dp, height = (bounds?.height ?: 720).dp,
                position = bounds?.let { WindowPosition(it.x.dp, it.y.dp) }
                    ?: WindowPosition.Aligned(androidx.compose.ui.Alignment.Center))
            LaunchedEffect(workspace) {
                tab.folder?.let { workspace.openProject(it) }
                if (tab.startup) {
                    if (args.firstOrNull().isNullOrBlank()) workspace.restoreSession(automatic = true)
                    else if (System.getenv("MTE_BENCH_EXIT") != "1") {
                        withFrameNanos { }
                        workspace.restoreStartupFolder()
                    }
                }
            }
            val bindings = remember(workspace) { ShortcutBindings() }
            val shift = remember(workspace) { DoubleShift() }
            MiuixWindow(
                properties = frame,
                onCloseRequest = workspace::closeWindow,
                onPreviewKeyEvent = { (!workspace.terminal.focused || !it.reservedForTerminal()) &&
                    (bindings.handle(it, workspace) || shift.handle(it, workspace)) },
                state = windowState,
                title = workspace.active?.title ?: NAME, icon = AppIcon
            ) {
                RefreshWindowFrame(window)
                DisposableEffect(workspace, window) {
                    projects[workspace] = {
                        windowState.isMinimized = false
                        window.toFront()
                        window.requestFocus()
                    }
                    onDispose {
                        projects.remove(workspace)
                        if (tab.trace == null && Appearance.current.rememberBounds && windowState.placement == WindowPlacement.Floating)
                            Appearance.saveBounds(window.bounds)
                    }
                }
                val scrollbars = LocalScrollbarStyle.current
                val style = remember(prefs.uiFont, prefs.uiSize, prefs.uiWeight) {
                    TextStyle(fontFamily = prefs.uiFont.takeUnless { it == "系统字体" }?.let { FontFamily(it) },
                        fontSize = (prefs.uiSize.toIntOrNull() ?: 13).coerceIn(10, 20).sp,
                        fontWeight = FontWeight((prefs.uiWeight.toIntOrNull() ?: 400).coerceIn(100, 900)))
                }
                CompositionLocalProvider(LocalUiStyle provides style, LocalProjectWindows provides projects, LocalScrollbarStyle provides remember(scrollbars) { scrollbars.copy(shape = CircleShape) }) {
                    EditorWindow(workspace, tab.trace)
                }
                if (tab.trace != null) LaunchedEffect(tab.trace) {
                    tab.trace.finish()
                    if (System.getenv("MTE_BENCH_EXIT") == "1" && workspace.active?.dirty != true) windows.remove(tab)
                }
            }
        }
    }
}

private fun KeyEvent.reservedForTerminal() = Appearance.current.terminalPriority ||
    isCtrlPressed && (key == Key.C || key == Key.V || key == Key.Grave || key == Key.F4 || key == Key.W) ||
    key == Key.Insert && (isCtrlPressed || isShiftPressed)
