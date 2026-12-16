package com.helloluckyhuang.mytextediter.text

import com.helloluckyhuang.mytextediter.settings.Appearance

internal fun wordPart(cp: Int): Boolean {
    val custom = Appearance.current.separators
    if (custom.isNotEmpty()) return !Character.isWhitespace(cp) && (cp > 65535 || cp.toChar() !in custom)
    return cp == '$'.code || (Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp))
}
