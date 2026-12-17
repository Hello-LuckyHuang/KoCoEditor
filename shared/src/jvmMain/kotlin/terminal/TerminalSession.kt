package com.helloluckyhuang.mytextediter.terminal

import androidx.compose.runtime.*
import com.jediterm.core.util.TermSize
import com.jediterm.terminal.*
import com.jediterm.terminal.emulator.JediEmulator
import com.jediterm.terminal.emulator.mouse.MouseFormat
import com.jediterm.terminal.emulator.mouse.MouseMode
import com.jediterm.terminal.model.*
import com.pty4j.PtyProcess
import com.pty4j.PtyProcessBuilder
import com.pty4j.WinSize
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select

internal enum class Shell(val label: String) {
    PowerShell("PowerShell"), Cmd("CMD"), GitBash("Git Bash");

    fun command(): Array<String> {
        val system = Path.of(System.getenv("SystemRoot"), "System32")
        return when (this) {
            PowerShell -> arrayOf(system.resolve("WindowsPowerShell\\v1.0\\powershell.exe").toString(), "-NoLogo")
            Cmd -> arrayOf(system.resolve("cmd.exe").toString(), "/d")
            GitBash -> arrayOf((gitBashPath() ?: error("未找到 Git Bash，请安装 Git for Windows 并将 Git 加入 PATH")).toString(),
                "--login", "-i")
        }
    }
}

// Use the Git for Windows console executable, never git-bash.exe (which opens mintty)
// or a standalone bash.exe from WSL. Lookup runs only when opening Git Bash.
internal fun gitBashPath(): Path? {
    val roots = sequence {
        for (entry in System.getenv("PATH").orEmpty().split(';')) {
            val dir = runCatching { Path.of(entry.trim().trim('"')) }.getOrNull() ?: continue
            if (!dir.isAbsolute || !Files.isRegularFile(dir.resolve("git.exe"))) continue
            val parent = dir.parent ?: continue
            yield(parent)
            parent.parent?.let { yield(it) }
        }
        System.getenv("ProgramFiles")?.let { yield(Path.of(it, "Git")) }
        System.getenv("ProgramFiles(x86)")?.let { yield(Path.of(it, "Git")) }
        System.getenv("LOCALAPPDATA")?.let { yield(Path.of(it, "Programs", "Git")) }
    }
    return roots.distinct().firstOrNull {
        Files.isRegularFile(it.resolve("bin/bash.exe")) && Files.isRegularFile(it.resolve("cmd/git.exe"))
    }?.resolve("bin/bash.exe")
}

internal class Screen(val lines: List<TerminalLine>, val x: Int, val y: Int, val history: Int, val back: Int)

internal class TerminalSession(val id: Int, val shell: Shell, val directory: Path,
    val project: Path? = null, private val profile: TerminalProfile = TerminalProfile(shell),
    val restored: List<String>? = null, val label: String = profile.label
) : TerminalDisplay, TerminalOutputStream, com.helloluckyhuang.mytextediter.workspace.DockTab {
    val name get() = "$label $id" + if (restored != null) " · 上次输出" else ""
    val running get() = process?.isAlive == true
    var programCursor by mutableStateOf<CursorShape?>(null)
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val redraw = Channel<Unit>(Channel.CONFLATED)
    private val input = Channel<ByteArray>(Channel.UNLIMITED)
    private val sizes = Channel<TermSize>(Channel.CONFLATED)
    private val styles = StyleState().apply {
        setDefaultStyle(TextStyle(TerminalColor.WHITE, TerminalColor.BLACK))
        reset()
    }
    private val buffer = TerminalTextBuffer(80, 24, styles, 5000)
    @Volatile private var displayed = false
    @Volatile private var cursorShown = true
    @Volatile private var bracketed = false
    private val back = AtomicInteger()
    @Volatile private var caption = label
    @Volatile private var process: PtyProcess? = null
    private val terminal = JediTerminal(this, buffer, styles)
    var screen by mutableStateOf(Screen(emptyList(), 0, -1, 0, 0))
        private set
    var status by mutableStateOf("正在启动…")
        private set
    var ended by mutableStateOf(false)
        private set

    init {
        terminal.setTerminalOutput(this)
        buffer.addModelListener { redraw.trySend(Unit) }
        scope.launch {
            var columns = 0
            var wrapped = emptyList<TerminalLine>()
            for (event in redraw) {
                delay(16)
                if (!displayed) continue
                if (restored != null) {
                    val size = restoredSize
                    if (columns != size.columns) {
                        columns = size.columns
                        wrapped = wrapOutput(restored, columns)
                    }
                    val count = minOf(wrapped.size, size.rows)
                    val history = wrapped.size - count
                    val offset = back.updateAndGet { it.coerceIn(0, history) }
                    screen = Screen(wrapped.subList(history - offset, wrapped.size - offset), 0, -1, history, offset)
                    continue
                }
                buffer.lock()
                val frame = try {
                    val history = buffer.historyLinesCount
                    val offset = back.updateAndGet { it.coerceIn(0, history) }
                    Screen(List(buffer.height) { buffer.getLine(it - offset).copy() },
                        terminal.cursorX - 1, if (cursorShown) terminal.cursorY - 1 + offset else -1, history, offset)
                } finally { buffer.unlock() }
                screen = frame
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (restored != null) {
                    status = "上次输出 · 只读"
                    return@launch
                }
                val size = sizes.receive()
                val folder = if (Files.isRegularFile(directory)) directory.toAbsolutePath().parent else directory
                require(folder != null && Files.isDirectory(folder)) { "终端工作目录不存在" }
                val environment = System.getenv().toMutableMap()
                environment["TERM"] = "xterm-256color"
                if (shell == Shell.GitBash) {
                    environment["CHERE_INVOKING"] = "1"
                    environment["MSYSTEM"] = "MINGW64"
                }
                val pty = PtyProcessBuilder().setCommand(profile.command?.toTypedArray() ?: shell.command())
                    .setDirectory(folder.toString()).setEnvironment(environment)
                    .setUseWinConPty(true).setInitialColumns(size.columns).setInitialRows(size.rows).start()
                process = pty
                ensureActive()
                val tty = object : ProcessTtyConnector(pty, Charsets.UTF_8) {
                    override fun getName() = label
                }
                terminal.resize(size, RequestOrigin.User)
                status = ""
                // Serialize writes with ConPTY resizing. A dock change must finish before
                // the next keystroke, even if the user keeps typing during the move.
                val writer = scope.launch {
                    var applied = size
                    while (isActive) {
                        select<Unit> {
                            sizes.onReceive { next ->
                                if (next != applied) {
                                    try {
                                        terminal.resize(next, RequestOrigin.User)
                                        pty.winSize = WinSize(next.columns, next.rows)
                                        applied = next
                                        redraw.trySend(Unit)
                                    } catch (e: Exception) { if (pty.isAlive) status = e.message.orEmpty() }
                                }
                            }
                            input.onReceive { bytes ->
                                try { tty.write(bytes) }
                                catch (e: java.io.IOException) { if (pty.isAlive) status = e.message.orEmpty() }
                            }
                        }
                    }
                }
                try {
                    val stream = TtyBasedArrayDataStream(tty) { redraw.trySend(Unit) }
                    val emulator = JediEmulator(stream, terminal)
                    while (isActive && emulator.hasNext()) emulator.next()
                    status = "已退出 · " + pty.waitFor()
                } finally { writer.cancel() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "终端连接失败" }
            catch (e: LinkageError) { status = e.message ?: "终端原生组件加载失败" }
            finally {
                ended = true
                cursorShown = false
                redraw.trySend(Unit)
                input.close()
                process?.let { if (it.isAlive) it.destroy() }
            }
        }
    }

    fun display(enabled: Boolean) {
        displayed = enabled
        if (enabled) redraw.trySend(Unit)
    }
    fun clearHistory() {
        scope.launch {
            buffer.clearHistory()
            scrollTo(0)
        }
    }
    @Volatile private var restoredSize = TermSize(80, 24)
    fun resize(columns: Int, rows: Int) {
        if (restored == null) sizes.trySend(TermSize(columns, rows))
        else {
            restoredSize = TermSize(columns, rows)
            redraw.trySend(Unit)
        }
    }

    fun recentOutput(): List<String> {
        restored?.let { return it }
        buffer.lock()
        return try {
            ((-buffer.historyLinesCount).coerceAtLeast(buffer.height - 300) until buffer.height)
                .map { row ->
                    buildString {
                        for (entry in buffer.getLine(row).entries) {
                            if (entry.isNul || entry.style.hasOption(TextStyle.Option.HIDDEN)) append(" ".repeat(entry.length))
                            else append(entry.text.toString().replace('\u0000', ' '))
                        }
                    }.trimEnd().take(600)
                }.dropLastWhile { it.isBlank() }
        } finally { buffer.unlock() }
    }
    fun scroll(lines: Int) {
        back.updateAndGet { (it + lines).coerceIn(0, screen.history) }
        redraw.trySend(Unit)
    }
    fun scrollTo(offset: Int) {
        back.set(offset.coerceIn(0, screen.history))
        redraw.trySend(Unit)
    }
    fun paste(text: String) {
        val data = text.replace("\r\n", "\n").replace('\r', '\n')
        write(if (bracketed) "\u001B[200~" + data.replace("\u001B", "") + "\u001B[201~"
            else data.replace('\n', '\r'))
    }
    fun write(text: String) = sendString(text, true)
    override fun sendString(string: String, userInput: Boolean) = sendBytes(string.toByteArray(), userInput)
    override fun sendBytes(response: ByteArray, userInput: Boolean) {
        if (userInput && back.getAndSet(0) != 0) redraw.trySend(Unit)
        if (!ended) input.trySend(response)
    }
    fun close() {
        scope.cancel()
        process?.let { p -> if (p.isAlive) Thread.ofPlatform().start { p.destroy() } }
    }

    override fun setCursor(x: Int, y: Int) { redraw.trySend(Unit) }
    override fun setCursorVisible(visible: Boolean) { cursorShown = visible; redraw.trySend(Unit) }
    override fun setBracketedPasteMode(enabled: Boolean) { bracketed = enabled }
    override fun useAlternateScreenBuffer(enabled: Boolean) { back.set(0) }
    override fun getWindowTitle() = caption
    override fun setWindowTitle(windowTitle: String) { caption = windowTitle }
    override fun getSelection(): TerminalSelection? = null
    override fun ambiguousCharsAreDoubleWidth() = false
    override fun setCursorShape(cursorShape: CursorShape?) { this.programCursor = cursorShape }
    override fun scrollArea(top: Int, size: Int, dy: Int) {
        // JediTerm moves rows into history only for upward scrolls starting at row 1.
        // Count rows even when the history ring is full and its size no longer grows.
        if (top == 1 && dy < 0 && back.get() > 0) {
            back.updateAndGet { if (it == 0) 0 else it - dy }
        }
    }
    override fun terminalMouseModeSet(mode: MouseMode) = Unit
    override fun setMouseFormat(format: MouseFormat) = Unit
    override fun beep() = Unit
}

private fun wrapOutput(lines: List<String>, columns: Int): List<TerminalLine> = buildList {
    for (line in lines) {
        var start = 0
        do {
            var end = minOf(start + columns.coerceAtLeast(2), line.length)
            // Keep UTF-16 pairs and JediTerm's double-width cells together.
            if (end < line.length && (line[end].isLowSurrogate() ||
                    line[end] == com.jediterm.terminal.util.CharUtils.DWC)) end--
            val part = line.substring(start, end)
            add(TerminalLine(TerminalLine.TextEntry(TextStyle(), CharBuffer(part.toCharArray(), 0, part.length)))
                .apply { isWrapped = end < line.length })
            start = end
        } while (start < line.length)
    }
}
