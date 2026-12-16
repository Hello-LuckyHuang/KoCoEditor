package com.helloluckyhuang.mytextediter.text

import com.helloluckyhuang.mytextediter.language.lsp.LanguageServers
import com.helloluckyhuang.mytextediter.settings.Appearance
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private fun detectTool(language: String, fix: Boolean): List<String>? {
    val args = when {
        language == "python" && fix -> listOf("ruff", "check", "--fix-only", "--stdin-filename", "{file}", "-")
        fix -> return null
        language == "go" -> listOf("gofmt")
        language == "rust" -> listOf("rustfmt", "--emit", "stdout")
        language == "python" -> listOf("ruff", "format", "--stdin-filename", "{file}", "-")
        language in listOf("c", "cpp", "java") -> listOf("clang-format", "--assume-filename={file}")
        else -> return null
    }
    val executable = System.getenv("PATH").orEmpty().split(';').asSequence()
        .mapNotNull { runCatching { Path.of(it.trim().trim('"')).resolve(args.first() + ".exe") }.getOrNull() }
        .firstOrNull { it.isAbsolute && Files.isRegularFile(it) } ?: return null
    return listOf(executable.toString()) + args.drop(1)
}

// Never read executable paths from the opened project or from imported preferences.
private fun filter(text: String, args: List<String>, target: Path): String {
    val command = listOf(args.first()) + args.drop(1).map { it.replace("{file}", target.toString()) }
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        val write = CompletableFuture.runAsync { process.outputStream.use { it.write(text.toByteArray()) } }
        val read = CompletableFuture.supplyAsync { process.inputStream.use { it.readNBytes(8 * 1024 * 1024 + 1) } }
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "工具失败或超时："+args.first() }
        write.get(2, TimeUnit.SECONDS)
        val bytes = read.get(2, TimeUnit.SECONDS)
        require(bytes.size <= 8 * 1024 * 1024) { "工具输出过大" }
        val result = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require(result.isNotBlank() || text.isBlank()) { "工具返回空内容，原文件未修改" }
        return result
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}

internal fun TextFile.beforeSave(path: Path, language: String, cursor: Long, eol: String): Pair<TextFile, Long> {
    val prefs = Appearance.current
    if ((!prefs.formatSave && !prefs.fixSave) || size > FULL_ANALYSIS_LIMIT ||
        prefs.skipLanguages.split(',').any { it.trim() == language }) return this to cursor
    val tools = listOfNotNull(prefs.fixers.takeIf { prefs.fixSave }?.let { true to it },
        prefs.formatters.takeIf { prefs.formatSave }?.let { false to it }).mapNotNull { (fix, spec) ->
        val configured = if (spec.isBlank()) null else LanguageServers.parse(spec)[language]
        (configured ?: detectTool(language, fix))?.takeIf { it.isNotEmpty() }
    }
    if (tools.isEmpty()) return this to cursor
    val original = selectedText(bom.toLong(), size)
    val result = tools.fold(original) { text, args -> filter(text, args, path) }
        .replace(Regex("\\r\\n?|\\n"), eol)
    if (result == original) return this to cursor
    val prefix = selectedText(bom.toLong(), cursor).replace("\r\n", "\n").replace('\r', '\n')
    val line = prefix.count { it == '\n' }
    val column = prefix.substringAfterLast('\n').length
    var start = 0
    repeat(line) {
        if (start < result.length) {
            val end = result.indexOf(eol, start)
            start = if (end < 0) result.length else end + eol.length
        }
    }
    val end = result.indexOf(eol, start).takeIf { it >= 0 } ?: result.length
    val index = result.graphemeFloor(minOf(start + column, end))
    return replace(bom.toLong(), size, result) to (bom.toLong() + result.substring(0, index).toByteArray(charset).size)
}
