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
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal enum class Shell(val label: String, val args: List<String>) {
    PowerShell("PowerShell", listOf("WindowsPowerShell\\v1.0\\powershell.exe", "-NoLogo")),
    Cmd("CMD", listOf("cmd.exe", "/d"))
}

internal class Screen(val lines: List<TerminalLine>, val x: Int, val y: Int, val history: Int, val back: Int)

internal class TerminalSession(val id: Int, val shell: Shell, val directory: Path) : TerminalDisplay, TerminalOutputStream {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val redraw = Channel<Unit>(Channel.CONFLATED)
    private val input = Channel<ByteArray>(Channel.UNLIMITED)
    private val sizes = Channel<TermSize>(Channel.CONFLATED)
    private val styles = StyleState().apply {
        setDefaultStyle(TextStyle(TerminalColor.WHITE, TerminalColor.BLACK))
        reset()
    }
    private val buffer = TerminalTextBuffer(80, 24, styles, 5000)
    private val terminal = JediTerminal(this, buffer, styles)
    @Volatile private var displayed = false
    @Volatile private var cursorShown = true
    @Volatile private var bracketed = false
    @Volatile private var back = 0
    @Volatile private var caption = shell.label
    @Volatile private var process: PtyProcess? = null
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
            for (event in redraw) {
                delay(16)
                if (!displayed) continue
                buffer.lock()
                val frame = try {
                    val history = buffer.historyLinesCount
                    val offset = back.coerceIn(0, history)
                    Screen(List(buffer.height) { buffer.getLine(it - offset).copy() },
                        terminal.cursorX - 1, if (cursorShown) terminal.cursorY - 1 + offset else -1, history, offset)
                } finally { buffer.unlock() }
                screen = frame
            }
        }
        scope.launch {
            try {
                val size = sizes.receive()
                val folder = if (Files.isDirectory(directory)) directory else directory.parent
                require(folder != null && Files.isDirectory(folder)) { "终端工作目录不存在" }
                val exe = Path.of(System.getenv("SystemRoot"), "System32", shell.args.first())
                val pty = PtyProcessBuilder().setCommand((listOf(exe.toString()) + shell.args.drop(1)).toTypedArray())
                    .setDirectory(folder.toString()).setEnvironment(System.getenv() + ("TERM" to "xterm-256color"))
                    .setUseWinConPty(true).setInitialColumns(size.columns).setInitialRows(size.rows).start()
                process = pty
                ensureActive()
                val tty = object : ProcessTtyConnector(pty, Charsets.UTF_8) {
                    override fun getName() = shell.label
                }
                terminal.resize(size, RequestOrigin.User)
                status = ""
                val writer = scope.launch {
                    try { for (bytes in input) tty.write(bytes) }
                    catch (e: java.io.IOException) { if (pty.isAlive) status = e.message.orEmpty() }
                }
                val resize = scope.launch {
                    for (next in sizes) {
                        try {
                            terminal.resize(next, RequestOrigin.User)
                            pty.winSize = WinSize(next.columns, next.rows)
                            redraw.trySend(Unit)
                        } catch (e: Exception) { if (pty.isAlive) status = e.message.orEmpty() }
                    }
                }
                try {
                    val stream = TtyBasedArrayDataStream(tty) { redraw.trySend(Unit) }
                    val emulator = JediEmulator(stream, terminal)
                    while (isActive && emulator.hasNext()) emulator.next()
                    status = "已退出 · " + pty.waitFor()
                } finally { writer.cancel(); resize.cancel() }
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
    fun resize(columns: Int, rows: Int) { sizes.trySend(TermSize(columns, rows)) }
    fun scroll(lines: Int) = scrollTo(back + lines)
    fun scrollTo(offset: Int) {
        back = offset.coerceIn(0, screen.history)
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
        if (userInput && back != 0) scroll(-back)
        if (!ended) input.trySend(response)
    }
    fun close() {
        scope.cancel()
        process?.let { p -> if (p.isAlive) Thread.ofPlatform().start { p.destroy() } }
    }

    override fun setCursor(x: Int, y: Int) { redraw.trySend(Unit) }
    override fun setCursorVisible(visible: Boolean) { cursorShown = visible; redraw.trySend(Unit) }
    override fun setBracketedPasteMode(enabled: Boolean) { bracketed = enabled }
    override fun useAlternateScreenBuffer(enabled: Boolean) { back = 0 }
    override fun getWindowTitle() = caption
    override fun setWindowTitle(windowTitle: String) { caption = windowTitle }
    override fun getSelection(): TerminalSelection? = null
    override fun ambiguousCharsAreDoubleWidth() = false
    override fun setCursorShape(cursorShape: CursorShape?) = Unit
    override fun scrollArea(top: Int, size: Int, dy: Int) = Unit
    override fun terminalMouseModeSet(mode: MouseMode) = Unit
    override fun setMouseFormat(format: MouseFormat) = Unit
    override fun beep() = Unit
}
