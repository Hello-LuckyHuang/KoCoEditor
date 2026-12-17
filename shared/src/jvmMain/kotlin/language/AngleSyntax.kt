package com.helloluckyhuang.mytextediter.language

// '<' and '>' also denote operators. Keep the typing rules for ordinary
// brackets separate from this conservative, language-specific recognition.
internal object AngleSyntax {
    val genericLanguages = setOf("java", "kotlin", "typescript", "typescriptreact", "cpp", "csharp", "rust", "swift", "dart")
    private val declarations = setOf("fun", "impl", "template", "public", "private", "protected", "static", "override", "function")
    private val types = setOf("int", "byte", "char", "string", "bool", "long", "double", "float", "void", "short",
        "unsigned", "signed", "const", "typename", "class", "out", "in", "number", "boolean", "any", "unknown", "str", "usize", "isize")

    fun generic(text: String, i: Int): Boolean {
        val before = text.getOrNull(i - 1)
        val after = text.getOrNull(i + 1)
        if (before == '<' || after == '=' || after == '<' || after == '/') return false
        var end = i
        while (end > 0 && text[end - 1].isWhitespace()) end--
        var start = end
        while (start > 0 && text[start - 1].isJavaIdentifierPart()) start--
        val name = text.substring(start, end)
        val declaration = name in declarations
        val qualified = start >= 2 && text.startsWith("::", start - 2)
        if (end != i && end != 0 && !declaration && !qualified) return false
        if (name.isEmpty() && !qualified && before != '.' && end != 0) return false
        if (name.firstOrNull()?.isDigit() == true) return false
        var j = i + 1
        while (j < text.length && text[j].isWhitespace()) j++
        if (j == text.length) return name.isNotEmpty() || qualified
        val first = text[j]
        if (first in "?>&[('*") return true
        if (!first.isJavaIdentifierStart()) return false
        if (first.isUpperCase() || declaration || qualified || name.firstOrNull()?.isUpperCase() == true) return true
        val a = j
        while (j < text.length && text[j].isJavaIdentifierPart()) j++
        return text.substring(a, j) in types || text.startsWith("::", j) || text.getOrNull(j) == '<'
    }
}
