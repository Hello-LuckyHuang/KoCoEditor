package com.helloluckyhuang.mytextediter.settings

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.text.atomicWrite
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object Appearance {
    private val retiredOptions = setOf("proxy", "icon", "systemTitle", "smooth", "httpSide", "outline", "outlinePlace")
    private val path = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), NAME, "settings.properties")
    var current by mutableStateOf(load())
        private set

    fun duration(ms: Int) = when (current.motion) {
        "关" -> 0
        "跟随系统" -> if (java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("win.animation") == false) 0 else ms
        else -> ms
    }

    private val boundsFile = path.resolveSibling("bounds.txt")
    fun bounds() = runCatching {
        val (x, y, w, h) = Files.readString(boundsFile).split(",").map(String::toInt)
        require(w in 420..20000 && h in 280..20000)
        java.awt.Rectangle(x, y, w, h).takeIf {
            java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { screen ->
                screen.defaultConfiguration.bounds.intersects(x.toDouble(), y.toDouble(), w.toDouble(), 32.0)
            }
        }
    }.getOrNull()

    fun saveBounds(rect: java.awt.Rectangle) {
        try {
            Files.createDirectories(boundsFile.parent)
            Files.writeString(boundsFile, listOf(rect.x, rect.y, rect.width, rect.height).joinToString(","))
        } catch (_: java.io.IOException) { /* The window can still close. */ }
    }

    private fun load() = runCatching { read(path) }.getOrDefault(EditorSettings())

    fun read(path: Path): EditorSettings {
        require(Files.size(path) <= 1024 * 1024) { "设置文件过大" }
        val p = Properties()
        Files.newInputStream(path).use { p.load(it) }
        // Properties inherits Hashtable.contains, so Kotlin's "in" checks values.
        require(p.containsKey("font") && p.containsKey("size")) { "无法识别设置文件" }
        return EditorSettings(
            p.getProperty("font")?.takeIf { it.isNotBlank() } ?: DEFAULT_FONT,
            p.getProperty("size")?.toIntOrNull()?.takeIf { it in MIN_SIZE..MAX_SIZE } ?: 12,
            p.getProperty("wrap").toBoolean(),
            p.getProperty("pairs", "true").toBoolean(),
            p.getProperty("sticky", "true").toBoolean(),
            p.getProperty("guides", "true").toBoolean(),
            p.getProperty("occurrences", "true").toBoolean(),
            p.getProperty("selection", "true").toBoolean(),
            p.getProperty("rainbow", "true").toBoolean(),
            p.getProperty("showWhitespace", "false").toBoolean(),
            p.stringPropertyNames().filter { it.startsWith("option.") }
                .associate { it.removePrefix("option.") to p.getProperty(it) } - retiredOptions
        )
    }

    suspend fun save(value: EditorSettings, backup: Boolean = false) {
        if (backup) export(path.resolveSibling("settings.backup.properties"), current)
        export(path, value)
        current = value
    }

    suspend fun export(path: Path, value: EditorSettings) {
        withContext(Dispatchers.IO) {
            val p = Properties().apply {
                value.extra.forEach { (key, v) -> setProperty("option.$key", v) }
                setProperty("font", value.font)
                setProperty("size", value.size.toString())
                setProperty("wrap", value.wrap.toString())
                setProperty("pairs", value.pairs.toString())
                setProperty("sticky", value.sticky.toString())
                setProperty("guides", value.guides.toString())
                setProperty("occurrences", value.occurrences.toString())
                setProperty("selection", value.selection.toString())
                setProperty("rainbow", value.rainbow.toString())
                setProperty("showWhitespace", value.showWhitespace.toString())
            }
            val out = ByteArrayOutputStream()
            p.store(out, NAME)
            Files.createDirectories(path.parent)
            atomicWrite(path) { file ->
                val bytes = ByteBuffer.wrap(out.toByteArray())
                while (bytes.hasRemaining()) file.write(bytes)
            }
        }
    }
}
