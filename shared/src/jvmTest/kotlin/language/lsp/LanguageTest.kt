package com.helloluckyhuang.mytextediter.language.lsp

import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.text.TextFile
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.Position
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

class LanguageTest {
    @Test fun lexerRespectsCommentsAndOverrides() {
        val syntax = Syntax(languageOf(Path.of("build.gradle.KTS")), listOf("FIX", "FIXME"))
        val line = "val label = \"class\" /* FIXME"
        val first = syntax.line(line)
        assertEquals(listOf(Syntax.KEYWORD, Syntax.STRING, Syntax.COMMENT, Syntax.MATCH), first.spans.map { it.color })
        assertEquals("FIXME", line.substring(first.spans.last().start))
        val second = syntax.line("fun */ return 42", first.continuation)
        assertNull(second.continuation)
        assertEquals(listOf(Syntax.COMMENT, Syntax.KEYWORD, Syntax.NUMBER), second.spans.map { it.color })
        assertEquals(Syntax.ERROR, Syntax("log").line("ERROR").spans.single().color)
        assertEquals(Syntax.KEYWORD, Syntax("sql").line("SELECT").spans.single().color)
        assertTrue(Syntax("plaintext").line("class 123").spans.isEmpty())
        val marks = Syntax("plaintext", listOf("中文", "a.b")).line("中文 a.b axb 中文")
        assertEquals(listOf(0, 3, 11), marks.spans.map { it.start })
    }

    @Test fun unicodeIncrementalEditsAndOffsets() {
        val old = "# 😀\nx = '😂'\nprint(x)"
        val value = "# 😀\nx = '😊'\nprint(x)"
        val diff = incrementalChange(old, value)
        assertEquals(Position(1, 5), diff.range.start)
        assertEquals(Position(1, 7), diff.range.end)
        assertEquals("😊", diff.text)
        val changed = incrementalChange(old, "abc")
        assertEquals(old.positionAt(old.length), changed.range.end)
        assertEquals(Position(0, 4), old.positionAt(4))
        val file = TextFile.empty().replace(0, 0, old.replace("\n", "\r\n"))
        val snap = LanguageSnapshot(file)
        assertEquals(old, snap.text)
        assertEquals(6L, snap.byteAt(Position(0, 50)))
        assertEquals(8L, snap.byteAt(Position(1, 0)))
        assertEquals(file.size, snap.byteAt(Position(400, 50)))
        for (i in 0..old.length) {
            if (i == old.length || !old[i].isLowSurrogate()) assertEquals(i, snap.index(snap.byteAt(i)))
        }
    }

    @Test fun serverConfigNeverLaunchesRelativePaths() {
        assertFailsWith<IllegalArgumentException> { LanguageServers.parse("""{"python":["local.exe"]}""") }
        assertEquals(emptyList(), LanguageServers.parse("""{"python":[]}""")["python"])
        assertEquals(listOf("kotlin"), LanguageServers.parse("""{"kotlin":[]}""").keys.toList())
    }

    @Test fun pythonServerIntegration() {
        org.junit.Assume.assumeTrue(System.getenv("MTE_TEST_PYLSP") == "1")
        val dir = Files.createTempDirectory("mte-lsp")
        val path = dir.resolve("example.py")
        val initial = "def square(number):\n    return number * number\n\nsquare(3)\n"
        Files.writeString(path, initial)
        val responses = LinkedBlockingQueue<Any>()
        val diagnostics = LinkedBlockingQueue<Pair<Int, List<Diagnostic>>>()
        val events = object : LspEvents {
            override fun connected() { responses.add("ready") }
            override fun error(reason: String, fatal: Boolean) { responses.add(reason) }
            override fun diagnostics(version: Int, items: List<Diagnostic>) { diagnostics.add(version to items) }
        }
        val session = LspSession(path, "python", events)
        fun response(): Any = responses.poll(95, TimeUnit.SECONDS) ?: fail("Python LSP timeout")
        try {
            session.start(initial, 1)
            assertEquals("ready", response())
            session.request(Feature.DEFINITION, Position(3, 2)) { responses.add(it) }
            val target = assertIs<Answer.Target>(response())
            assertTrue(sameDocument(target.uri, path))
            assertEquals(Position(0, 4), target.start)
            session.request(Feature.HOVER, Position(3, 2)) { responses.add(it) }
            assertTrue(assertIs<Answer.Help>(response()).text.contains("square"))
            session.sync(initial + "squ", 2)
            session.request(Feature.COMPLETE, Position(4, 3)) { responses.add(it) }
            assertTrue(assertIs<Answer.Choices>(response()).items.any { it.label.startsWith("square") })
            session.sync(initial + "if :\n", 3)
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (System.nanoTime() < until) {
                val (revision, items) = diagnostics.poll(1, TimeUnit.SECONDS) ?: continue
                if (revision == 3 && items.any { it.range.start.line == 4 }) return
            }
            fail("No live syntax diagnostic from pylsp")
        } finally {
            session.close()
            Files.deleteIfExists(path)
            Files.deleteIfExists(dir)
        }
    }
}
