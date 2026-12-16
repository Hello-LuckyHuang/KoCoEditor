package com.helloluckyhuang.mytextediter.text

import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.Charset

internal data class Encoding(val charset: Charset, val bom: Int) {
    val label get() = charset.name() + if (bom == 3) " BOM" else ""
}

// Transcode a piece table in bounded chunks. Split only at the caret (a character
// boundary) so the output channel position also gives the new byte offset.
internal fun transcode(
    root: Piece?, source: FileChannel?, dest: FileChannel, file: TextFile,
    encoding: Encoding, newline: String?, caret: Long
): Long {
    val signature = when (encoding.bom) {
        3 -> byteArrayOf(-17, -69, -65)
        2 -> if (encoding.charset == Charsets.UTF_16LE) byteArrayOf(-1, -2) else byteArrayOf(-2, -1)
        else -> byteArrayOf()
    }
    val bom = ByteBuffer.wrap(signature)
    while (bom.hasRemaining()) dest.write(bom)
    val writer = OutputStreamWriter(Channels.newOutputStream(dest), encoding.charset.newEncoder()).buffered()
    var offset = file.bom.toLong()
    var cr = false
    val chars = CharArray(16384)
    fun writeUntil(limit: Long) {
        val input = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
            }

            override fun read(bytes: ByteArray, start: Int, length: Int): Int {
                if (length == 0) return 0
                val count = minOf(limit - offset, length.toLong()).toInt()
                if (count <= 0) return -1
                checkNotNull(root).read(source, offset, ByteBuffer.wrap(bytes, start, count))
                offset += count
                return count
            }
        }
        val reader = InputStreamReader(input, file.charset.newDecoder())
        while (true) {
            val count = reader.read(chars)
            if (count < 0) break
            var start = 0
            if (newline != null) for (i in 0 until count) {
                val c = chars[i]
                if (c == '\r' || c == '\n') {
                    writer.write(chars, start, i - start)
                    if (!cr || c != '\n') writer.write(newline)
                    start = i + 1
                }
                cr = c == '\r'
            }
            writer.write(chars, start, count - start)
        }
        writer.flush()
    }
    writeUntil(caret)
    val mapped = dest.position()
    writeUntil(file.size)
    return mapped
}
