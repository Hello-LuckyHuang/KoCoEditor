package com.helloluckyhuang.mytextediter.text

import com.helloluckyhuang.mytextediter.settings.Appearance
import java.nio.file.Files
import java.nio.file.Path

internal data class SaveOptions(val trim: Boolean = false, val append: String? = null) {
    val active get() = trim || append != null
}

// Read only the two whitespace properties, never commands from the project.
internal fun saveOptions(path: Path, language: String, eol: String): SaveOptions {
    val settings = Appearance.current
    val target = path.toAbsolutePath().normalize()
    val values = mutableMapOf<String, Boolean>()
    for (dir in generateSequence(target.parent) { it.parent }) {
        val config = dir.resolve(".editorconfig")
        if (!Files.isRegularFile(config) || Files.size(config) > 256 * 1024) continue
        var root = false
        var section = false
        var matching = false
        val local = mutableMapOf<String, Boolean>()
        Files.newBufferedReader(config).useLines { lines ->
            for (raw in lines) {
                val line = raw.removePrefix("\uFEFF").trim()
                if (line.isBlank() || line.startsWith('#') || line.startsWith(';')) continue
                if (line.startsWith('[') && line.endsWith(']')) {
                    section = true
                    val pattern = line.drop(1).dropLast(1)
                    val relative = if ('/' in pattern) dir.relativize(target) else target.fileName
                    val glob = pattern.removePrefix("/").replace("/", java.io.File.separator.repeat(2))
                    matching = runCatching {
                        target.fileSystem.getPathMatcher("glob:$glob").matches(relative)
                    }.getOrDefault(false)
                } else {
                    val key = line.substringBefore('=').trim().lowercase()
                    val value = line.substringAfter('=', "").trim().lowercase()
                    if (!section && key == "root") root = value == "true"
                    if (matching && (key == "trim_trailing_whitespace" || key == "insert_final_newline")) {
                        value.toBooleanStrictOrNull()?.let { local[key] = it }
                    }
                }
            }
        }
        local.forEach { (key, value) -> values.putIfAbsent(key, value) }
        if (root || values.size == 2) break
    }
    val markdown = language == "markdown" || target.fileName.toString().substringAfterLast('.').lowercase() in setOf("md", "markdown", "mdx")
    return SaveOptions(values["trim_trailing_whitespace"] ?: (settings.trim && !markdown),
        eol.takeIf { values["insert_final_newline"] ?: settings.finalLine })
}
