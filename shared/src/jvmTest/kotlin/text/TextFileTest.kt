package com.helloluckyhuang.mytextediter.text

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.nio.file.StandardOpenOption.APPEND
import kotlin.test.*

class TextFileTest {
    private fun sample(block: (Path) -> Unit) {
        val path = Files.createTempFile("测试 文档", ".txt")
        try { block(path) } finally { Files.deleteIfExists(path) }
    }

    @Test fun overlappingWindowsAndLongUnicodeLines() = sample { path ->
        for (codec in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val data = ("\uFEFF" + ("😀中a".repeat(613) + "\r\n😀\n\n").repeat(140)).toByteArray(codec)
            Files.write(path, data)
            val file = TextFile.open(path)
            assertTrue(file.page(0).rows.size < 1000)
            for (at in listOf(0, 1025, 102400, data.size/2, data.size-2, data.size)) {
                val page = file.page(at.toLong())
                val anchor = page.rows[page.anchor]
                assertTrue(anchor.offset <= maxOf(file.bom, at) && anchor.end >= at)
                for (row in page.rows) {
                    val raw = String(data, row.offset.toInt(), (row.end-row.offset).toInt(), codec)
                    assertTrue('\ufffd' !in row.text)
                    assertEquals(raw.trimEnd('\r','\n'), row.text)
                    assertTrue(row.end - row.offset in 1..1024 || row.offset == file.size && row.text.isEmpty())
                }
                assertEquals(anchor, file.page(anchor.offset).let { it.rows[it.anchor] })
                assertTrue(page.rows.zipWithNext().all { (a,b) -> a.end == b.offset })
            }
        }
    }

    @Test fun saveKeepsSurroundingBytesAndRejectsStaleFiles() = sample { path ->
        val raw = "\uFEFF头\r\n正文\r\n尾\n"
        Files.writeString(path, raw)
        val file = TextFile.open(path)
        file.replace(8, 16, "改\r\n好\r\n").save(path)
        assertEquals("\uFEFF头\r\n改\r\n好\r\n尾\n", Files.readString(path))
        Files.writeString(path, "external", APPEND)
        assertFailsWith<IllegalStateException> { file.replace(8, 16, "损坏").save(path) }
        assertTrue(Files.readString(path).endsWith("external"))
    }

    @Test fun emptyAndMixedNewlines() = sample { path ->
        val file = TextFile.open(path)
        assertEquals("", file.selectedText(0, file.size))
        assertEquals("", file.page(0).rows.single().text)
        val value = "a\r\nb\nc\rd"
        val part = TextFile.empty().replace(0, 0, value).replace(3, 4, "B")
        assertEquals("a\r\nB\nc\rd", part.selectedText(0, part.size))
    }

    @Test fun byteSearchAndDenseRows() = sample { path ->
        val prefix = "\n".repeat(262142)
        Files.writeString(path, prefix + "检索检索")
        val file = TextFile.open(path)
        assertEquals(262142L, file.find("检索", 0) { false })
        assertNull(file.find("缺失", 0) { true })
        val page = file.page(210000)
        assertTrue(page.rows.size <= 802)
        assertEquals(210000L, page.rows[page.anchor].offset)
    }

    @Test fun malformedDataCannotCreateUnboundedRows() = sample { path ->
        Files.write(path, ByteArray(400000) { -128 })
        val file = TextFile.open(path)
        assertTrue(file.page(200000).rows.all { it.text.length <= 1024 })
        assertFailsWith<java.nio.charset.CharacterCodingException> { file.selectedText(0,100) }
    }

    @Test fun chineseLegacyEncoding() = sample { path ->
        val gbk = charset("GBK")
        Files.write(path, "中文内容\r\n".toByteArray(gbk))
        val file = TextFile.open(path)
        assertEquals(gbk, file.charset)
        file.replace(0, file.size - 2, "测试").save(path)
        assertEquals("测试\r\n", String(Files.readAllBytes(path), gbk))
    }

    @Test fun gbkRowsAndSearchStayOnCharacterBoundaries() = sample { path ->
        val gbk = charset("GBK")
        val text = "a" + "丂中文".repeat(3000) + "@"
        Files.write(path, text.toByteArray(gbk))
        val file = TextFile.open(path)
        assertEquals(gbk, file.charset)
        assertEquals(text, file.page(0).rows.joinToString("") { it.text })
        // 丂 is 0x81 0x40. The second byte must never match ASCII @.
        assertEquals(file.size - 1, file.find("@", 0) { false })
    }

    @Test fun beyondTwoGiB() = sample { path ->
        val offset = 3L shl 30
        Files.delete(path)
        Files.newByteChannel(path, CREATE_NEW, WRITE, SPARSE).use {
            it.position(offset-1)
            it.write(java.nio.ByteBuffer.wrap("\n完成".toByteArray()))
        }
        val file = TextFile.open(path)
        assertEquals("完成", file.page(file.size).rows.last().text)
        assertEquals(offset, file.find("完成",offset-4) { false })
        val changed = file.replace(offset, file.size, "已完成")
        assertEquals("已完成", changed.page(offset).rows.last().text)
        assertEquals(offset, changed.find("已完成", offset - 4) { false })
    }

    @Test fun editsShareOriginalAndPreserveUnchangedBytes() = sample { path ->
        for (codec in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val original = "\uFEFF甲😀\r\n" + "不变\n".repeat(80000) + "尾"
            Files.write(path, original.toByteArray(codec))
            val file = TextFile.open(path)
            val a = file.replace(file.bom.toLong(), "\uFEFF甲".toByteArray(codec).size.toLong(), "插入")
            val b = a.replace(a.size, a.size, "\r\n追加")
            val pos = b.find("不变", 182345) { false }!!
            val c = b.replace(pos, pos + "不变".toByteArray(codec).size, "改")
            assertEquals(pos, c.find("改\n不变", pos - 100) { false })
            assertEquals("甲😀", file.page(0).rows.first().text)
            assertEquals("插入😀", c.page(0).rows.first().text)
            assertEquals("追加", c.page(c.size).rows.last().text)
            assertEquals("尾", a.page(a.size).rows.last().text)
            val expected = original.replace("甲", "插入") + "\r\n追加"
            val start = String(expected.toByteArray(codec), 0, pos.toInt(), codec).length
            c.save(path)
            assertContentEquals(expected.replaceRange(start, start + 2, "改").toByteArray(codec), Files.readAllBytes(path))
        }
    }

    @Test fun randomEditsAndDeleteAll() = sample { path ->
        val rng = kotlin.random.Random(85)
        var value = "start".repeat(4000)
        Files.writeString(path, value)
        var file = TextFile.open(path)
        repeat(2500) {
            val a = rng.nextInt(value.length + 1)
            val b = minOf(value.length, a + rng.nextInt(8))
            val insert = "x".repeat(rng.nextInt(9))
            value = value.replaceRange(a, b, insert)
            file = file.replace(a.toLong(), b.toLong(), insert)
        }
        assertEquals(value, file.selectedText(0, file.size))
        val empty = file.replace(0, file.size, "")
        assertEquals("", empty.page(0).rows.single().text)
        val final = empty.replace(0, 0, "新\r\n")
        assertEquals(final.size, final.page(final.size).rows.last().offset)
        final.save(path)
        assertEquals("新\r\n", Files.readString(path))
    }
}
