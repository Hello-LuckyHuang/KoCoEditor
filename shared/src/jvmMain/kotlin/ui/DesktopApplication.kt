package com.helloluckyhuang.mytextediter.ui

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.app.Loaded
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.app.loadDocument
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.AppIcon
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
        val windows = remember { mutableStateListOf(EditorWindowState(read.join(), trace)) }
        if (windows.isEmpty()) exitApplication()
        for (tab in windows) key(tab) {
            val scope = rememberCoroutineScope()
            val editor = remember {
                Editor(scope, tab.initial, { windows.add(EditorWindowState(loadDocument(null))) }, { windows.remove(tab) })
            }
            DisposableEffect(editor) { onDispose { editor.dispose() } }
            Window(
                onCloseRequest = editor::close,
                state = rememberWindowState(width = 1060.dp, height = 720.dp, position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center)),
                title = editor.title, icon = AppIcon
            ) {
                EditorWindow(editor, tab.trace)
                if (tab.trace != null) LaunchedEffect(tab.trace) {
                    tab.trace.finish()
                    if (System.getenv("MTE_BENCH_EXIT") == "1" && !editor.dirty) windows.remove(tab)
                }
            }
        }
    }
}
