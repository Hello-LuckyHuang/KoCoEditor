package com.helloluckyhuang.mytextediter.text

internal fun wordPart(cp: Int) = cp == '$'.code || (Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp))
