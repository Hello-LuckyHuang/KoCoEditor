package com.helloluckyhuang.mytextediter.workspace

import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.text.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.Channels
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.*

private val drafts get() = sessionFile.resolveSibling("drafts")
internal const val DRAFT_LIMIT = 16L * 1024 * 1024

internal suspend fun Editor.storeDraft() {
    val file = doc.file
    val target = draftPath ?: drafts.resolve(UUID.randomUUID().toString() + ".draft")
    val caret = doc.caret
    val output = doc.outputEncoding
    val eol = doc.eol
    val language = doc.languageId
    withContext(Dispatchers.IO) {
        Files.createDirectories(drafts)
        val bytes = file.selectedText(file.bom.toLong(), file.size).toByteArray()
        atomicWrite(target) { channel ->
            val stream = DataOutputStream(Channels.newOutputStream(channel).buffered())
            stream.writeUTF(file.path?.toString().orEmpty())
            stream.writeUTF(file.identity)
            stream.writeUTF(file.charset.name())
            stream.writeInt(file.bom)
            stream.writeLong(caret)
            stream.writeUTF(output.charset.name())
            stream.writeInt(output.bom)
            stream.writeUTF(eol)
            stream.writeUTF(language)
            stream.writeInt(bytes.size)
            stream.write(bytes)
            stream.flush()
        }
    }
    draftPath = target
}

private data class Draft(val loaded: Loaded, val output: Encoding, val eol: String, val language: String)

private fun readDraft(path: Path) = DataInputStream(Files.newInputStream(path).buffered()).use { stream ->
    val original = stream.readUTF()
    val identity = stream.readUTF()
    fun encoding() = Encoding(Charset.forName(stream.readUTF()), stream.readInt())
    val input = encoding()
    val cursor = stream.readLong()
    val output = encoding()
    val eol = stream.readUTF()
    val language = stream.readUTF()
    val size = stream.readInt()
    require(size in 0..DRAFT_LIMIT * 4)
    val text = ByteArray(size).also(stream::readFully).toString(Charsets.UTF_8)
    // If the original has changed, recover into an untitled buffer instead of overwriting it.
    val base = original.takeIf { it.isNotEmpty() }?.let {
        runCatching { TextFile.open(Path.of(it), input) }.getOrNull()?.takeIf { file -> file.identity == identity }
    } ?: TextFile.empty()
    val file = base.replace(base.bom.toLong(), base.size, text)
    val at = if (file.encoding == input) cursor.coerceIn(file.bom.toLong(), file.size) else file.bom.toLong()
    Draft(Loaded(file, file.editorPage(at), at), output, eol, language)
}

internal suspend fun Workspace.restoreDrafts() {
    val files = withContext(Dispatchers.IO) {
        if (!Files.isDirectory(drafts)) emptyList()
        else Files.newDirectoryStream(drafts, "*.draft").use { it.toList() }
    }
    for (path in files) {
        try {
            val draft = withContext(Dispatchers.IO) { readDraft(path) }
            val file = draft.loaded.file.path
            val existing = tabs.firstOrNull { file != null && it.path == file }
            if (existing?.dirty == true) {
                message("另一份同名草稿仍保留在 $path")
                continue
            }
            val tab = existing?.also { it.install(draft.loaded) }
                ?: Editor(scope, draft.loaded, this).also { tabs.add(it) }
            tab.restoreDirty(path)
            tab.doc.outputEncoding = draft.output
            tab.doc.eol = draft.eol
            tab.doc.setLanguage(draft.language)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message("草稿未能恢复，已保留在 $path") }
    }
}
