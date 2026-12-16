package com.helloluckyhuang.mytextediter

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.skia.impl.Library

internal const val NAME = "MyTextEditer"

private object Logo : Painter() {
    override val intrinsicSize = Size(32f, 32f)
    override fun DrawScope.onDraw() {
        val s = size.minDimension / 32f
        drawRoundRect(Color(0xFF006955), cornerRadius = CornerRadius(6 * s))
        repeat(4) {
            drawRect(Color.White, Offset(7*s, (7 + 5*it)*s), Size((if (it == 3) 11 else 18)*s, 2*s))
        }
    }
}

// The shell starts the clock before launching the process. Both paints are part
// of the actual Compose window. Finish on the next UI frame after both draws.
internal class StartupTrace private constructor(private val path: Path, private val start: Long) {
    private val entered = System.currentTimeMillis() - start
    private var content = -1L
    private var toolbar = -1L
    private val firstDraw = CompletableDeferred<Unit>()

    fun painted(tools: Boolean) {
        val elapsed = System.currentTimeMillis() - start
        if (tools) {
            if (toolbar < 0) toolbar = elapsed
        } else if (content < 0) content = elapsed
        if (content >= 0 && toolbar >= 0 && !firstDraw.isCompleted) firstDraw.complete(Unit)
    }

    suspend fun finish() {
        firstDraw.await()
        withFrameNanos {}
        val ready = System.currentTimeMillis() - start
        Files.writeString(path, listOf(ProcessHandle.current().pid(), entered, content, toolbar, ready).joinToString(","))
    }

    companion object {
        fun fromEnvironment(): StartupTrace? {
            val clock = System.getenv("MTE_BENCH_START")?.toLongOrNull() ?: return null
            val output = System.getenv("MTE_BENCH_RESULT") ?: return null
            return StartupTrace(Path.of(output), clock)
        }
    }
}

private class Tab(val initial: Loaded, val trace: StartupTrace? = null)

fun main(args: Array<String>) {
    val trace = StartupTrace.fromEnvironment()
    val read = java.util.concurrent.CompletableFuture.supplyAsync {
        // Read persisted display settings alongside native library startup.
        Appearance.current
        try { loadDocument(args.firstOrNull()?.let { Path.of(it) }) }
        catch (e: Exception) { loadDocument(null).copy(error = e.message ?: "无法打开文件") }
    }
    Library.staticLoad()
    application {
        val windows = remember { mutableStateListOf(Tab(read.join(), trace)) }
        if (windows.isEmpty()) exitApplication()
        for (tab in windows) key(tab) {
            val scope = rememberCoroutineScope()
            val editor = remember {
                Editor(scope, tab.initial, { windows.add(Tab(loadDocument(null))) }, { windows.remove(tab) })
            }
            DisposableEffect(editor) { onDispose { editor.dispose() } }
            Window(
                onCloseRequest = editor::close,
                state = rememberWindowState(width = 1060.dp, height = 720.dp, position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center)),
                title = editor.title, icon = Logo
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
