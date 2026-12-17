package com.helloluckyhuang.mytextediter.workspace

import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.*
import java.nio.ByteBuffer
import java.nio.file.*
import java.nio.file.StandardWatchEventKinds.*
import java.util.Properties
import kotlinx.coroutines.*

internal val sessionFile by lazy {
    Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), NAME, "workspace.properties")
}

private fun readSession(path: Path): Properties = Properties().apply {
    Files.newInputStream(path).use { load(it) }
}

internal fun writeSession(path: Path, data: Properties, preserveFolder: Boolean) {
    Files.createDirectories(path.parent)
    // A separate empty or file-only window must not clear the last project.
    if (preserveFolder && Files.isRegularFile(path)) {
        val previous = runCatching { readSession(path) }.getOrNull()
        previous?.stringPropertyNames()?.filter { it == "root" || it == "width" || it.startsWith("dir") }
            ?.forEach { data[it] = previous.getProperty(it) }
    }
    val bytes = java.io.ByteArrayOutputStream().apply { data.store(this, NAME) }.toByteArray()
    atomicWrite(path) { channel ->
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) channel.write(buffer)
    }
}

internal suspend fun Workspace.storeSession() {
    terminal.store()
    val dir = root
    val data = Properties()
    data["root"] = dir?.toString().orEmpty()
    data["width"] = width.toString()
    data["active"] = active?.path?.toString().orEmpty()
    val files = tabs.filter { it.path != null }
    data["count"] = files.size.toString()
    files.forEachIndexed { i, tab ->
        data["file$i"] = tab.path.toString()
        data["pin$i"] = tab.pinned.toString()
        data["cursor$i"] = tab.doc.caret.toString()
        data["offset$i"] = tab.doc.offset.toString()
    }
    tree.expanded.keys.forEachIndexed { i, p -> data["dir$i"] = p.toString() }
    val preserve = dir == null && !folderChanged
    withContext(Dispatchers.IO) { writeSession(sessionFile, data, preserve) }
}

internal fun Properties.savedFolder(): Path? = getProperty("root")?.takeIf { it.isNotBlank() }?.let {
    Path.of(it).toRealPath().also { dir -> require(Files.isDirectory(dir)) { "项目目录不可用：$dir" } }
}

private fun Workspace.applyFolder(data: Properties, folder: Path?) {
    useFolder(folder)
    width = data.getProperty("width")?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(205f, 480f) ?: width
    if (folder == null) return
    data.stringPropertyNames().filter { it.startsWith("dir") }
        .mapNotNull { runCatching { Path.of(data.getProperty(it)).normalize() }.getOrNull() }
        .filter { it != folder && it.startsWith(folder) }.sortedBy { it.nameCount }.forEach { tree.toggle(it) }
}

// Explorer launches keep the requested document and never restore unrelated tabs or drafts.
internal suspend fun Workspace.restoreStartupFolder() {
    if (!Appearance.current.restore || folderChanged) return
    val (data, folder) = withContext(Dispatchers.IO) {
        runCatching { readSession(sessionFile).let { it to it.savedFolder() } }.getOrNull()
    } ?: return
    if (folder != null && !folderChanged && !changing && Appearance.current.restore) applyFolder(data, folder)
}

internal fun Workspace.restoreSession(automatic: Boolean = false) {
    if (blocked) return
    changing = true
    scope.launch {
        try {
            if (automatic && !Appearance.current.restore) return@launch
            val (data, folder) = withContext(Dispatchers.IO) {
                require(Files.exists(sessionFile)) { "没有已保存的工作区" }
                val saved = readSession(sessionFile)
                saved to runCatching { saved.savedFolder() }
            }
            folder.exceptionOrNull()?.let { message("无法恢复项目目录：" + it.message.orEmpty()) }
            applyFolder(data, folder.getOrNull())
            val blank = active?.takeIf { it.path == null && !it.dirty && it.doc.file.size == 0L }
            repeat(data.getProperty("count").toInt()) { i ->
                val path = Path.of(data.getProperty("file$i"))
                if (tabs.none { it.path == path }) {
                    val loaded = withContext(Dispatchers.IO) {
                        runCatching {
                            val cursor = data.getProperty("cursor$i").toLong()
                            val offset = data.getProperty("offset$i").toLong()
                            val doc = loadDocument(path, offset)
                            val row = doc.page.rows[doc.page.index(cursor)]
                            val safe = if (cursor in row.offset..row.end && row.editable)
                                row.atColumn(row.text.graphemeFloor(row.column(cursor,doc.file.charset)),doc.file.charset)
                            else doc.page.rows[doc.page.anchor].offset
                            doc.copy(caret = safe)
                        }.getOrNull()
                    }
                    if (loaded != null) register(Editor(scope, loaded, this@restoreSession).apply {
                        pinned = data.getProperty("pin$i").toBoolean()
                    })
                }
            }
            changing = false
            if (blank != null && tabs.size > 1) { unregister(blank); blank.dispose() }
            (tabs.firstOrNull { it.path?.toString() == data.getProperty("active") } ?: tabs.firstOrNull())?.let(::activate)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (!automatic) message(e.message ?: "无法恢复工作区") }
        finally {
            if (automatic && isActive) {
                try { restoreDrafts() } catch (e: Exception) { message("读取草稿失败：" + e.message.orEmpty()) }
            }
            changing = false
            if (active == null && tabs.isNotEmpty()) activate(tabs.first())
            if (automatic && tabs.isEmpty() && root == null && Appearance.current.startPage == "新建文件") newTab()
        }
    }
}

internal fun Workspace.reload(tab: Editor) {
    val path = tab.path ?: return
    tab.confirmClose {
        scope.launch {
            val at = if (tab.path == path) tab.doc.offset else return@launch
            changing = true
            try {
                val data = withContext(Dispatchers.IO) { loadDocument(path, at) }
                tab.install(data)
            } catch (e: Exception) { message(e.message ?: "无法重新加载") }
            finally { changing = false }
        }
    }
}

// Only watch expanded folders and parents of open files. Poll stamps periodically
// as a fallback for network drives where notifications may not be delivered.
internal suspend fun Workspace.monitor() {
    val watcher = withContext(Dispatchers.IO) { runCatching { FileSystems.getDefault().newWatchService() }.getOrNull() }
    val keys = mutableMapOf<Path, WatchKey>()
    var tick = 0
    try {
        while (currentCoroutineContext().isActive) {
            delay(500)
            if (changing) continue
            val watched = tabs.mapNotNull { it.path?.parent }.toMutableSet()
            root?.let { watched.add(it); watched.addAll(tree.expanded.keys) }
            val files = tabs.filter { it.path != null && !it.busy && !it.external }.associateWith { it.doc.file }
            val changed = mutableSetOf<Path>()
            val stale = withContext(Dispatchers.IO) {
                if (watcher != null) {
                    keys.keys.filterNot { it in watched }.forEach { keys.remove(it)?.cancel() }
                    for (dir in watched - keys.keys) {
                        val key = runCatching { dir.register(watcher, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY) }.getOrNull()
                        if (key != null) keys[dir] = key
                    }
                    while (true) {
                        val key = watcher.poll() ?: break
                        val dir = key.watchable() as Path
                        if (key.pollEvents().isNotEmpty()) changed.add(dir)
                        if (!key.reset()) keys.remove(dir, key)
                    }
                }
                val periodic = tick++ % 6 == 0
                files.filterValues { (periodic || it.path?.parent in changed) && !it.unchanged() }
            }
            if (changing) continue
            if (root != null) changed.forEach { tree.load(it) }
            stale.forEach { (tab, file) -> if (tab.doc.file === file && !tab.busy) tab.external = true }
        }
    } finally { watcher?.close() }
}
