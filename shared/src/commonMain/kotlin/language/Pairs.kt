package com.helloluckyhuang.mytextediter.language


internal const val OPEN = "([{"
internal const val CLOSE = ")]}"
internal fun Char.partner() = CLOSE.getOrNull(OPEN.indexOf(this))

internal fun Char.quoteEnd(): Char? = when (this) {
    '"', '\'', '`' -> this
    '“' -> '”'
    '‘' -> '’'
    else -> null
}

internal fun String.escapedAt(column: Int): Boolean {
    var i = column
    while (i > 0 && this[i - 1] == '\\') i--
    return (column - i) % 2 == 1
}
