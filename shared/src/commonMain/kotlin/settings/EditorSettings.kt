package com.helloluckyhuang.mytextediter.settings

internal const val MIN_SIZE = 10
internal const val MAX_SIZE = 36
internal const val DEFAULT_FONT = "Consolas"

internal data class EditorSettings(val font: String = DEFAULT_FONT, val size: Int = 16, val wrap: Boolean = false,
    val pairs: Boolean = true, val sticky: Boolean = true, val guides: Boolean = true,
    val occurrences: Boolean = true, val selection: Boolean = true, val rainbow: Boolean = true,
    val showWhitespace: Boolean = false
)
