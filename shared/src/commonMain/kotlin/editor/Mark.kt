package com.helloluckyhuang.kocoeditor.editor

internal data class Mark(val start: Long, val end: Long, val color: Int, val message: String = "")
