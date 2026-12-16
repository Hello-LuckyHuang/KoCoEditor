package com.helloluckyhuang.mytextediter.text

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ThreadLocalRandom

// Immutable implicit treap. A null buffer denotes an unchanged slice of the source
// file. Snapshots share subtrees, so undo and background readers need no file copies.
internal class Piece(
    val start: Long, val length: Long, val buffer: ByteArray? = null,
    private val left: Piece? = null, private val right: Piece? = null,
    private val priority: Int = ThreadLocalRandom.current().nextInt()
) {
    private val before: Long = left?.total ?: 0L
    val total: Long = before + length + (right?.total ?: 0L)

    private fun with(left: Piece? = this.left, right: Piece? = this.right) =
        Piece(start, length, buffer, left, right, priority)

    private fun split(at: Long): Pair<Piece?, Piece?> {
        if (at == 0L) return null to this
        if (at == total) return this to null
        if (at < before) {
            val (a, b) = left!!.split(at)
            return a to merge(b, with(left = null))
        }
        val n = at - before
        if (n > length) {
            val (a, b) = right!!.split(n - length)
            return merge(with(right = null), a) to b
        }
        if (n == 0L) return left to with(left = null)
        if (n == length) return with(right = null) to right
        return merge(left, Piece(start, n, buffer)) to merge(Piece(start + n, length - n, buffer), right)
    }

    private fun visit(from: Long, to: Long, action: (ByteArray?, Long, Long) -> Unit) {
        if (from < before) left?.visit(from, minOf(to, before), action)
        val lo = maxOf(0L, from - before)
        val hi = minOf(length, to - before)
        if (hi > lo) action(buffer, start + lo, hi - lo)
        val after = before + length
        if (to > after) right?.visit(maxOf(0L, from - after), to - after, action)
    }

    fun modified(from: Long, to: Long): Boolean {
        var changed = false
        var expected = if (from == 0L) 0L else -1L
        var skip = from > 0
        visit(maxOf(0L, from - 1), to) { data, pos, len ->
            if (data != null && (!skip || len > 1)) changed = true
            skip = false
            if (expected >= 0L && pos != expected) changed = true
            expected = if (data == null) pos + len else -1L
        }
        return changed
    }

    fun read(source: FileChannel?, offset: Long, dest: ByteBuffer) {
        visit(offset, offset + dest.remaining()) { data, pos, len ->
            if (data != null) dest.put(data, pos.toInt(), len.toInt())
            else {
                val limit = dest.limit()
                val start = dest.position()
                dest.limit(start + len.toInt())
                while (dest.hasRemaining()) {
                    check(checkNotNull(source).read(dest, pos + (dest.position() - start)) > 0) { "文件已改变，请重新打开" }
                }
                dest.limit(limit)
            }
        }
    }

    fun write(source: FileChannel?, dest: FileChannel) {
        val pending = ByteBuffer.allocate(64 * 1024)
        fun flush() {
            pending.flip()
            while (pending.hasRemaining()) dest.write(pending)
            pending.clear()
        }
        visit(0, total) { data, pos, len ->
            var at = pos
            while (at < pos + len) {
                val remaining = pos + len - at
                if (data == null) {
                    flush()
                    val n = checkNotNull(source).transferTo(at, minOf(16L shl 20, remaining), dest)
                    check(n > 0) { "无法复制原文件" }
                    at += n
                } else {
                    if (!pending.hasRemaining()) flush()
                    val n = minOf(remaining, pending.remaining().toLong()).toInt()
                    pending.put(data, at.toInt(), n)
                    at += n
                }
            }
        }
        flush()
    }

    companion object {
        private fun merge(a: Piece?, b: Piece?): Piece? = when {
            a == null -> b
            b == null -> a
            a.priority > b.priority -> a.with(right = merge(a.right, b))
            else -> b.with(left = merge(a, b.left))
        }

        fun replace(root: Piece?, from: Long, to: Long, bytes: ByteArray): Piece? {
            val (left, rest) = root?.split(from) ?: (null to null)
            val right = rest?.split(to - from)?.second
            val insert = if (bytes.isEmpty()) null else Piece(0, bytes.size.toLong(), bytes)
            return merge(merge(left, insert), right)
        }
    }
}
