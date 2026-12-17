package com.helloluckyhuang.mytextediter.terminal

import com.helloluckyhuang.mytextediter.settings.EditorSettings
import java.nio.file.Files
import java.nio.file.Path

internal data class TerminalProfile(val shell: Shell, val command: List<String>? = null) {
    val label get() = command?.first()?.let { Path.of(it).fileName.toString().substringBeforeLast('.') } ?: shell.label
}

internal fun terminalProfile(value: String): TerminalProfile {
    val raw = value.trim()
    if (raw.isEmpty() || raw == "系统默认") {
        val system = System.getenv("ComSpec")?.trim('"')
        return if (system.isNullOrBlank() || system.endsWith("\\cmd.exe", true)) TerminalProfile(Shell.Cmd)
        else TerminalProfile(Shell.Cmd, listOf(system))
    }
    Shell.entries.firstOrNull { it.label.equals(raw, true) }?.let { return TerminalProfile(it) }
    val args = mutableListOf<String>()
    val token = StringBuilder()
    var quoted = false
    var started = false
    for (c in raw) {
        if (!quoted && c.isWhitespace()) {
            if (started) args.add(token.toString())
            token.clear()
            started = false
        } else {
            started = true
            if (c == '"') quoted = !quoted else token.append(c)
        }
    }
    require(!quoted) { "默认 Shell 的双引号未闭合" }
    if (started) args.add(token.toString())
    require(Path.of(args.first()).isAbsolute) { "请填写 Shell 的绝对路径，或输入 PowerShell、CMD、Git Bash" }
    return TerminalProfile(Shell.Cmd, args)
}

internal fun terminalDirectory(value: String): Path {
    val path = value.trim().trim('"')
    return Path.of(if (path.isEmpty() || path == "用户主目录" || path == "~") System.getProperty("user.home") else path)
}

internal fun validateTerminalSettings(settings: EditorSettings) {
    terminalProfile(settings.terminalShell).command?.let {
        require(Files.isRegularFile(Path.of(it.first()))) { "未找到 Shell 程序，含空格的路径请加双引号" }
    }
    val dir = terminalDirectory(settings.terminalDirectory)
    require(dir.isAbsolute && Files.isDirectory(dir)) { "终端启动目录必须是存在的绝对路径" }
    val font = settings.terminalFont.trim().trim('"')
    if ('\\' in font || '/' in font) {
        require(Path.of(font).isAbsolute && Files.isRegularFile(Path.of(font))) { "未找到终端字体文件" }
        require(runCatching { java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, java.io.File(font)) }.isSuccess) {
            "终端字体文件无效，请使用 TTF 或 OTF 字体"
        }
    }
    require(settings.terminalSize.toIntOrNull() in 8..32) { "终端字号应为 8–32" }
    require(settings.terminalWeight == "跟随编辑器" || settings.terminalWeight.toIntOrNull() in 100..900) {
        "终端字重应为 100–900"
    }
}
