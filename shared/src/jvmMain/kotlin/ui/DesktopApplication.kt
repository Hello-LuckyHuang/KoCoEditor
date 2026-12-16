package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.Loaded
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.app.loadDocument
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.AppIcon
import com.helloluckyhuang.mytextediter.workspace.Workspace
import org.jetbrains.skia.impl.Library
import java.nio.file.Path

private class EditorWindowState(val initial: Loaded, val trace: StartupTrace? = null)

fun launchEditor(args: Array<String>) {
    val trace = StartupTrace.fromEnvironment()
    val read = java.util.concurrent.CompletableFuture.supplyAsync {
        // Read persisted display settings alongside native library startup.
        Appearance.current
        try { loadDocument(args.firstOrNull()?.let { Path.of(it) }) }
        catch (e: Exception) { loadDocument(null).copy(error = e.message ?: "无法打开文件") }
    }
    Library.staticLoad()
    application {
        val projects = remember { mutableStateMapOf<Workspace, () -> Unit>() }
        val windows = remember { mutableStateListOf(EditorWindowState(read.join(), trace)) }
        if (windows.isEmpty()) exitApplication()
        for (tab in windows) key(tab) {
            val scope = rememberCoroutineScope()
            val workspace = remember {
                Workspace(scope, tab.initial, { windows.add(EditorWindowState(loadDocument(null))) }, { windows.remove(tab) })
            }
            DisposableEffect(workspace) { onDispose { workspace.dispose() } }
            val windowState = rememberWindowState(width = 1060.dp, height = 720.dp, position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center))
            val shift = remember(workspace) { DoubleShift() }
            Window(
                onCloseRequest = workspace::closeWindow,
                onPreviewKeyEvent = { shift.handle(it, workspace) },
                state = windowState,
                title = workspace.active?.title ?: NAME, icon = AppIcon
            ) {
                DisposableEffect(workspace, window) {
                    projects[workspace] = {
                        windowState.isMinimized = false
                        window.toFront()
                        window.requestFocus()
                    }
                    onDispose { projects.remove(workspace) }
                }
                val scrollbars = LocalScrollbarStyle.current
                CompositionLocalProvider(LocalProjectWindows provides projects, LocalScrollbarStyle provides remember(scrollbars) { scrollbars.copy(shape = CircleShape) }) {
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
