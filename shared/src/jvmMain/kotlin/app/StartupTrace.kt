package com.helloluckyhuang.mytextediter.app

import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CompletableDeferred
import java.nio.file.Files
import java.nio.file.Path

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
