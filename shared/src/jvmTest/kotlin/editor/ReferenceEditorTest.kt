package com.helloluckyhuang.mytextediter.editor

import androidx.compose.ui.input.key.Key
import com.helloluckyhuang.mytextediter.editor.layout.WrapLayout
import com.helloluckyhuang.mytextediter.language.Syntax
import com.helloluckyhuang.mytextediter.settings.DEFAULT_FONT
import com.helloluckyhuang.mytextediter.text.DisplayColumns
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.text.characters
import com.helloluckyhuang.mytextediter.text.editorPage
import com.helloluckyhuang.mytextediter.ui.editor.SkiaLines
import kotlinx.coroutines.*
import org.jetbrains.skia.Surface
import kotlin.test.*

class ReferenceEditorTest {
    private fun edit(text: String, block: suspend DocumentState.(SkiaLines) -> Unit) = runBlocking {
        val file = TextFile.empty().replace(0, 0, text)
        val lines = SkiaLines(16f, 1f, Syntax("kotlin"))
        val doc = DocumentState(this, file, file.editorPage(0), { fail(it) }, {})
        try {
            doc.resize(800, 400, 80, lines.lineHeight, lines.cell, lines)
            doc.block(lines)
        } finally {
            doc.stop()
            lines.close()
        }
    }

    private suspend fun DocumentState.contents(): String {
        withTimeout(10000) {
            while (scrolling) {
                tick(12.0)
                delay(2)
            }
        }
        return file.selectedText(file.bom.toLong(), file.size)
    }

    @Test fun previousMatchCrossesReadBlock() {
        val tail = "x".repeat(256 * 1024 - 1)
        val file = TextFile.empty().replace(0, 0, "中x中" + tail)
        assertEquals(4L, file.findPrevious("中", file.size) { false })
        assertEquals(0L, file.findPrevious("中", 4) { false })
        assertNull(file.findPrevious("中", 0) { false })
        assertEquals(4L, file.find("中", 3) { false })
    }

    @Test fun tabStopsAndHitTesting() = edit("a\t中\tb") { lines ->
        val row = page.rows.first()
        val map = DisplayColumns(row.text)
        assertEquals("a   中  b", map.text)
        assertEquals(1, map.raw(2))
        assertEquals(2, map.raw(3))
        assertEquals(1, map.raw(3, nearest = false))
        assertEquals("    ", DisplayColumns("    ").text)
        for (col in 0..row.text.length) {
            assertEquals(col, map.raw(map.display(col)))
            assertEquals(col, lines.columnAt(row, lines.xAt(row, col)))
        }
    }

    @Test fun wrappingPreservesTabStopsAndClusters() = edit("a\t中\t👩‍💻é\t".repeat(12)) {
        val original = sourcePage.rows.first().text
        val wrapped = WrapLayout(DEFAULT_FONT, 16f, 80).project(sourcePage, file.charset) {}
        assertTrue(wrapped.rows.size > 1)
        val boundaries = original.characters()
        var index = 0
        val rendered = wrapped.rows.joinToString("") {
            assertTrue(boundaries.isBoundary(index))
            index += it.text.length
            DisplayColumns(it.text, it.tabOffset).text
        }
        assertEquals(DisplayColumns(original).text, rendered)
    }

    @Test fun repaintRestoresPixelsAfterSelection() = edit("val\tx = 42\n") { lines ->
        Surface.makeRasterN32Premul(800, 400).use { surface ->
            fun paint(): Int {
                surface.canvas.clear(-1)
                lines.draw(surface.canvas, this, false, emptyList())
                return surface.makeImageSnapshot().use { image ->
                    checkNotNull(image.encodeToData()).use { it.bytes.contentHashCode() }
                }
            }
            val initial = paint()
            select(0, 5)
            assertNotEquals(initial, paint())
            select(0, 0)
            assertEquals(initial, paint())
        }
    }

    @Test fun graphemeEditing() = edit("👩‍💻é🇨🇳") {
        navigate(Key.DirectionRight, false, false)
        erase(true)
        assertEquals("é🇨🇳", contents())
        erase(false)
        assertEquals("🇨🇳", contents())
        erase(false)
        assertEquals("", contents())
        undo()
        assertEquals("🇨🇳", contents())
    }

    @Test fun smartHomeAndWordDeletion() = edit("  first_name next") {
        navigate(Key.MoveHome, false, false)
        assertEquals(2L, caret)
        navigate(Key.MoveHome, true, false)
        assertEquals(0L, caret)
        assertEquals(2L, end)
        clearSelection()
        erase(false, word = true)
        assertEquals(" next", contents())
        navigate(Key.MoveEnd, false, false)
        erase(true, word = true)
        assertEquals(" ", contents())
    }

    @Test fun clipboardOnUnterminatedLine() = edit("a\r\n中") {
        var clipboard = ""
        writeClipboard = { clipboard = it }
        readClipboard = { clipboard }
        select(3, 3)
        cut()
        assertEquals("a", contents())
        assertEquals("中\r\n", clipboard)
        paste()
        assertEquals("中\r\na", contents())
        assertEquals(file.size, caret)
    }

    @Test fun selectedRowsExcludeNextLineAndUndoOnce() = edit("b\r\na\r\n0") {
        select(0, 6)
        transform(Transform.Ascending)
        assertEquals("a\r\nb\r\n0", contents())
        undo()
        assertEquals("b\r\na\r\n0", contents())
        assertEquals(6L, end)
    }

    @Test fun cleaningAndJoining() = edit("b  \na\t\nb\n") {
        transform(Transform.Trim)
        transform(Transform.Unique)
        transform(Transform.Reverse)
        assertEquals("a\nb\n", contents())
        transform(Transform.Join)
        assertEquals("a b\n", contents())
    }

    @Test fun blockAndIdentifierSelection() = edit("HTTPServer_中") {
        selectAll()
        transform(Transform.Block)
        assertEquals("/*HTTPServer_中*/", contents())
        transform(Transform.Block)
        assertEquals("HTTPServer_中", contents())
        transform(Transform.Snake)
        assertEquals("http_server_中", contents())
        transform(Transform.Camel)
        assertEquals("httpServer中", contents())
    }

    @Test fun copyUpAndInsertWithTabs() = edit("\tx\nz") {
        selectCurrentLine()
        lines(LineAction.CopyUp)
        assertEquals("\tx\n\tx\nz", contents())
        assertEquals(0L, caret)
        assertEquals(3L, end)
        insertLine(true)
        assertEquals("\t\n\tx\n\tx\nz", contents())
        assertEquals(1L, caret)
    }
}
