package com.helloluckyhuang.mytextediter.settings

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.text.atomicWrite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

internal object Appearance {
    private val path = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), NAME, "settings.properties")
    var current by mutableStateOf(load())
        private set

    private fun load(): EditorSettings = runCatching {
        val p = Properties()
        Files.newInputStream(path).use { p.load(it) }
        EditorSettings(
            p.getProperty("font")?.takeIf { it.isNotBlank() } ?: DEFAULT_FONT,
            p.getProperty("size")?.toIntOrNull()?.takeIf { it in MIN_SIZE..MAX_SIZE } ?: 16,
            p.getProperty("wrap").toBoolean(),
            p.getProperty("pairs", "true").toBoolean(),
            p.getProperty("sticky", "true").toBoolean(),
            p.getProperty("guides", "true").toBoolean(),
            p.getProperty("occurrences", "true").toBoolean(),
            p.getProperty("selection", "true").toBoolean(),
            p.getProperty("rainbow", "true").toBoolean(),
            p.getProperty("showWhitespace", "false").toBoolean()
        )
    }.getOrDefault(EditorSettings())

    suspend fun save(value: EditorSettings) {
        withContext(Dispatchers.IO) {
            val p = Properties().apply {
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
        current = value
    }
}
