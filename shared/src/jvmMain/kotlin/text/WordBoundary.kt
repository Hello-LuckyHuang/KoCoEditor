package com.helloluckyhuang.kocoeditor.text

import com.helloluckyhuang.kocoeditor.settings.Appearance

internal fun wordPart(cp: Int): Boolean {
    val custom = Appearance.current.separators
    if (custom.isNotEmpty()) return !Character.isWhitespace(cp) && (cp > 65535 || cp.toChar() !in custom)
    return cp == '$'.code || (Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp))
}
