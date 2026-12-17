package com.helloluckyhuang.mytextediter.terminal

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import kotlin.math.roundToInt
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.helloluckyhuang.mytextediter.ui.*
import com.jediterm.terminal.TextStyle
import com.jediterm.terminal.model.CharBuffer
import com.jediterm.terminal.model.TerminalLine
import com.helloluckyhuang.mytextediter.workspace.*
import com.helloluckyhuang.mytextediter.app.loadDocument
import com.helloluckyhuang.mytextediter.editor.LineMetrics
import com.helloluckyhuang.mytextediter.text.Row
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.settings.EditorSettings
import com.helloluckyhuang.mytextediter.app.Prompt
import com.jediterm.terminal.CursorShape

class TerminalSessionTest {
    private fun TerminalSession.lines() = screen.lines.map { it.text.replace("\uE000", "").trimEnd() }

    private suspend fun TerminalSession.await(label: String, ready: TerminalSession.() -> Boolean) {
        val ok = withTimeoutOrNull(12000) {
            while (!ready()) delay(40)
            true
        }
        if (ok == null) fail("$label status=$status ended=$ended history=${screen.history} screen=${lines().takeLast(8)}")
    }

    private fun checkShell(shell: Shell, test: suspend TerminalSession.(Path) -> Unit) {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val dir = Files.createTempDirectory("MTE 终端 ")
        val session = TerminalSession(1, shell, dir)
        try {
            runBlocking {
                session.display(true)
                session.resize(120, 14)
                if (shell == Shell.GitBash) {
                    session.write("echo BASH_READY\r")
                    session.await("git bash prompt") { "BASH_READY" in lines() }
                } else session.await("prompt") { lines().any { it.endsWith(">") } }
                session.test(dir)
            }
        } finally {
            session.close()
            runBlocking { session.await("session shutdown") { ended } }
            Files.deleteIfExists(dir)
        }
    }

    @Test fun terminalPreferencesRoundTrip() {
        val defaults = EditorSettings()
        assertEquals("系统默认", defaults.terminalShell)
        assertEquals(Path.of(System.getProperty("user.home")), terminalDirectory(defaults.terminalDirectory))
        assertEquals("方块", defaults.terminalCursor)
        assertTrue(defaults.terminalBlink && defaults.terminalConfirm && defaults.terminalRestore)
        assertFalse(defaults.terminalPriority || defaults.terminalCopy)
        assertEquals("显示菜单", defaults.terminalRightClick)
        assertEquals("12", defaults.terminalSize)
        assertEquals(Shell.GitBash, terminalProfile("Git Bash").shell)
        assertEquals(Shell.PowerShell, terminalProfile("powershell").shell)
        val home = Path.of(System.getProperty("user.home"))
        val exe = home.resolve("Program Files").resolve("shell.exe")
        assertEquals(listOf(exe.toString(), "-a", "b c"), terminalProfile("\"$exe\" -a \"b c\"").command)
        assertFails { terminalProfile("\"$exe") }
        assertFails { validateTerminalSettings(defaults.change("terminalSize", "33")) }
        assertFails { validateTerminalSettings(defaults.change("terminalWeight", "99")) }
        val changed = defaults.change("terminalShell", "CMD").change("terminalSize", "32")
            .change("terminalWeight", "700").change("terminalRestore", "false")
            .change("terminalFont", "Consolas").change("terminalRightClick", "复制或粘贴")
        validateTerminalSettings(changed)
        val path = Files.createTempFile("terminal", ".properties")
        try {
            runBlocking { Appearance.export(path, changed) }
            assertEquals(changed, Appearance.read(path))
        } finally { Files.deleteIfExists(path) }
    }

    @Test fun restoredOutputIsLocalReadOnlyAndScrollable() {
        val dir = Files.createTempDirectory("terminal-history")
        val history = TerminalHistory(dir)
        val text = List(50) { "命令 $it" }
        val outputs = listOf(TerminalOutput("CMD", text), TerminalOutput("PowerShell", listOf("echo sample")))
        history.save(dir, outputs)
        assertEquals(outputs, history.read(dir))
        assertTrue(history.read(dir.resolve("other")).isEmpty())
        val session = TerminalSession(1, Shell.Cmd, dir, restored = history.read(dir).first().lines)
        try {
            session.display(true)
            session.resize(60, 10)
            runBlocking {
                session.await("restored") { lines() == text.takeLast(10) }
                assertFalse(session.running)
                assertTrue(session.ended)
                session.scrollTo(40)
                session.await("history") { lines() == text.take(10) }
                session.resize(60, 20)
                session.await("resized") { lines() == text.take(20) }
                session.resize(3, 20)
                session.scrollTo(0)
                session.await("reflow") { screen.lines.any { it.isWrapped } && lines().last() == "49" }
            }
        } finally {
            session.close()
            history.save(dir, emptyList())
            Files.deleteIfExists(dir)
        }
    }

    @Test fun customShellAndCloseConfirmation() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ws = Workspace(scope, loadDocument(null), {}, {})
        val dir = Files.createTempDirectory("terminal custom ")
        val profile = terminalProfile("\"" + Shell.Cmd.command().first() + "\" /d")
        val session = TerminalSession(1, profile.shell, dir, profile = profile)
        ws.groups.bottom.add(session)
        try {
            session.display(true)
            session.resize(90, 12)
            runBlocking { session.await("custom cmd") { lines().any { it.endsWith(">") } } }
            session.setCursorShape(CursorShape.STEADY_UNDERLINE)
            assertEquals(CursorShape.STEADY_UNDERLINE, session.programCursor)
            session.setCursorShape(null)
            assertNull(session.programCursor)
            assertTrue(session.recentOutput().any { it.endsWith(">") })
            ws.terminal.kill(session)
            if (Appearance.current.terminalConfirm) {
                assertTrue(session.running)
                val prompt = assertIs<Prompt.Exit>(ws.prompt)
                prompt.next()
            }
            assertTrue(ws.groups.bottom.items.isEmpty())
        } finally {
            ws.dispose()
            scope.cancel()
            session.close()
            runBlocking { session.await("closed") { ended } }
            Files.deleteIfExists(dir)
        }
    }

    @Test fun gitBashInProjectDirectory() {
        org.junit.Assume.assumeTrue(gitBashPath() != null)
        checkShell(Shell.GitBash) { dir ->
            write("pwd -W\r")
            await("bash directory") { lines().any { it.equals(dir.toString().replace('\\', '/'), true) } }
            write("git --version\r")
            await("git on path") { lines().any { it.startsWith("git version ") } }
            write("echo 中文输入_42\r")
            await("bash unicode") { "中文输入_42" in lines() }
            write("exit 0\r")
            await("bash exit") { ended }
            assertEquals("已退出 · 0", status)
        }
    }

    @Test fun cmdDirectoryUnicodeAndExit() = checkShell(Shell.Cmd) { dir ->
        write("echo %CD%\r")
        await("directory") { lines().any { it.equals(dir.toString(), true) } }
        paste("echo 中文测试_123")
        write("\r")
        await("unicode") { "中文测试_123" in lines() }
        write("exit 7\r")
        await("exit") { ended }
        assertEquals("已退出 · 7", status)
    }

    @Test fun powershellPipelineAndInput() = checkShell(Shell.PowerShell) {
        write("1..10 | Measure-Object -Sum | Select-Object -ExpandProperty Sum\r")
        await("pipeline") { "55" in lines() }
        write("Read-Host 'ENTER_HERE'\r")
        await("stdin") { lines().any { it.startsWith("ENTER_HERE:") } }
        write("交互输入42\r")
        await("response") { "交互输入42" in lines() }
    }

    @Test fun interruptAndReuse() = checkShell(Shell.PowerShell) {
        write("Write-Output 'SLEEP'; Start-Sleep 30\r")
        await("start") { "SLEEP" in lines() }
        write(keySequence(Key.C, ctrl = true)!!)
        delay(400)
        write("123+456\r")
        await("interrupt") { "579" in lines() }
    }

    @Test fun resizeHideHistoryAndClear() = checkShell(Shell.Cmd) {
        resize(72, 10)
        await("resize") { screen.lines.size == 10 }
        display(false)
        write("for /L %i in (1,1,200) do @echo ROW-%i\r")
        delay(500)
        display(true)
        await("output") { "ROW-200" in lines() && screen.history > 150 }
        scrollTo(50)
        await("scroll") { screen.back == 50 && "ROW-200" !in lines() }
        write("echo LIVE\r")
        await("follow") { screen.back == 0 && "LIVE" in lines() }
        clearHistory()
        await("clear") { screen.history == 0 }
    }

    @Test fun cmdEditingAndHistory() = checkShell(Shell.Cmd) {
        write("echo AXY\u001b[D\u007fB\r")
        await("edit") { "ABY" in lines() }
        write(keySequence(Key.DirectionUp)!! + "\r")
        await("recall") { lines().count { it == "ABY" } == 2 }
    }

    @Test fun missingDirectoryDoesNotFallBackToParent() = runBlocking {
        val dir = Files.createTempDirectory("MTE-missing")
        val session = TerminalSession(1, Shell.Cmd, dir.resolve("deleted"))
        try {
            session.display(true)
            session.resize(80, 12)
            session.await("invalid path") { ended || status.isEmpty() }
            assertTrue(session.ended)
            assertContains(session.status, "工作目录不存在")
        } finally {
            session.close()
            session.await("closed") { ended }
            Files.deleteIfExists(dir)
        }
        Unit
    }

    @Test fun backgroundOutputKeepsScrollPosition() = checkShell(Shell.PowerShell) {
        write("1..80 | % { 'LINE-' + \$_ }; Start-Sleep 2; 'DONE'; 1..20\r")
        await("first batch") { "LINE-80" in lines() }
        scrollTo(40)
        await("scrolled") { screen.back == 40 }
        val original = lines()
        val history = screen.history
        await("second batch") { screen.history >= history + 20 }
        assertEquals(original, lines())
    }

    @Test fun concurrentSessionsAndMultilinePaste() = checkShell(Shell.Cmd) { dir ->
        val other = TerminalSession(2, Shell.Cmd, dir)
        try {
            other.display(true)
            other.resize(100, 12)
            other.await("prompt") { lines().any { it.endsWith(">") } }
            paste("set MTE_TEST=ONE\r\necho %MTE_TEST%\r\n")
            other.paste("set MTE_TEST=TWO\necho %MTE_TEST%\n")
            await("one") { "ONE" in lines() }
            other.await("two") { "TWO" in lines() }
            assertFalse("TWO" in lines() || "ONE" in other.lines())
            other.close()
            other.await("close") { ended }
            write("echo STILL_RUNNING\r")
            await("surviving session") { "STILL_RUNNING" in lines() }
        } finally {
            other.close()
        }
    }

    @Test fun closeDuringCommandReleasesShell() = checkShell(Shell.PowerShell) {
        write("Write-Output ('SHELL_PID=' + \$PID); Start-Sleep 60\r")
        await("pid") { lines().any { it.startsWith("SHELL_PID=") } }
        val pid = lines().first { it.startsWith("SHELL_PID=") }.substringAfter('=').toLong()
        val shellProcess = ProcessHandle.of(pid).orElseThrow()
        assertTrue(shellProcess.isAlive)
        close()
        await("process termination") { ended && !shellProcess.isAlive }
    }

    @Test fun fileTargetUsesParentAndClsClearsScreen() = checkShell(Shell.Cmd) { dir ->
        val file = Files.createFile(dir.resolve("测试 文件.txt"))
        val tab = TerminalSession(2, Shell.Cmd, file)
        try {
            tab.display(true)
            tab.resize(110, 14)
            tab.await("file prompt") { lines().any { it.endsWith(">") } }
            tab.write("echo %CD%\r")
            tab.await("working directory") { lines().any { it.equals(dir.toString(), true) } }
            tab.write("echo CLEAR_THIS\r")
            tab.await("before cls") { "CLEAR_THIS" in lines() }
            tab.write("cls\r")
            tab.await("cls") { lines().none { it.contains("CLEAR_THIS") } && lines().any { it.endsWith(">") } }
        } finally {
            tab.close()
            tab.await("close file tab") { ended }
            Files.deleteIfExists(file)
        }
    }

    @Test fun keyboardSequences() {
        assertEquals("\u0003", keySequence(Key.C, ctrl = true))
        assertEquals("\u0004", keySequence(Key.D, ctrl = true))
        assertNull(keySequence(Key.V, ctrl = true, alt = true))
        assertEquals("\t", keySequence(Key.Tab))
        assertEquals("\u001b[Z", keySequence(Key.Tab, shift = true))
        assertEquals("\u001b[1;5D", keySequence(Key.DirectionLeft, ctrl = true))
        assertEquals("\u001b[3;5~", keySequence(Key.Delete, ctrl = true))
        assertEquals("\u001bOP", keySequence(Key.F1))
        assertEquals("\u001b[24;2~", keySequence(Key.F12, shift = true))
        assertEquals("\u001b", keySequence(Key.Escape))
    }

    @Test fun copySoftWrapAndWideCharacters() {
        fun row(s: String) = TerminalLine(TerminalLine.TextEntry(TextStyle(), CharBuffer(s.toCharArray(), 0, s.length)))
        val screen = Screen(listOf(row("a中\uE000").apply { isWrapped = true }, row("b   "), row("c")), 0, 0, 0, 0)
        val text = screen.render(Color.Black, Color.White, false).text
        assertEquals("a中\nb   \nc", text)
        assertEquals("a中b\nc", screen.copyText(text, TextRange(text.length, 0)))
        assertEquals("b\nc", screen.copyText(text, TextRange(3, text.length)))
    }

    @Test fun ansiColorAndHighVolume() = checkShell(Shell.PowerShell) {
        write("1..5200; Write-Host -ForegroundColor Red 'COLOR_OK'\r")
        await("bounded output") { "COLOR_OK" in lines() && screen.history == 5000 }
        val frame = screen
        for (dark in listOf(false, true)) {
            val fg = if (dark) Color.White else Color.Black
            val rendered = frame.render(fg, if (dark) Color.Black else Color.White, dark)
            val index = rendered.text.lastIndexOf("COLOR_OK")
            val color = rendered.spanStyles.first { index in it.start until it.end }.item.color
            assertTrue(color.red > color.blue && color.red > color.green, "$color")
        }
        scrollTo(9000)
        await("oldest") { screen.back == 5000 }
        write("100+11\r")
        await("back to live") { screen.back == 0 && "111" in lines() }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test fun promptFitsLastRowAfterChineseOutput() {
        androidx.compose.ui.platform.registerSkikoComposeImplementation()
        val resolver = createFontFamilyResolver()
        for (scale in listOf(1f, 1.25f, 1.5f, 2f)) {
            val measure = TextMeasurer(resolver, LocaleList("zh-CN"), Density(scale), LayoutDirection.Ltr)
            for (font in listOf(11, 13, 16, 22)) {
                val style = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace,
                    fontSize = font.sp, lineHeight = (font + 5).sp)
                val metrics = TerminalMetrics(measure, style)
                val viewport = 298
                val count = metrics.rows(viewport)
                val lines = List(count) { i ->
                    val raw = if (i == count - 1) "PS D:\\> 中\uE000文\uE000abc" else "2023/9/14    地震爬取 - 副本.py"
                    TerminalLine(TerminalLine.TextEntry(TextStyle(), CharBuffer(raw.toCharArray(), 0, raw.length)))
                }
                val screen = Screen(lines, 15, count - 1, 0, 0)
                val rows = measureTerminalRows(screen.render(Color.White, Color.Black, true), measure, style)
                assertEquals(count, rows.size)
                val prompt = rows.last()
                assertTrue(metrics.top(screen.y) + metrics.height <= viewport)
                assertTrue(prompt.layout.size.height <= metrics.height)
                assertEquals(prompt.layout.getCursorRect(13).left, prompt.cursorLeft(lines.last(), screen.x, metrics.cell))
                assertEquals(prompt.layout.getCursorRect(10).left, prompt.cursorLeft(lines.last(), 12, metrics.cell))

                val x = prompt.cursorLeft(lines.last(), screen.x, metrics.cell).roundToInt()
                val y = metrics.top(screen.y)
                val image = ImageBitmap(640, viewport)
                CanvasDrawScope().draw(Density(scale), LayoutDirection.Ltr, Canvas(image), Size(640f, viewport.toFloat())) {
                    drawTerminalRows(rows, metrics)
                    drawTerminalCursor(Color.Green, x, y, 2, metrics.height)
                }
                val pixels = image.toPixelMap()
                assertTrue((y until y + metrics.height).all { pixels[x, it] == Color.Green })
                assertTrue((y until y + metrics.height).any { py -> (0 until x).any { pixels[it, py].red > 0.5f } })
                assertTrue((y + metrics.height until viewport).all { py -> (0..x).all { pixels[it, py].alpha == 0f } })
            }
        }
    }

    @Test fun mixedTabReorderAndDocking() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ws = Workspace(scope, loadDocument(null), {}, {})
        try {
            val main = ws.groups.current
            val bottom = ws.groups.bottom
            ws.newTab()
            val file = assertNotNull(ws.active)
            val doc = file.doc
            doc.resize(800, 400, 32, 16, 8, object : LineMetrics {
                override fun xAt(row: Row, column: Int) = column * 8
                override fun columnAt(row: Row, x: Int) = x / 8
            })
            doc.insert("未保存")
            runBlocking { withTimeout(5000) { while (!file.dirty || doc.loadingEdit || doc.hasPendingCommands) delay(10) } }
            assertTrue(file.dirty)
            ws.dropTab(main, file, bottom, 0)
            assertTrue(ws.terminal.visible)
            assertTrue(main.items.isEmpty())
            assertSame(doc, file.view(bottom))
            ws.terminal.toggle()
            assertFalse(ws.terminal.visible)
            ws.activate(file)
            assertTrue(ws.terminal.visible)
            ws.terminal.open()
            val a = assertNotNull(ws.terminal.current)
            ws.terminal.open()
            val b = assertNotNull(ws.terminal.current)
            ws.dropTab(bottom, b, bottom, 0)
            assertEquals(listOf<DockTab>(b, file, a), bottom.items.toList())
            ws.dropTab(bottom, b, bottom, 3)
            assertEquals(listOf<DockTab>(file, a, b), bottom.items.toList())
            ws.dropTab(bottom, a, main, 0)
            ws.dropTab(bottom, file, main, 1)
            assertSame(doc, ws.active?.doc)
            assertTrue(file.dirty)
            ws.dropTab(bottom, b, main, 1)
            assertEquals(listOf<DockTab>(a, b, file), main.items.toList())
            assertFalse(ws.terminal.visible)
            ws.dropTab(main, a, bottom, 0)
            assertTrue(ws.terminal.visible)
            ws.terminal.kill(a)
            assertFalse(ws.terminal.visible)
            assertSame(b, main.active)
            ws.terminal.kill(b)
            assertSame(file, ws.active)
            ws.divide(main, file, Direction.Right)
            val other = ws.groups.current
            ws.dropTab(main, file, bottom, 0)
            ws.dropTab(other, file, bottom, 0)
            assertEquals(1, bottom.items.size)
            assertSame(file, other.selected)
            ws.closeViews(bottom, listOf(file))
            assertTrue(bottom.items.isEmpty())
            assertSame(file, ws.active)
        } finally {
            ws.dispose()
            scope.cancel()
        }
    }

    @Test fun dockRunningShellWithoutRestart() = checkShell(Shell.Cmd) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ws = Workspace(scope, loadDocument(null), {}, {})
        val main = ws.groups.current
        val bottom = ws.groups.bottom
        try {
            bottom.add(this)
            ws.terminal.select(this)
            write("set MTE_DOCK=SESSION_PRESERVED\r")
            await("set variable") { lines().count { it.endsWith(">") } >= 1 && lines().any { it.contains("MTE_DOCK=") } }
            display(false)
            ws.dropTab(bottom, this, main, 0)
            display(true)
            resize(90, 12)
            write("echo %MTE_DOCK%\r")
            await("moved session") { "SESSION_PRESERVED" in lines() && screen.lines.size == 12 }
            ws.dropTab(main, this, bottom, 0)
            assertSame(this, bottom.active)
            assertTrue(main.items.isEmpty())
            write("echo %MTE_DOCK%\r")
            await("returned session") { lines().count { it == "SESSION_PRESERVED" } == 2 }
        } finally {
            ws.dispose()
            scope.cancel()
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun dragAcrossComposeStrips() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ws = Workspace(scope, loadDocument(null), {}, {})
        val main = ws.groups.current
        val bottom = ws.groups.bottom
        main.bounds = Rect(0f, 0f, 800f, 200f)
        bottom.bounds = Rect(0f, 200f, 800f, 400f)
        ws.newTab()
        val file = assertNotNull(ws.active)
        ws.terminal.open()
        val a = assertNotNull(ws.terminal.current)
        ws.terminal.open()
        val b = assertNotNull(ws.terminal.current)
        val scene = ImageComposeScene(800, 400) {
            EditorSurfaceWithDrag(ws) {
                Column {
                    Box(Modifier.height(200.dp)) { TabStrip(ws, main, null) }
                    if (ws.terminal.visible) Box(Modifier.height(200.dp)) { TabStrip(ws, bottom, null) }
                }
            }
        }
        try {
            var time = 0L
            fun frame() { time += 300_000_000L; scene.render(time).close() }
            fun drag(y: Float, end: Offset) {
                frame()
                frame()
                scene.sendPointerEvent(PointerEventType.Press, Offset(40f, y), buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Move, Offset(70f, y), buttons = PointerButtons(isPrimaryPressed = true))
                scene.sendPointerEvent(PointerEventType.Move, end, buttons = PointerButtons(isPrimaryPressed = true))
                frame()
                scene.sendPointerEvent(PointerEventType.Release, end, button = PointerButton.Primary)
                frame()
            }
            drag(218f, Offset(460f, 218f))
            assertEquals(listOf<DockTab>(b, a), bottom.items.toList())
            drag(218f, Offset(300f, 18f))
            assertSame(b, main.active)
            drag(18f, Offset(5f, 218f))
            assertSame(file, bottom.active)
            assertEquals(listOf<DockTab>(file, a), bottom.items.toList())
            ws.terminal.toggle()
            assertFalse(ws.terminal.visible)
            drag(18f, Offset(240f, 386f))
            assertTrue(ws.terminal.visible)
            assertSame(b, bottom.active)
            assertTrue(main.items.isEmpty())
        } finally {
            scene.close()
            ws.dispose()
            scope.cancel()
        }
    }
}
