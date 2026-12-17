package com.helloluckyhuang.mytextediter.terminal

import com.helloluckyhuang.mytextediter.text.atomicWrite
import com.helloluckyhuang.mytextediter.workspace.sessionFile
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

internal data class TerminalOutput(val label: String, val lines: List<String>)

internal class TerminalHistory(private val directory: Path = sessionFile.resolveSibling("terminals")) {
    private fun file(root: Path): Path {
        val key = root.toAbsolutePath().normalize().toString().lowercase().toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(key)
        return directory.resolve(HexFormat.of().formatHex(hash) + ".properties")
    }

    fun save(root: Path, outputs: List<TerminalOutput>) {
        val target = file(root)
        if (outputs.isEmpty()) {
            Files.deleteIfExists(target)
            return
        }
        val data = Properties()
        data["count"] = outputs.size.toString()
        outputs.forEachIndexed { index, output ->
            data["name$index"] = output.label
            data["text$index"] = output.lines.joinToString("\n")
        }
        Files.createDirectories(directory)
        val bytes = ByteArrayOutputStream().apply { data.store(this, null) }.toByteArray()
        atomicWrite(target) { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
    }

    fun read(root: Path): List<TerminalOutput> {
        val target = file(root)
        if (!Files.isRegularFile(target)) return emptyList()
        val data = Properties()
        Files.newInputStream(target).use { data.load(it) }
        val count = data.getProperty("count")?.toIntOrNull()?.coerceIn(0, data.size / 2) ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val text = data.getProperty("text$index") ?: return@mapNotNull null
            TerminalOutput(data.getProperty("name$index", "终端"), text.lines().takeLast(300))
        }
    }
}
