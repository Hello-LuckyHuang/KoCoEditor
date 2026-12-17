package com.helloluckyhuang.mytextediter.language

import com.helloluckyhuang.mytextediter.settings.Appearance
import java.nio.file.Path

internal fun languageOf(path: Path?): String {
    val settings = Appearance.current
    if (path == null) return settings.defaultLanguage.takeUnless { it == "纯文本" } ?: "plaintext"
    val ext = path.fileName?.toString()?.substringAfterLast('.', "")?.lowercase()
    settings.extensions.split(',').forEach { mapping ->
        if ('=' in mapping && mapping.substringBefore('=').trim().removePrefix(".").lowercase() == ext)
            return mapping.substringAfter('=').trim().lowercase()
    }
    return detect(path)
}

private fun detect(path: Path?): String = when (path?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase()) {
    "kt", "kts" -> "kotlin"
    "py", "pyi", "pyw" -> "python"
    "js", "mjs", "cjs" -> "javascript"
    "htm", "vue", "svelte" -> "html"
    "svg", "xhtml", "xsl", "xslt", "xsd", "xaml", "pom" -> "xml"
    "markdown", "mdx" -> "markdown"
    "jsx" -> "javascriptreact"
    "ts", "mts", "cts" -> "typescript"
    "tsx" -> "typescriptreact"
    "h", "c" -> "c"
    "cpp", "cc", "cxx", "hpp", "hxx" -> "cpp"
    "cs" -> "csharp"
    "rs" -> "rust"
    "ps1", "psm1" -> "powershell"
    "sh", "bash", "zsh" -> "shellscript"
    "yaml", "yml" -> "yaml"
    "java", "go", "json", "jsonc", "sql", "log", "toml", "ini", "lua", "php", "swift", "dart", "css", "html", "xml", "md" ->
        path.fileName.toString().substringAfterLast('.').lowercase().let { if (it == "md") "markdown" else it }
    else -> "plaintext"
}
