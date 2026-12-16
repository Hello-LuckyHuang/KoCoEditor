package com.helloluckyhuang.mytextediter.editor

import androidx.compose.ui.input.key.Key
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.ui.editor.SkiaLines
import kotlinx.coroutines.*
import org.jetbrains.skia.Surface
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.measureNanoTime
import kotlin.test.*

class DocumentTest {
    private suspend fun DocumentState.settle(): List<Long> {
        val samples = mutableListOf(offset)
        withTimeout(10000) {
            while (scrolling) {
                tick(12.0)
                samples.add(offset)
                delay(2)
            }
        }
        samples.add(offset)
        return samples
    }

    @Test fun oneControlEditsEmptyAndUnicodeDocuments() = runBlocking {
        val empty = TextFile.empty()
        val lines = SkiaLines(16f, 1f, Syntax("plaintext"))
        val doc = DocumentState(this, empty, empty.page(0), {}, {})
        try {
            doc.resize(800, 400, 80, lines.lineHeight, lines.cell, lines)
            doc.insert("A😀中\tZ\n")
            doc.settle()
            val row = doc.page.rows.first()
            for (col in listOf(0, 1, 3, 4, 5, 6)) {
                val x = lines.xAt(row, col)
                assertEquals(col, lines.columnAt(row, x), "column $col at x=$x")
            }
            doc.place(80 + lines.xAt(row, 1), 5, false, 1)
            doc.navigate(Key.DirectionRight, true, false)
            assertEquals(4L, doc.end - doc.start)
            doc.insert("输入")
            doc.navigate(Key.MoveEnd, false, true)
            doc.insert("第二行")
            doc.settle()
            assertEquals("A输入中\tZ\r\n第二行", doc.file.selectedText(0, doc.file.size))
            doc.undo()
            doc.redo()
            doc.selectAll()
            doc.insert("新文档")
            doc.settle()
            assertEquals("新文档", doc.file.selectedText(0, doc.file.size))
            doc.erase(true)
            doc.settle()
            assertEquals("新文", doc.file.selectedText(0, doc.file.size))
        } finally { doc.stop(); lines.close() }
    }

    @Test fun thumbMapsToLastScrollableRow() = runBlocking {
        val file = TextFile.empty().replace(0, 0, List(30) { "abcd" }.joinToString("\n"))
        val lines = SkiaLines(16f, 1f, Syntax("plaintext"))
        val doc = DocumentState(this, file, file.page(0), {}, {})
        try {
            doc.resize(800, lines.lineHeight * 20, 80, lines.lineHeight, lines.cell, lines)
            doc.drag(0.5, false)
            doc.settle()
            assertEquals(5, doc.top)
            assertEquals(0.5, doc.fraction)
            doc.scroll(5.0)
            doc.settle()
            assertEquals(10, doc.top)
            assertEquals(1.0, doc.fraction)
        } finally { doc.stop(); lines.close() }
    }

    @Test fun directInputAndMultiLocationSave() = runBlocking {
        val path = Files.createTempFile("mte-input", ".txt")
        val line = "A😀中XYZ\r\n"
        val raw = "\uFEFF" + line.repeat(60000)
        Files.writeString(path, raw)
        val file = TextFile.open(path)
        val lines = SkiaLines(16f, 1f, Syntax("plaintext"))
        var dirty = false
        var status = ""
        val doc = DocumentState(this, file, file.page(0), { status = it }, { dirty = it })
        try {
            doc.resize(900, 540, 80, lines.lineHeight, lines.cell, lines)
            doc.place(80 + lines.xAt(doc.page.rows.first(), 1), 5, false, 1)
            assertEquals(4L, doc.caret)
            assertFalse("已选" in status)
            doc.navigate(Key.DirectionRight, true, false)
            assertTrue("已选 4 B" in status)
            doc.navigate(Key.DirectionLeft, false, false)
            doc.erase(false)
            doc.undo()
            doc.settle()
            assertFalse(dirty)
            doc.redo()
            doc.insert("输入")
            doc.navigate(Key.MoveEnd, false, false)
            doc.erase(false)
            doc.insert("\n")
            doc.navigate(Key.MoveEnd, false, true)
            for (c in "1234567890") doc.insert(c.toString())
            doc.erase(true)
            doc.navigate(Key.MoveHome, true, false)
            doc.insert("尾")
            doc.settle()
            assertTrue(dirty)
            assertEquals(doc.file.size, doc.caret)
            val middle = 3 + "A输入中XYZ\r\n".toByteArray().size + 30000L * line.toByteArray().size
            doc.select(middle, middle + 1)
            doc.insert("中部")
            doc.enqueue { doc.file.save(path) }
            doc.settle()
            val expected = "\uFEFFA输入中XYZ\r\n" + line.repeat(30000) + "中部" + line.drop(1) + line.repeat(29998) + "尾"
            assertEquals(expected, Files.readString(path))
        } finally { doc.stop(); lines.close(); Files.deleteIfExists(path) }
    }

    @Test fun wheelAndDragAreContinuous() = runBlocking {
        val path = Files.createTempFile("mte-motion", ".txt")
        Files.writeString(path, ("0123456789".repeat(6) + "ab\r\n").repeat(65536))
        val file = TextFile.open(path)
        val lines = SkiaLines(24f, 1.5f, Syntax("plaintext"))
        val doc = DocumentState(this, file, file.page(0), {}, {})
        try {
            doc.resize(1350, 810, 120, lines.lineHeight, lines.cell, lines)
            doc.scroll(0.375)
            doc.settle()
            assertEquals(0L, doc.offset)
            assertTrue(doc.pixelOffset > 0)
            doc.scroll(2.625)
            assertEquals(192L, doc.settle().last())
            assertEquals(0, doc.pixelOffset)
            doc.scroll(3.0)
            assertTrue(doc.settle().distinct().size >= 3)
            for (sign in listOf(1, -1)) {
                doc.scroll(sign * 1140.0)
                val positions = doc.settle()
                assertTrue(positions.zipWithNext().all { (a, b) -> (b - a) * sign >= 0 })
                assertEquals((if (sign == 1) 1146L else 6L) * 64, positions.last())
            }
            doc.seek(0)
            doc.seek(file.size)
            doc.seek(6400)
            assertEquals(6400L, doc.settle().last())
            val samples = ArrayList<Long>()
            repeat(80) {
                doc.drag((it + 1) / 100.0, true)
                doc.tick(12.0)
                delay(5)
                samples.add(doc.offset)
            }
            assertTrue(samples.distinct().size > 4)
            assertTrue(samples.zipWithNext().all { (a,b) -> b >= a })
            doc.drag(0.5, false)
            assertEquals(file.size / 2, doc.settle().last())
            doc.scroll(6.0)
            doc.scroll(-3.0)
            assertEquals(file.size / 2 - 3 * 64, doc.settle().last())
        } finally { doc.stop(); lines.close(); Files.deleteIfExists(path) }
    }

    @Test fun skiaPaintAndHighlightPreserveSelection() = runBlocking {
        val file = TextFile.empty().replace(0, 0, "def sample():\n    return '中文' # TODO\n")
        val doc = DocumentState(this, file, file.page(0), {}, { fail("highlight changed text") })
        val surface = Surface.makeRasterN32Premul(800, 240)
        fun paint(terms: List<String>): Int {
            val lines = SkiaLines(18f, 1f, Syntax("python", terms))
            try {
                doc.resize(800, 240, 72, lines.lineHeight, lines.cell, lines)
                surface.canvas.clear(-1)
                lines.draw(surface.canvas, doc, true, listOf(Mark(0, 3, -65536)))
                val image = surface.makeImageSnapshot()
                try {
                    val data = checkNotNull(image.encodeToData())
                    try { return data.bytes.contentHashCode() } finally { data.close() }
                } finally { image.close() }
            } finally { lines.close() }
        }
        try {
            val geometry = SkiaLines(18f, 1f, Syntax("python"))
            doc.resize(800, 240, 72, geometry.lineHeight, geometry.cell, geometry)
            doc.select(0, 3)
            geometry.close()
            val hash = paint(emptyList())
            assertNotEquals(hash, paint(listOf("TODO")))
            assertEquals(hash, paint(emptyList()))
            assertEquals(3L, doc.end - doc.start)
            assertSame(file, doc.file)
        } finally { doc.stop(); surface.close() }
    }

    @Test fun renderScrollingAndSeek() = runBlocking {
        val path = Files.createTempFile("mte-paint", ".log")
        Files.writeString(path, "INFO  中文 text 012345678901234567890123456\r\n".repeat(64000))
        val file = TextFile.open(System.getenv("MTE_BENCH_FILE")?.let { Path.of(it) } ?: path)
        val doc = DocumentState(this, file, file.page(0), {}, {})
        val lines = SkiaLines(16f, 1f, Syntax("log"))
        val surface = Surface.makeRasterN32Premul(1060, 600)
        val canvas = surface.canvas
        fun paint() { canvas.clear(-1); lines.draw(canvas, doc, false, emptyList()) }
        fun stats(values: List<Long>) = values.sorted().let { sorted ->
            listOf(50,95,100).map { sorted[sorted.lastIndex * it / 100] / 1e6 }
        }
        try {
            doc.resize(1060, 600, 105, lines.lineHeight, lines.cell, lines)
            val wheel = ArrayList<Long>()
            repeat(360) {
                doc.scroll(3.0)
                val cost = measureNanoTime { doc.tick(12.0); paint() }
                if (it >= 20) wheel.add(cost)
                delay(2)
            }
            doc.settle()
            assertTrue(doc.offset > 4096)
            doc.seek(0)
            doc.settle()
            val drag = ArrayList<Long>()
            val positions = ArrayList<Long>()
            repeat(100) {
                doc.drag((2*it + 1) / 200.0, true)
                doc.tick(12.0)
                delay(8)
                if (doc.offset != positions.lastOrNull()) {
                    positions.add(doc.offset)
                    drag.add(measureNanoTime { paint() })
                }
            }
            doc.drag(0.995, false)
            doc.settle()
            assertTrue(positions.size > 5)
            assertTrue(positions.zipWithNext().all { (a,b) -> b >= a })
            assertTrue(kotlin.math.abs(doc.offset - file.size * 0.995) < 4096)
            println("Skia bytes=${file.size} wheel ms p50/p95/max=${stats(wheel)} drag frames=${drag.size} paint ms=${stats(drag)}")
            repeat(50) { doc.seek(file.size / (it + 1)) }
            doc.seek(file.size)
            assertTrue(doc.settle().last() > file.size - 4096)
        } finally { doc.stop(); lines.close(); surface.close(); Files.deleteIfExists(path) }
    }
}
