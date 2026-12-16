package com.helloluckyhuang.mytextediter.text

import java.nio.charset.Charset

// Screen columns are UTF-16 indices within one bounded display row. Document
// positions are byte offsets; never split surrogate pairs or a CRLF delimiter.
internal fun Row.atColumn(column: Int, codec: Charset): Long =
    offset + text.substring(0, column).toByteArray(codec).size

internal fun Row.column(at: Long, codec: Charset): Int {
    if (at <= offset) return 0
    if (at >= end || !editable) return text.length
    if (codec.name() == "GBK") {
        val raw = text.toByteArray(codec)
        return String(raw, 0, minOf(raw.size, (at - offset).toInt()), codec).length
    }
    if (codec != Charsets.UTF_8) return ((at - offset) / 2).toInt().coerceAtMost(text.length)
    var remaining = at - offset
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        remaining -= when {
            cp < 128 -> 1
            cp < 2048 -> 2
            cp < 65536 -> 3
            else -> 4
        }
        if (remaining < 0) break
        i += Character.charCount(cp)
    }
    return i
}
