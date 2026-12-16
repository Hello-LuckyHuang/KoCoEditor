package com.helloluckyhuang.mytextediter.editor

internal data class TextEdit(val from: Long, val to: Long, val delta: Long) {
    fun map(at: Long): Long? = when {
        at < from -> at
        at >= to -> at + delta
        else -> null
    }
    fun inverse() = TextEdit(from, to + delta, -delta)
}
