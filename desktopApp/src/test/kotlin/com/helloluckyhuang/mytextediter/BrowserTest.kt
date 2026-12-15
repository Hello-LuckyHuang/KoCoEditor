package com.helloluckyhuang.mytextediter

import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.KeyEvent.*
import java.awt.event.InputMethodEvent
import java.text.AttributedString
import javax.swing.JComponent
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.swing.JScrollBar
import javax.swing.SwingUtilities.invokeAndWait
import kotlin.system.measureNanoTime
import kotlin.test.*

class BrowserTest {
    @Test fun largeDocumentHighlightChangesCachedRowsOnly() {
        val path = Files.createTempFile("mte-highlight", ".log")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        try {
            Files.writeString(path, "INFO service ready\r\n".repeat(12000))
            val file = TextFile.open(path)
            val page = file.page(0)
            invokeAndWait {
                val view = Browser(scope, file, page, {}, { fail("highlight changed document") }, {})
                view.setSize(620, 250)
                view.doLayout()
                view.zoom(16)
                val image = BufferedImage(620, 250, BufferedImage.TYPE_INT_RGB)
                fun colors(): Set<Int> {
                    val g = image.createGraphics()
                    view.paint(g)
                    g.dispose()
                    return image.getRGB(132, 0, 400, 180, null, 0, 400).toSet()
                }
                val original = colors()
                assertTrue(Syntax.KEY.rgb in original)
                assertFalse(Syntax.MATCH.rgb in original)
                view.highlight(Syntax("log", listOf("service")))
                assertTrue(Syntax.MATCH.rgb in colors())
                view.highlight(Syntax("log"))
                assertEquals(original, colors())
                assertSame(file, view.file)
                view.stop()
            }
        } finally {
            scope.cancel()
            Files.deleteIfExists(path)
        }
    }

    private fun Browser.wheel(rotation: Double) {
        dispatchEvent(MouseWheelEvent(this, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0,
            100, 80, 100, 80, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, rotation.toInt(), rotation))
    }

    private fun Browser.settle(): List<Long> {
        val samples = ArrayList<Long>()
        repeat(600) {
            var moving = false
            invokeAndWait {
                samples.add(offset)
                moving = scrolling
            }
            if (!moving) return samples
            Thread.sleep(5)
        }
        fail("Scroll failed to settle at " + samples.last())
    }

    @Test fun directInputAndMultiLocationSave() {
        val path = Files.createTempFile("mte-input", ".txt")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val line = "A😀中XYZ\r\n"
        val raw = "\uFEFF" + line.repeat(60000)
        try {
            Files.writeString(path, raw)
            val file = TextFile.open(path)
            val page = file.page(0)
            lateinit var view: Browser
            var dirty = false
            var status = ""
            var saved: TextFile? = null
            invokeAndWait {
                view = Browser(scope, file, page, { status = it }, { dirty = it }, {})
                view.setSize(900, 540)
                view.doLayout()
                view.zoom(16)
                val sheet = view.components.first { it !is JScrollBar } as JComponent
                val x = 132 + sheet.getFontMetrics(sheet.font).stringWidth("A")
                sheet.dispatchEvent(MouseEvent(sheet, MouseEvent.MOUSE_PRESSED, 0, 0, x, 5, 1, false, MouseEvent.BUTTON1))
                assertEquals(4L, view.caret)
                assertFalse("已选" in status)
                view.navigate(VK_RIGHT, true, false)
                assertTrue("已选 4 B" in status)
                view.navigate(VK_LEFT, false, false)
                view.erase(false) // delete one emoji, not a surrogate or one byte
                view.undo()
            }
            view.settle()
            assertFalse(dirty)
            invokeAndWait {
                view.redo()
                val sheet = view.components.first { it !is JScrollBar } as JComponent
                val ime = InputMethodEvent(sheet, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                    AttributedString("输入").iterator, 2, null, null)
                sheet.inputMethodListeners.single().inputMethodTextChanged(ime)
                view.navigate(VK_END, false, false)
                view.erase(false) // join two lines, remove the entire CRLF
                view.insert("\n")
                view.navigate(VK_END, false, true)
                for (c in "1234567890") view.insert(c.toString())
                view.erase(true)
                view.navigate(VK_HOME, true, false)
                view.insert("尾")
                view.enqueue { saved = view.file }
            }
            view.settle()
            assertTrue(dirty)
            assertEquals(saved!!.size, view.caret)
            assertEquals("尾", saved.page(view.caret).rows.last().text)
            val middle = 3 + "A输入中XYZ\r\n".toByteArray().size + 30000L * line.toByteArray().size
            invokeAndWait {
                view.select(middle, middle + 1)
                view.insert("中部")
                view.enqueue { saved = view.file }
            }
            view.settle()
            val expected = "\uFEFFA输入中XYZ\r\n" + line.repeat(30000) + "中部" + line.drop(1) + line.repeat(29998) + "尾"
            assertEquals(raw, Files.readString(path))
            invokeAndWait {
                view.selectAll()
                view.insert("替换全文")
                view.navigate(VK_HOME, false, true)
                view.navigate(VK_RIGHT, true, false)
                view.insert("改")
            }
            view.settle()
            assertEquals("改换全文", view.file.selectedText(3, view.file.size))
            invokeAndWait { view.stop() }
            saved.save(path)
            assertEquals(expected, Files.readString(path))
        } finally {
            scope.cancel()
            Files.deleteIfExists(path)
        }
    }

    @Test fun wheelAndDragAreContinuous() {
        val path = Files.createTempFile("mte-motion", ".txt")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        try {
            val bytes = ("0123456789".repeat(6) + "ab\r\n").toByteArray()
            val block = ByteArray(64 * 4096) { bytes[it % 64] }
            Files.newOutputStream(path).use { stream -> repeat(16) { stream.write(block) } }
            val file = TextFile.open(path)
            val initial = file.page(0)
            lateinit var view: Browser
            lateinit var bar: JScrollBar
            invokeAndWait {
                view = Browser(scope, file, initial, {}, {}, {})
                view.setSize(900, 540)
                view.doLayout()
                view.zoom(16)
                bar = view.components.filterIsInstance<JScrollBar>().first { it.orientation == JScrollBar.VERTICAL }
                view.wheel(0.125)
            }
            view.settle()
            invokeAndWait {
                assertEquals(0L, view.offset)
                assertTrue(view.pixelOffset > 0, "precise wheel delta lost")
                view.wheel(0.875)
            }
            assertEquals(3L * 64, view.settle().last())
            invokeAndWait {
                assertEquals(0, view.pixelOffset)
                view.wheel(1.0)
            }
            val steps = view.settle()
            assertTrue(steps.distinct().size >= 3)
            assertEquals(6L * 64, steps.last())

            // More than two full windows in both directions. No skipped input or
            // backward frames when a prefetch swaps in an overlapping window.
            for (sign in listOf(1, -1)) {
                invokeAndWait { view.wheel(sign * 380.0) }
                val positions = view.settle()
                assertTrue(positions.zipWithNext().all { (a, b) -> (b - a) * sign >= 0 })
                assertEquals((if (sign == 1) 1146L else 6L) * 64, positions.last())
            }
            invokeAndWait {
                view.seek(0)
                view.seek(file.size)
                view.seek(64 * 100L)
            }
            assertEquals(6400L, view.settle().last())

            val during = mutableListOf<Long>()
            invokeAndWait { bar.valueIsAdjusting = true }
            repeat(80) { i ->
                invokeAndWait {
                    bar.value = (bar.maximum - bar.visibleAmount) / 100 * (i + 1)
                    during.add(view.offset)
                }
                Thread.sleep(5)
            }
            assertTrue(during.distinct().size >= 4, "thumb drag froze until release")
            assertTrue(during.zipWithNext().all { (a,b) -> a <= b })
            println("Distinct updates while dragging: " + during.distinct().size)
            invokeAndWait {
                bar.value = (bar.maximum - bar.visibleAmount) / 2
                bar.valueIsAdjusting = false
            }
            assertEquals(file.size / 2, view.settle().last())
            invokeAndWait {
                view.wheel(2.0)
                view.wheel(-1.0)
            }
            assertEquals(file.size / 2 - 3 * 64, view.settle().last())
            invokeAndWait {
                view.wheel(0.5)
                val canvas = BufferedImage(1350, 810, BufferedImage.TYPE_INT_RGB)
                val g = canvas.createGraphics()
                g.scale(1.5, 1.5)
                view.paint(g)
                g.dispose()
                view.stop()
            }
        } finally {
            scope.cancel()
            Files.deleteIfExists(path)
        }
    }

    @Test fun renderScrollingAndSeek() {
        val path = Files.createTempFile("mte-scroll", ".log")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        try {
            val block = "2026-12-15 12:00:00 INFO     中文测试  abcdefghijk 0123456789\r\n".repeat(1024).toByteArray()
            Files.newOutputStream(path).use { stream -> repeat(64) { stream.write(block) } }
            val file = TextFile.open(System.getenv("MTE_BENCH_FILE")?.let { java.nio.file.Path.of(it) } ?: path)
            val initial = file.page(0)
            lateinit var browser: Browser
            val g = BufferedImage(1060, 600, BufferedImage.TYPE_INT_RGB).createGraphics()
            invokeAndWait {
                browser = Browser(scope, file, initial, {}, {}, {})
                browser.setSize(1060,600)
                browser.doLayout()
                browser.zoom(16)
                browser.paint(g)
            }
            val times = ArrayList<Long>()
            repeat(360) { i ->
                invokeAndWait {
                    val elapsed = measureNanoTime {
                        browser.dispatchEvent(MouseWheelEvent(browser, MouseEvent.MOUSE_WHEEL, 0, 0, 100, 80,
                            0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1))
                        browser.paint(g)
                    }
                    if (i >= 20) times.add(elapsed)
                }
                Thread.sleep(3)
            }
            times.sort()
            browser.settle()
            println("Bytes " + file.size + " Offscreen 1060x600 scroll+paint ms p50/p95/p99/max " +
                listOf(50,95,99,100).map { times[times.lastIndex * it / 100] / 1e6 })
            invokeAndWait {
                assertTrue(browser.offset > block.size / 2)
                // Start the monotonic drag at the top even on the smaller default fixture.
                browser.seek(0)
            }
            assertEquals(0L, browser.settle().last())
            val dragTimes = mutableListOf<Long>()
            val seen = mutableListOf<Long>()
            lateinit var bar: JScrollBar
            invokeAndWait {
                bar = browser.components.filterIsInstance<JScrollBar>().first { it.orientation == JScrollBar.VERTICAL }
                bar.valueIsAdjusting = true
            }
            repeat(100) { i ->
                invokeAndWait {
                    bar.value = (bar.maximum - bar.visibleAmount) / 200 * (2 * i + 1)
                    if (browser.offset != seen.lastOrNull()) {
                        seen.add(browser.offset)
                        dragTimes.add(measureNanoTime { browser.paint(g) })
                    }
                }
                Thread.sleep(8)
            }
            invokeAndWait { bar.valueIsAdjusting = false }
            browser.settle()
            dragTimes.sort()
            println("Drag updates " + seen.size + " offscreen paint ms p50/p95/max " +
                listOf(50,95,100).map { dragTimes[dragTimes.lastIndex * it / 100] / 1e6 })
            assertTrue(seen.size > 5)
            assertTrue(seen.zipWithNext().all { (a, b) -> b >= a })
            invokeAndWait {
                assertTrue(kotlin.math.abs(browser.offset - file.size * 0.995) < 4096)
                repeat(50) { browser.seek(file.size / (it + 1)) }
                browser.seek(file.size)
            }
            var last = 0L
            for (i in 1..100) {
                invokeAndWait { last = browser.offset }
                if (last > file.size - 4096) break
                Thread.sleep(20)
            }
            assertTrue(last > file.size - 4096)
            invokeAndWait { browser.stop() }
            g.dispose()
        } finally {
            scope.cancel()
            Files.deleteIfExists(path)
        }
    }
}
