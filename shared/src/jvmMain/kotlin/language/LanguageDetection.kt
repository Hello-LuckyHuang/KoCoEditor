package com.helloluckyhuang.mytextediter.language

import java.nio.file.Path

internal fun languageOf(path: Path?): String = when (path?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase()) {
    "kt", "kts" -> "kotlin"
    "py", "pyi", "pyw" -> "python"
    "js", "mjs", "cjs" -> "javascript"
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
