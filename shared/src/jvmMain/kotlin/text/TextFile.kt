package com.helloluckyhuang.mytextediter.text

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import kotlin.math.min

private const val RADIUS = 96 * 1024
private const val ROWS = 400
private const val ENCODING_SAMPLE = 128 * 1024
private const val LINE_BLOCK = 128 * 1024

// One cumulative line number per complete block, relative to the BOM.
// Revisions share their unchanged prefix. Only an append can require a copy.
private class LineIndex(
    private var values: LongArray = LongArray(0),
    private var count: Int = 0,
    private var shared: Boolean = false
) {
    @Synchronized fun prefix(bytes: Long): LineIndex {
        val keep = minOf(count.toLong(), bytes / LINE_BLOCK).toInt()
        if (keep == 0) return LineIndex()
        shared = true
        return LineIndex(values, keep, true)
    }

    @Synchronized fun nearest(bytes: Long): Pair<Long, Long> {
        val n = minOf(count.toLong(), bytes / LINE_BLOCK).toInt()
        return n.toLong() * LINE_BLOCK to if (n == 0) 1L else values[n - 1]
    }

    @Synchronized fun append(bytes: Long, line: Long) {
        // Another reader may already have extended the same immutable revision.
        if (bytes != (count + 1L) * LINE_BLOCK) return
        if (shared || count == values.size) {
            values = values.copyOf(maxOf(16, count + count / 2))
            shared = false
        }
        values[count++] = line
    }
}

internal data class Row(
    val offset: Long, val end: Long, val text: String, val continued: Boolean,
    val delimiter: String, val editable: Boolean, val tabOffset: Int = 0
)
internal data class Page(val rows: List<Row>, val anchor: Int, val firstLine: Long? = null) {
    val widthUnits = rows.maxOf { row -> row.text.visualEnd(row.tabOffset) - row.tabOffset }
    fun index(offset: Long) = rows.binarySearchBy(offset) { it.offset }.let {
        if (it >= 0) it else (-it - 2).coerceAtLeast(0)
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

internal class TextFile private constructor(
    val path: Path?, private val stamp: Stamp?, val charset: Charset, val bom: Int,
    private val root: Piece? = if (stamp != null && stamp.size > 0) Piece(0, stamp.size) else null,
    private val lines: LineIndex = LineIndex()
) {
    val size get() = root?.total ?: 0L
    private val unit = if (bom == 2) 2 else 1

    companion object {
        fun empty() = TextFile(null, null, Charsets.UTF_8, 0)

        fun open(input: Path, known: Encoding? = null): TextFile {
            val path = input.toRealPath()
            val stamp = path.stamp()
            if (known != null) return TextFile(path, stamp, known.charset, known.bom)
            val head = FileChannel.open(path).use {
                // Lossless GBK detection needs the whole sample. Otherwise only
                // the BOM is needed before reading the first document window.
                it.bytes(0, if (stamp.size <= ENCODING_SAMPLE) stamp.size.toInt() else 3)
            }
            val (charset, skip) = when {
                head.size >= 3 && head[0] == (-17).toByte() && head[1] == (-69).toByte() && head[2] == (-65).toByte() ->
                    Charsets.UTF_8 to 3
                head.size >= 2 && head[0] == (-1).toByte() && head[1] == (-2).toByte() -> Charsets.UTF_16LE to 2
                head.size >= 2 && head[0] == (-2).toByte() && head[1] == (-1).toByte() -> Charsets.UTF_16BE to 2
                head.size.toLong() == stamp.size && head.any { it < 0 } -> {
                    val utf8 = String(head, Charsets.UTF_8)
                    // Legacy Windows Chinese files: only enable edits after a lossless round trip.
                    if ('\uFFFD' in utf8 && !utf8.toByteArray().contentEquals(head)) {
                        val gbk = Charset.forName("GBK")
                        val decoded = String(head, gbk)
                        if ('\u0000' !in decoded && decoded.toByteArray(gbk).contentEquals(head)) {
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

    val identity get() = stamp?.toString().orEmpty()
    fun unchanged() = path?.let { runCatching { it.stamp() == stamp }.getOrDefault(false) } ?: true

    private fun verify() = check(path == null || path.stamp() == stamp) { "文件已被其他程序修改，请重新打开" }

    // Offsets in the virtual document include the original BOM. Insertion points
    // come from decoded character boundaries, never from scrollbar estimates.
    fun replace(start: Long, end: Long, text: String): TextFile {
        require(start >= bom && start <= end && end <= size && start % unit == 0L && end % unit == 0L)
        val encoded = charset.newEncoder().encode(CharBuffer.wrap(text))
        val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        return TextFile(path, stamp, charset, bom, Piece.replace(root, start, end, bytes), lines.prefix(start - bom))
    }

    private fun channel() = path?.let { FileChannel.open(it) }

    private fun read(start: Long, count: Int): ByteArray {
        val buffer = ByteBuffer.allocate(count)
        if (count > 0) channel().use { root!!.read(it, start, buffer) }
        return buffer.array()
    }

    fun selectedText(start: Long, end: Long): String {
        require(start >= bom && start <= end && end <= size && end - start <= Int.MAX_VALUE)
        verify()
        return charset.newDecoder().decode(ByteBuffer.wrap(read(start, (end - start).toInt()))).toString()
    }

    // Sequential scan of the piece table, including unsaved edits. Split on encoded
    // newlines so fold boundaries remain exact across BOMs, CRLF and buffer edges.
    fun scanLines(check: () -> Unit, visit: (String, Long, Long) -> Unit) {
        verify()
        val bytes = ByteArray(minOf(size - bom, LINE_BLOCK.toLong() + unit).toInt())
        val pending = java.io.ByteArrayOutputStream()
        var start = bom.toLong()
        var base = start
        channel().use { channel ->
            while (base < size) {
                check()
                val count = minOf(bytes.size.toLong(), size - base).toInt()
                root!!.read(channel, base, ByteBuffer.wrap(bytes, 0, count))
                fun code(i: Int): Int {
                    if (i + unit > count) return -1
                    val a = bytes[i].toInt() and 255
                    if (unit == 1) return a
                    val b = bytes[i + 1].toInt() and 255
                    return if (charset == Charsets.UTF_16LE) a or (b shl 8) else (a shl 8) or b
                }
                var from = 0
                var i = 0
                while (i + unit <= count && i < LINE_BLOCK) {
                    val c = code(i)
                    if (c != 13 && c != 10) { i += unit; continue }
                    val end = i + if (c == 13 && code(i + unit) == 10) unit * 2 else unit
                    val text = if (pending.size() == 0) String(bytes, from, i - from, charset) else {
                        pending.write(bytes, from, i - from)
                        pending.toString(charset).also { pending.reset() }
                    }
                    visit(text, start, base + end)
                    start = base + end
                    from = end
                    i = end
                }
                // A single minified line must not consume memory proportional to the file.
                if (pending.size() < FULL_ANALYSIS_LIMIT) pending.write(bytes, from, i - from)
                check(i > 0) { "Invalid text encoding" }
                base += i
            }
        }
        if (start < size) visit(pending.toString(charset), start, size)
        verify()
    }

    fun modified(row: Row) = root?.modified(row.offset, row.end) ?: true

    val encoding get() = Encoding(charset, bom)

    fun saveAs(output: Path, format: Encoding, newline: String?, caret: Long, options: SaveOptions = SaveOptions()): Long {
        if (format == encoding && newline == null && !options.active) {
            save(output)
            return caret
        }
        verify()
        var mapped = caret
        atomicWrite(output) { dest ->
            channel().use { source ->
                try {
                    mapped = transcode(root, source, dest, this, format, newline, caret, options)
                } catch (e: java.nio.charset.CharacterCodingException) {
                    throw java.io.IOException("无法无损转换到 ${format.label}，原文件未修改", e)
                }
            }
            verify()
        }
        return mapped
    }

    fun save(output: Path) {
        verify()
        atomicWrite(output) { dest ->
            channel().use { root?.write(it, dest) }
            verify()
        }
    }

    // The page reader only counts a bounded tail. A separate cancellable worker
    // fills missing checkpoints without blocking the next drag or wheel event.
    fun lineAtRow(offset: Long, checkActive: () -> Unit): Long {
        require(offset in bom.toLong()..size)
        verify()
        val result = countLines(offset, checkActive)
        verify()
        return result
    }

    private fun countLines(offset: Long, checkActive: () -> Unit): Long {
        val target = offset - bom
        val (start, initial) = lines.nearest(target)
        if (start == target) return initial
        var line = initial
        var pos = start
        val buffer = ByteBuffer.allocate(min(target - start, 8L * LINE_BLOCK).toInt() + unit)
        val bytes = buffer.array()
        val little = charset == Charsets.UTF_16LE
        fun code(i: Int): Int {
            val a = bytes[i].toInt() and 255
            if (unit == 1) return a
            val b = bytes[i + 1].toInt() and 255
            return if (little) a or (b shl 8) else (a shl 8) or b
        }
        channel().use { source ->
            while (pos < target) {
                checkActive()
                // Include the preceding code unit for CRLF split across blocks.
                val lookBehind = if (pos == 0L) 0 else unit
                val length = min(target - pos, 8L * LINE_BLOCK).toInt()
                buffer.clear().limit(length + lookBehind)
                root!!.read(source, bom + pos - lookBehind, buffer)
                var i = lookBehind
                var cr = lookBehind > 0 && code(0) == 13
                while (i < buffer.limit()) {
                    val end = minOf(i + LINE_BLOCK, buffer.limit())
                    while (i + unit <= end) {
                        val c = code(i)
                        if (c == 13 || c == 10 && !cr) line++
                        cr = c == 13
                        i += unit
                    }
                    if (i < end) i = end
                    if ((i - lookBehind) % LINE_BLOCK == 0) lines.append(pos + i - lookBehind, line)
                }
                pos += length
            }
        }
        return line
    }

    // Find boundaries in a fixed byte window. Never seek to the beginning of a long line.
    fun page(at: Long, contextRows: Int = ROWS): Page {
        verify()
        val limit = contextRows.coerceIn(1, ROWS)
        // Drag samples need only the viewport and a margin. Normal reads keep the full cache.
        val radius = min(RADIUS, 1024 + limit * 768)
        val target = at.coerceIn(bom.toLong(), size)
        val gbk = charset.name() == "GBK"
        val base = if (gbk && size <= 2L * RADIUS) 0L else ((target - radius).coerceAtLeast(bom.toLong()) / unit) * unit
        val count = min(size - base, 2L * (if (gbk) RADIUS else radius)).toInt()
        val bytes = read(base, count)
        fun code(i: Int): Int {
            if (i < 0 || i + unit > count) return -1
            val a = bytes[i].toInt() and 255
            if (unit == 1) return a
            val b = bytes[i + 1].toInt() and 255
            return if (charset == Charsets.UTF_16LE) a or (b shl 8) else (a shl 8) or b
        }
        fun newline(i: Int) = code(i - unit) == 10 || (code(i - unit) == 13 && code(i) != 10)
        // Track two-byte GBK characters before considering a display split.
        val trails = if (gbk) BooleanArray(count).also {
            var p = 0
            while (p < count) {
                if (code(p) in 129..254 && p + 1 < count) it[++p] = true
                p++
            }
        } else null
        // Absolute grid keeps virtual rows stable when adjacent reads overlap.
        fun boundary(i: Int): Boolean {
            if (newline(i)) return true
            val c = code(i)
            val delta = ((base + i) and 511L).toInt()
            if (delta > 3 || c == 10 || c == 13) return false
            // Limit even malformed byte runs, without splitting valid code points.
            if (trails != null) {
                if (trails[i] || delta > 1 || delta == 1 && !trails[i - 1]) return false
            } else if (unit == 1 && c in 128..191 && delta < 3) return false
            if (unit == 2 && c in 0xdc00..0xdfff && delta == 0) return false
            if (!gbk) for (step in unit..delta step unit) {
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
        val first = rows.first().offset
        val number = if (base == bom.toLong()) {
            var n = 1L
            var j = unit
            while (j <= first - base) {
                if (newline(j)) n++
                j += unit
            }
            n
        } else if (first - bom - lines.nearest(first - bom).first < 2L * LINE_BLOCK) {
            // Allow one checkpoint boundary plus a partial block so ordinary
            // forward scrolling can extend the index without a blank gutter.
            countLines(first) {}
        } else null
        return Page(rows, anchor, number)
    }

    // A very long logical line may span many viewport pages. Find its bounds
    // in fixed-size chunks without materializing the selected text.
    fun lineBounds(fragment: Row, checkActive: () -> Unit): Pair<Long, Long> {
        verify()
        val block = ByteBuffer.allocate(128 * 1024)
        if (charset == Charsets.UTF_16LE) block.order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun code(i: Int) = if (unit == 1) block.get(i).toInt() else block.getShort(i).toInt()
        var start = fragment.offset
        var end = fragment.end
        channel().use { source ->
            while (fragment.continued && start > bom) {
                checkActive()
                val count = min(block.capacity().toLong(), start - bom).toInt()
                block.clear().limit(count)
                root!!.read(source, start - count, block)
                var i = count
                while (i >= unit && code(i - unit) != 10 && code(i - unit) != 13) i -= unit
                start -= count - i
                if (i > 0) break
            }
            var cr = false
            forward@ while (fragment.delimiter.isEmpty() && end < size) {
                checkActive()
                block.clear().limit(min(block.capacity().toLong(), size - end).toInt())
                root!!.read(source, end, block)
                var i = 0
                while (i + unit <= block.limit()) {
                    val c = code(i)
                    if (cr && c != 10) break@forward
                    end += unit
                    if (c == 10) break@forward
                    cr = c == 13
                    i += unit
                }
                if (i < block.limit()) break
            }
        }
        verify()
        return start to end
    }

    fun offsetOfLine(line: Long, checkActive: () -> Unit): Long? {
        require(line > 0)
        verify()
        if (line == 1L) return bom.toLong()
        var remaining = line - 1
        var pos = bom.toLong()
        val block = ByteBuffer.allocate(256 * 1024)
        if (charset == Charsets.UTF_16LE) block.order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var cr = false
        channel().use { source ->
            while (pos < size) {
                checkActive()
                block.clear().limit(min(block.capacity().toLong(), size - pos).toInt())
                root!!.read(source, pos, block)
                block.flip()
                while (block.remaining() >= unit) {
                    val c = if (unit == 1) block.get().toInt() else block.short.toInt()
                    if (cr && c != 10 && --remaining == 0L) return pos
                    cr = c == 13
                    pos += unit
                    if (c == 10 && --remaining == 0L) return pos
                }
                if (block.hasRemaining()) break
            }
        }
        return if (cr && remaining == 1L) pos else null
    }

    fun find(query: String, from: Long, cancelled: () -> Boolean): Long? =
        search(query, from, false, cancelled)

    fun findPrevious(query: String, before: Long, cancelled: () -> Boolean): Long? =
        search(query, before, true, cancelled)

    private fun search(query: String, from: Long, backwards: Boolean, cancelled: () -> Boolean): Long? {
        require(query.isNotEmpty())
        val encoded = charset.newEncoder().encode(CharBuffer.wrap(query))
        val pattern = ByteArray(encoded.remaining()).also { encoded.get(it) }
        // GBK boundaries depend on preceding bytes. Scan it forwards and retain
        // the last match. UTF-8 and UTF-16 can start at the nearest block.
        val reverse = backwards && charset.name() != "GBK"
        if (reverse) pattern.reverse()
        var last: Long? = null
        val prefix = IntArray(pattern.size)
        var matched = 0
        for (i in 1 until pattern.size) {
            while (matched > 0 && pattern[i] != pattern[matched]) matched = prefix[matched - 1]
            if (pattern[i] == pattern[matched]) matched++
            prefix[i] = matched
        }
        verify()
        channel().use { channel ->
            val block = ByteBuffer.allocate(256 * 1024)
            // A GBK trail byte can itself match ASCII. Track character starts
            // in a ring so a candidate never triggers another page read.
            val starts = if (charset.name() == "GBK") BooleanArray(pattern.size) else null
            var trail = false
            var offset = if (starts == null) from.coerceIn(bom.toLong(), size) else 0L
            matched = 0
            val limit = if (backwards) from.coerceIn(bom.toLong(), size) else size
            while ((if (reverse) offset > bom else offset < limit) && !cancelled()) {
                block.clear()
                val available = if (reverse) offset - bom else limit - offset
                val n = min(block.capacity().toLong(), available).toInt()
                if (reverse) offset -= n
                block.limit(n)
                root!!.read(channel, offset, block)
                for (index in 0 until n) {
                    val i = if (reverse) n - 1 - index else index
                    val b = block.array()[i]
                    if (starts != null) {
                        starts[((offset + i) % pattern.size).toInt()] = !trail
                        trail = !trail && (b.toInt() and 255) in 129..254
                    }
                    while (matched > 0 && b != pattern[matched]) matched = prefix[matched - 1]
                    if (b == pattern[matched]) matched++
                    if (matched == pattern.size) {
                        val pos = if (reverse) offset + i else offset + i + 1 - matched
                        if ((backwards || pos >= from) && pos % unit == 0L &&
                            (starts == null || starts[(pos % pattern.size).toInt()])) {
                            if (!backwards || reverse) return pos
                            last = pos
                        }
                        matched = prefix[matched - 1]
                    }
                }
                if (!reverse) offset += n
            }
        }
        return if (cancelled()) null else last
    }
}

internal fun atomicWrite(output: Path, write: (FileChannel) -> Unit) {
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
