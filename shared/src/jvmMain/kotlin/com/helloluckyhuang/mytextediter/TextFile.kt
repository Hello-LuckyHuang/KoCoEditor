package com.helloluckyhuang.mytextediter

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.math.min

private const val RADIUS = 96 * 1024
private const val ROWS = 400
private const val SMALL = 128 * 1024

data class Row(
    val offset: Long, val end: Long, val text: String, val continued: Boolean,
    val delimiter: String, val editable: Boolean
)
data class Page(val rows: List<Row>, val anchor: Int) {
    val widthUnits = rows.maxOf { row ->
        row.text.fold(0) { n, c -> n + when {
            c == '\t' -> 4
            c.code < 128 -> 1
            else -> 2
        } }
    }
    fun index(offset: Long) = rows.binarySearchBy(offset) { it.offset }.let {
        if (it >= 0) it else (-it - 2).coerceAtLeast(0)
    }
}

data class Section(val start: Long, val end: Long, val raw: String) {
    val eol = Regex("\r\n?|\n").find(raw)?.value ?: "\r\n"
    val text = raw.replace("\r\n", "\n").replace('\r', '\n')

    // Keep original delimiters outside the changed span, including in mixed-EOL logs.
    fun restore(value: String): String {
        if (text == value) return raw
        if (raw == text && eol == "\n") return value
        val prefix = text.commonPrefixWith(value).length
        val suffix = min(text.commonSuffixWith(value).length, min(value.length, text.length) - prefix)
        fun rawIndex(index: Int): Int {
            var pos = 0
            repeat(index) {
                if (raw[pos++] == '\r' && raw.getOrNull(pos) == '\n') pos++
            }
            return pos
        }
        return raw.substring(0, rawIndex(prefix)) +
            value.substring(prefix, value.length - suffix).replace("\n", eol) +
            raw.substring(rawIndex(text.length - suffix))
    }
}

private data class Stamp(val size: Long, val modified: FileTime, val key: Any?)
private fun Path.stamp() = Files.readAttributes(this, BasicFileAttributes::class.java).let {
    require(it.isRegularFile) { "请选择普通文件" }
    Stamp(it.size(), it.lastModifiedTime(), it.fileKey())
}

private fun FileChannel.bytes(start: Long, count: Int): ByteArray {
    val buffer = ByteBuffer.allocate(count)
    while (buffer.hasRemaining()) {
        check(read(buffer, start + buffer.position()) > 0) { "文件已改变，请重新打开" }
    }
    return buffer.array()
}

class TextFile private constructor(
    val path: Path, private val stamp: Stamp, val charset: Charset, val bom: Int,
    private val root: Piece? = if (stamp.size > 0) Piece(0, stamp.size) else null
) {
    val size get() = root?.total ?: 0L
    private val unit = if (bom == 2) 2 else 1

    companion object {
        fun open(input: Path): TextFile {
            val path = input.toRealPath()
            val stamp = path.stamp()
            val head = FileChannel.open(path).use {
                it.bytes(0, if (stamp.size <= SMALL) stamp.size.toInt() else 3)
            }
            val (charset, skip) = when {
                head.size >= 3 && head[0] == (-17).toByte() && head[1] == (-69).toByte() && head[2] == (-65).toByte() ->
                    Charsets.UTF_8 to 3
                head.size >= 2 && head[0] == (-1).toByte() && head[1] == (-2).toByte() -> Charsets.UTF_16LE to 2
                head.size >= 2 && head[0] == (-2).toByte() && head[1] == (-1).toByte() -> Charsets.UTF_16BE to 2
                stamp.size <= SMALL && head.any { it < 0 } -> {
                    val utf8 = String(head, Charsets.UTF_8)
                    // Legacy Windows Chinese files: only enable edits after a lossless round trip.
                    if ('\uFFFD' in utf8 && !utf8.toByteArray().contentEquals(head)) {
                        val gbk = Charset.forName("GBK")
                        val decoded = String(head, gbk)
                        if (decoded.toByteArray(gbk).contentEquals(head) &&
                            decoded.lineSequence().take(4001).count() <= 4000 &&
                            decoded.lineSequence().all { it.length <= 2048 } && '\u0000' !in decoded) {
                            return TextFile(path, stamp, gbk, 0)
                        }
                    }
                    Charsets.UTF_8 to 0
                }
                else -> Charsets.UTF_8 to 0
            }
            return TextFile(path, stamp, charset, skip)
        }
    }

    private fun verify() = check(path.stamp() == stamp) { "文件已被其他程序修改，请重新打开" }

    // Offsets in the virtual document include the original BOM. Insertion points
    // come from decoded character boundaries, never from scrollbar estimates.
    fun replace(start: Long, end: Long, text: String): TextFile {
        require(start >= bom && start <= end && end <= size && start % unit == 0L && end % unit == 0L)
        val encoded = charset.newEncoder().encode(CharBuffer.wrap(text))
        val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        return TextFile(path, stamp, charset, bom, Piece.replace(root, start, end, bytes))
    }

    private fun read(start: Long, count: Int): ByteArray {
        val buffer = ByteBuffer.allocate(count)
        if (count > 0) FileChannel.open(path).use { root!!.read(it, start, buffer) }
        return buffer.array()
    }

    fun selectedText(start: Long, end: Long): String {
        require(start >= bom && start <= end && end <= size && end - start <= Int.MAX_VALUE)
        verify()
        return charset.newDecoder().decode(ByteBuffer.wrap(read(start, (end - start).toInt()))).toString()
    }

    fun save(output: Path) {
        verify()
        atomicWrite(output) { dest ->
            FileChannel.open(path).use { root?.write(it, dest) }
            verify()
        }
    }

    fun section(start: Long = bom.toLong(), end: Long = size): Section {
        require(start >= bom && end <= size && end - start in 0..SMALL.toLong())
        verify()
        val raw = charset.newDecoder().decode(ByteBuffer.wrap(read(start, (end - start).toInt()))).toString()
        require('\u0000' !in raw) { "检测到二进制内容，无法编辑" }
        return Section(start, end, raw)
    }

    fun smallSection(): Section? {
        if (size > SMALL) return null
        val part = try {
            section()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        var length = 0
        var lines = 0
        for (c in part.text) {
            if (c == '\n') {
                length = 0
                if (++lines > 4000) return null
            } else if (++length > 2048) return null
        }
        return part
    }

    // Find boundaries in a fixed byte window. Never seek to the beginning of a long line.
    fun page(at: Long, contextRows: Int = ROWS): Page {
        verify()
        val limit = contextRows.coerceIn(1, ROWS)
        // Drag samples need only the viewport and a margin. Normal reads keep the full cache.
        val radius = min(RADIUS, 1024 + limit * 768)
        val target = at.coerceIn(bom.toLong(), size)
        val base = ((target - radius).coerceAtLeast(bom.toLong()) / unit) * unit
        val count = min(size - base, 2L * radius).toInt()
        val bytes = read(base, count)
        fun code(i: Int): Int {
            if (i < 0 || i + unit > count) return -1
            val a = bytes[i].toInt() and 255
            if (unit == 1) return a
            val b = bytes[i + 1].toInt() and 255
            return if (charset == Charsets.UTF_16LE) a or (b shl 8) else (a shl 8) or b
        }
        fun newline(i: Int) = code(i - unit) == 10 || (code(i - unit) == 13 && code(i) != 10)
        // Absolute grid keeps virtual rows stable when adjacent reads overlap.
        fun boundary(i: Int): Boolean {
            if (newline(i)) return true
            val c = code(i)
            val delta = ((base + i) and 511L).toInt()
            if (delta > 3 || c == 10 || c == 13) return false
            // Limit even malformed byte runs, without splitting valid code points.
            if (unit == 1 && c in 128..191 && delta < 3) return false
            if (unit == 2 && c in 0xdc00..0xdfff && delta == 0) return false
            for (step in unit..delta step unit) {
                val prev = code(i - step)
                if (unit == 1 && prev !in 128..191) return false
                if (unit == 2 && prev !in 0xdc00..0xdfff) return false
            }
            if (base + i - bom < 256) return false
            for (j in i - unit downTo (i - 255).coerceAtLeast(unit) step unit) {
                if (newline(j)) return false
            }
            return true
        }

        val pivot = ((target - base).toInt().coerceAtMost(count - 1).coerceAtLeast(0) / unit) * unit
        var start = pivot
        var behind = 0
        while (start > 0) {
            if (boundary(start) && ++behind > limit) break
            start -= unit
        }
        if (base > bom && start < 256) {
            start = 256
            while (start < pivot && !boundary(start)) start += unit
        }

        val rows = ArrayList<Row>()
        var anchor = 0
        var i = start + unit
        while (i < count || base + count == size) {
            if (i >= count || boundary(i)) {
                val end = min(i, count)
                var stop = end
                if (code(stop - unit) == 10) stop -= unit
                if (code(stop - unit) == 13) stop -= unit
                if (start <= pivot) anchor = rows.size
                val text = String(bytes, start, stop - start, charset)
                val delimiter = when {
                    stop == end -> ""
                    end - stop == 2 * unit -> "\r\n"
                    code(stop) == 13 -> "\r"
                    else -> "\n"
                }
                val valid = '\u0000' !in text && ('\ufffd' !in text ||
                    text.toByteArray(charset).contentEquals(bytes.copyOfRange(start, stop)))
                rows.add(Row(base + start, base + end, text, base + start > bom && !newline(start),
                    delimiter, valid))
                start = end
                if (end == count || rows.size - anchor > limit) break
            }
            i += unit
        }
        // The insertion point after a trailing newline is a real empty last line.
        if (rows.last().end == size && rows.last().delimiter.isNotEmpty()) {
            rows.add(Row(size, size, "", false, "", true))
            if (target == size) anchor = rows.lastIndex
        }
        return Page(rows, anchor)
    }

    fun find(query: String, from: Long, cancelled: () -> Boolean): Long? {
        require(query.isNotEmpty())
        val pattern = query.toByteArray(charset)
        val prefix = IntArray(pattern.size)
        var matched = 0
        for (i in 1 until pattern.size) {
            while (matched > 0 && pattern[i] != pattern[matched]) matched = prefix[matched - 1]
            if (pattern[i] == pattern[matched]) matched++
            prefix[i] = matched
        }
        verify()
        FileChannel.open(path).use { channel ->
            val block = ByteBuffer.allocate(256 * 1024)
            var offset = from.coerceIn(bom.toLong(), size)
            matched = 0
            while (offset < size && !cancelled()) {
                block.clear()
                val n = min(block.capacity().toLong(), size - offset).toInt()
                block.limit(n)
                root!!.read(channel, offset, block)
                for (i in 0 until n) {
                    val b = block.array()[i]
                    while (matched > 0 && b != pattern[matched]) matched = prefix[matched - 1]
                    if (b == pattern[matched]) matched++
                    if (matched == pattern.size) {
                        val pos = offset + i + 1 - matched
                        if (pos % unit == 0L) return pos
                        matched = prefix[matched - 1]
                    }
                }
                offset += n
            }
        }
        return null
    }

    fun save(part: Section, value: String, output: Path) {
        val replacement = charset.newEncoder().encode(CharBuffer.wrap(part.restore(value)))
        if (output != path && part.start == bom.toLong() && part.end == size && (!Files.exists(output) || !Files.isSameFile(output, path))) {
            atomicWrite(output) { dest ->
                val prefix = ByteBuffer.wrap(when (bom) {
                    3 -> byteArrayOf(-17, -69, -65)
                    2 -> "\uFEFF".toByteArray(charset)
                    else -> byteArrayOf()
                })
                while (prefix.hasRemaining()) dest.write(prefix)
                while (replacement.hasRemaining()) dest.write(replacement)
            }
            return
        }
        verify()
        atomicWrite(output) { dest ->
            FileChannel.open(path).use { source ->
                fun copy(start: Long, end: Long) {
                    var pos = start
                    while (pos < end) {
                        val n = source.transferTo(pos, min(16L shl 20, end - pos), dest)
                        check(n > 0) { "无法复制原文件" }
                        pos += n
                    }
                }
                copy(0, part.start)
                while (replacement.hasRemaining()) dest.write(replacement)
                copy(part.end, size)
            }
            verify()
        }
    }
}

fun atomicWrite(output: Path, write: (FileChannel) -> Unit) {
    val temp = Files.createTempFile(output.toAbsolutePath().parent, ".mte-", ".tmp")
    try {
        FileChannel.open(temp, WRITE).use {
            write(it)
            it.force(true)
        }
        Files.move(temp, output, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temp)
    }
}
