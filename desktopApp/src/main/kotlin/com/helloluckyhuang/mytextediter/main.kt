package com.helloluckyhuang.mytextediter

import java.awt.Color
import java.awt.EventQueue
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import javax.swing.UIManager
import org.jetbrains.skia.impl.Library
import kotlin.system.exitProcess

internal const val NAME = "MyTextEditer"
internal val icon by lazy {
    BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB).apply {
        createGraphics().run {
            color = Color(0x087562)
            fillRoundRect(1, 1, 30, 30, 7, 7)
            color = Color.WHITE
            for (i in 0..3) fillRect(7, 8 + 5 * i, if (i == 3) 10 else 18, 2)
            dispose()
        }
    }
}

private var windowCount = 0

internal fun closed(editor: Editor) {
    editor.destroy()
    if (--windowCount == 0) exitProcess(0)
}

internal fun newWindow() {
    windowCount++
    Editor().showEditor()
}

// The benchmark sets its clock immediately before invoking the Windows shell verb.
// Both timestamps are from the actual document window, in a fresh process.
internal class StartupTrace private constructor(private val path: Path, private val start: Long) {
    private val entered = System.currentTimeMillis() - start
    private var content = -1L
    private var toolbar = -1L
    private var finished = false

    fun painted(editor: Editor, isToolbar: Boolean) {
        if (finished) return
        val now = System.currentTimeMillis() - start
        if (isToolbar) {
            if (toolbar < 0) toolbar = now
        } else if (content < 0) content = now
        if (content < 0 || toolbar < 0) return
        finished = true
        EventQueue.invokeLater {
            val ready = System.currentTimeMillis() - start
            Files.writeString(path, listOf(ProcessHandle.current().pid(), entered, content, toolbar, ready).joinToString(","))
            if (System.getenv("MTE_BENCH_EXIT") == "1") editor.closeAfterBenchmark()
        }
    }

    companion object {
        fun fromEnvironment(): StartupTrace? {
            val clock = System.getenv("MTE_BENCH_START")?.toLongOrNull() ?: return null
            val output = System.getenv("MTE_BENCH_RESULT") ?: return null
            return StartupTrace(Path.of(output), clock)
        }
    }
}

fun main(args: Array<String>) {
    val trace = StartupTrace.fromEnvironment()
    val input = args.firstOrNull()?.let { name ->
        CompletableFuture.supplyAsync { readDocument(Path.of(name), 0) }
    }
    // Load the toolbar's native drawing library concurrently with Swing window creation.
    CompletableFuture.runAsync { Library.staticLoad() }
    EventQueue.invokeLater {
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        windowCount++
        val editor = Editor(trace)
        if (input == null) editor.showEditor()
        else input.whenComplete { loaded, error ->
            EventQueue.invokeLater { editor.openInitial(loaded, error) }
        }
    }
}
