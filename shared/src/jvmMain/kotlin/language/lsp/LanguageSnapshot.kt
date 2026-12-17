package com.helloluckyhuang.mytextediter.language.lsp

import com.helloluckyhuang.mytextediter.editor.analysis.Block
import com.helloluckyhuang.mytextediter.editor.analysis.FoldKind
import org.eclipse.lsp4j.FoldingRange
import com.helloluckyhuang.mytextediter.text.FULL_ANALYSIS_LIMIT
import com.helloluckyhuang.mytextediter.text.TextFile
import com.helloluckyhuang.mytextediter.text.wordPart
import org.eclipse.lsp4j.Position

// Conversion belongs to the LSP boundary, never to viewport rendering. Only a
// live language service creates this bounded map between bytes and UTF-16.
internal class LanguageSnapshot(val file: TextFile) {
    init { require(file.size <= FULL_ANALYSIS_LIMIT) }
    private val raw = file.selectedText(file.bom.toLong(), file.size)
    val text = raw.replace("\r\n", "\n").replace('\r', '\n')
    private val offsets = IntArray(text.length + 1)
    private val lines = ArrayList<Int>()

    init {
        lines.add(0)
        var n = file.bom
        var j = 0
        val two = file.bom == 2
        val utf8 = file.charset == Charsets.UTF_8
        for (i in raw.indices) {
            val c = raw[i]
            offsets[j] = n
            n += when {
                two -> 2
                c.code < 128 -> 1
                !utf8 -> c.toString().toByteArray(file.charset).size
                c.isHighSurrogate() -> 4
                c.isLowSurrogate() -> 0
                c.code < 2048 -> 2
                else -> 3
            }
            if (c == '\r' && raw.getOrNull(i + 1) == '\n') {
                continue
            }
            if (c == '\n' && raw.getOrNull(i - 1) == '\r') offsets[j] -= if (two) 2 else 1
            j++
            if (c == '\n' || c == '\r') lines.add(j)
        }
        offsets[j] = n
    }

    fun fold(range: FoldingRange): Pair<Block, Int>? {
        val start = range.startLine
        val end = range.endLine
        if (start !in lines.indices || end !in lines.indices || start >= end) return null
        val body = lines[start + 1]
        val stop = lines.getOrNull(end + 1) ?: text.length
        if (body >= stop) return null
        val kind = when (range.kind) {
            "comment" -> FoldKind.Comment
            "imports" -> FoldKind.Imports
            "region" -> FoldKind.Region
            else -> FoldKind.Code
        }
        val title = text.substring(lines[start], minOf(body - 1, lines[start] + 512))
        return Block(byteAt(lines[start]), byteAt(body), byteAt(stop), end - start, title, kind) to start
    }

    fun index(byte: Long): Int {
        var a = 0
        var b = offsets.size
        while (a < b) {
            val mid = (a + b) ushr 1
            if (offsets[mid] <= byte) a = mid + 1 else b = mid
        }
        return maxOf(0, a - 1)
    }

    fun symbolPosition(at: Long): Position {
        var column = index(at)
        // The caret at the right edge still identifies the preceding token.
        if (column > 0 && (column == text.length || !wordPart(text.codePointAt(column)))) {
            column = text.offsetByCodePoints(column, -1)
        }
        val line = lines.binarySearch(column).let { if (it < 0) -it - 2 else it }
        return Position(line, column - lines[line])
    }

    fun byteAt(index: Int) = offsets[index.coerceIn(0, text.length)].toLong()
    fun byteAt(pos: Position): Long {
        val row = pos.line.coerceIn(lines.indices)
        val start = lines[row]
        val end = lines.getOrNull(row + 1)?.minus(1) ?: text.length
        return byteAt(start + pos.character.coerceIn(0, end - start))
    }
}
