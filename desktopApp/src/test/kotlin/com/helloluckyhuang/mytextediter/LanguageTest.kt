package com.helloluckyhuang.mytextediter

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.Position
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.JTextArea
import javax.swing.SwingUtilities.invokeAndWait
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

    @Test fun highlighterPaintsWithoutEditing() {
        invokeAndWait {
            val field = JTextArea("def sample():\n\treturn \"中文\" # TODO")
            val doc = field.document
            val original = field.text
            field.setSize(600, 130)
            field.setUI(SyntaxUI(Syntax("python", listOf("TODO"))))
            field.font = editorFont(18)
            val image = BufferedImage(600, 130, BufferedImage.TYPE_INT_RGB)
            fun paint(): Set<Int> {
                val g = image.createGraphics()
                field.paint(g)
                g.dispose()
                return image.getRGB(0, 0, image.width, image.height, null, 0, image.width).toSet()
            }
            val pixels = paint()
            assertTrue(Syntax.KEYWORD.rgb in pixels)
            assertTrue(Syntax.MATCH.rgb in pixels)
            assertSame(doc, field.document)
            assertEquals(original, field.text)
            field.replaceRange("pass", original.indexOf("TODO"), original.length)
            assertFalse(Syntax.MATCH.rgb in paint())
            field.select(1, field.document.length - 2)
            val marker = field.highlighter.addHighlight(0, 1, javax.swing.text.DefaultHighlighter.DefaultPainter)
            val selection = field.selectedText
            (field.ui as SyntaxUI).updateSyntax(Syntax("python", listOf("sample")))
            assertEquals(selection, field.selectedText)
            assertTrue(field.highlighter.highlights.any { it === marker })
            paint()
        }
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
        invokeAndWait {
            val field = JTextArea(old)
            assertEquals(4, field.offsetAt(Position(0, 50)))
            assertEquals(old.length, field.offsetAt(Position(400, 50)))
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
