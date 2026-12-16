package com.helloluckyhuang.mytextediter.workspace

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.app.loadDocument
import com.helloluckyhuang.mytextediter.settings.Appearance
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.name
import kotlinx.coroutines.*

internal data class Node(val path: Path, val directory: Boolean, val depth: Int, val bytes: Long = 0, val modified: Long = 0, val label: String = path.name)
internal enum class Operation(val label: String) {
    File("新建文件"), Folder("新建文件夹"), Rename("重命名"), Trash("移到回收站")
}

internal class FileTree(private val ws: Workspace) {
    val expanded = mutableStateMapOf<Path, Boolean>()
    private val children = mutableStateMapOf<Path, List<Node>>()
    private val loading = mutableMapOf<Path, Job>()
    var selected by mutableStateOf(setOf<Path>())
    var anchor by mutableStateOf<Path?>(null)
    var operation by mutableStateOf<Operation?>(null)
    var hidden by mutableStateOf(false)
    var error by mutableStateOf("")
    private var buffer = listOf<Path>()
    private var cut = false
    val canPaste get() = buffer.isNotEmpty()

    val rows by derivedStateOf {
        val result = ArrayList<Node>()
        fun visit(folder: Path) {
            for (node in children[folder].orEmpty()) {
                result.add(node)
                if (expanded[node.path] == true) visit(node.path)
            }
        }
        ws.root?.let { visit(it) }
        result
    }

    fun reset(root: Path?) {
        loading.values.forEach { it.cancel() }
        loading.clear()
        children.clear()
        expanded.clear()
        selected = emptySet()
        anchor = null
        buffer = emptyList()
        operation = null
        error = ""
        if (root != null) load(root)
    }

    fun refresh() {
        ws.root?.let { load(it) }
        expanded.keys.toList().forEach(::load)
    }

    fun load(dir: Path) {
        val base = ws.root ?: return
        if (dir != base && expanded[dir] != true) return
        error = ""
        val showAll = hidden
        loading.remove(dir)?.cancel()
        loading[dir] = ws.scope.launch {
            try {
                val entries = withContext(Dispatchers.IO) {
                    require(dir.toRealPath() == dir && dir.startsWith(base)) { "不展开链接目录" }
                    val level = dir.nameCount - base.nameCount
                    val prefs = Appearance.current
                    val excluded = prefs.exclusions.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { Rule(base, it) }
                    val byName = String.CASE_INSENSITIVE_ORDER
                    val order = compareByDescending<Node> { it.directory }
                    val sorted = when (prefs.sorting) {
                        "修改时间" -> order.thenByDescending { it.modified }
                        "大小" -> order.thenByDescending { it.bytes }
                        "扩展名" -> order.thenBy(byName) { it.path.name.substringAfterLast('.', "") }
                        else -> order
                    }
                    Files.newDirectoryStream(dir).use { stream ->
                        stream.mapNotNull { p ->
                            ensureActive()
                            if (!showAll && (p.name.startsWith('.') || runCatching { Files.isHidden(p) }.getOrDefault(false))) null
                            else {
                                val attr = runCatching { Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull()
                                val folder = attr?.isDirectory == true && !attr.isSymbolicLink
                                if (excluded.lastOrNull { it.matches(p, folder) }?.negated == false) null
                                else Node(p, folder, level, attr?.size() ?: 0, attr?.lastModifiedTime()?.toMillis() ?: 0)
                            }
                        }.sortedWith(sorted.thenBy(byName) { it.path.name })
                    }
                }
                val removed = children[dir].orEmpty().map { it.path }.toSet() - entries.map { it.path }.toSet()
                if (removed.isNotEmpty()) {
                    for (gone in removed) if (gone in expanded) collapse(gone)
                    selected = selected - removed
                }
                children[dir] = entries
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "读取目录失败" }
            finally { if (loading[dir] === coroutineContext[Job]) loading.remove(dir) }
        }
    }

    fun collapse(dir: Path) {
        for (path in expanded.keys.filter { it.startsWith(dir) }) {
            expanded.remove(path)
            loading.remove(path)?.cancel()
            children.remove(path)
        }
    }

    fun toggle(dir: Path) {
        if (dir in expanded) collapse(dir) else { expanded[dir] = true; load(dir) }
    }

    fun reveal(file: Path) {
        val root = ws.root ?: return
        if (file == root || !file.startsWith(root)) return
        var parent = file.parent
        while (parent != null && parent != root) {
            if (parent !in expanded) toggle(parent)
            parent = parent.parent
        }
        selected = setOf(file)
        anchor = file
    }

    fun select(path: Path, ctrl: Boolean, shift: Boolean) {
        val a = rows.indexOfFirst { it.path == anchor }
        val b = rows.indexOfFirst { it.path == path }
        selected = when {
            shift && a >= 0 && b >= 0 -> rows.subList(minOf(a,b), maxOf(a,b)+1).map { it.path }.toSet()
            ctrl -> if (path in selected) selected - path else selected + path
            else -> setOf(path)
        }
        if (!shift) anchor = path
    }

    fun system(path: Path, command: String) {
        ws.scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val windows = Path.of(System.getenv("SystemRoot"))
                    val builder = when (command) {
                        "reveal" -> ProcessBuilder(windows.resolve("explorer.exe").toString(), "/select,", path.toString())
                        "terminal" -> ProcessBuilder(windows.resolve("System32/cmd.exe").toString(), "/d", "/c", "start", windows.resolve("System32/cmd.exe").toString(), "/d")
                            .directory((if (Files.isDirectory(path)) path else path.parent).toFile())
                        "open" -> ProcessBuilder(windows.resolve("System32/WindowsPowerShell/v1.0/powershell.exe").toString(),
                            "-NoProfile","-NonInteractive","-WindowStyle","Hidden","-Command","Invoke-Item -LiteralPath \$env:MTE_ITEM")
                            .apply { environment()["MTE_ITEM"] = path.toString() }
                        else -> null
                    }
                    if (builder != null) { builder.start(); null }
                    else {
                        val info = Files.readAttributes(path,BasicFileAttributes::class.java)
                        listOf(path.toString(),if (info.isDirectory) "文件夹" else "${info.size()} 字节",
                            "修改时间  ${java.util.Date(info.lastModifiedTime().toMillis())}").joinToString("\n")
                    }
                }
                if (result != null) ws.message(result)
            } catch (e: Exception) { ws.message(e.message ?: "系统操作失败") }
        }
    }

    fun topLevel(): List<Path> {
        val paths = selected
        return paths.filter { path -> generateSequence(path.parent) { it.parent }.none { it in paths } }
    }
    fun copy(move: Boolean) { buffer = topLevel(); cut = move }
    fun destination(): Path? {
        val p = selected.singleOrNull() ?: return ws.root
        return if (rows.any { it.path == p && it.directory }) p else p.parent
    }

    fun forgetRemoved(paths: Collection<Path>) {
        fun removed(p: Path) = paths.any { p.startsWith(it) }
        paths.forEach(::collapse)
        selected = selected.filterNot(::removed).toSet()
        if (anchor?.let(::removed) == true) anchor = null
        buffer = buffer.filterNot(::removed)
    }

    fun perform(op: Operation, name: String, paths: List<Path> = topLevel()) {
        val dir = destination() ?: return
        if (!dir.startsWith(ws.root ?: return)) return
        if (op != Operation.Trash && (name.isBlank() || name in listOf(".","..") ||
            name.any { it in "\\/:*?\"<>|" } || name.endsWith('.') || name.endsWith(' '))) {
            ws.message("请输入有效的单个文件名")
            return
        }
        when (op) {
            Operation.File, Operation.Folder -> {
                val p = dir.resolve(name)
                runOperation(emptyList(), false, {
                    require(dir.toRealPath() == dir)
                    if (op == Operation.File) Files.createFile(p) else Files.createDirectory(p)
                }) {
                    reveal(p)
                    if (op == Operation.File) ws.open(p)
                }
            }
            Operation.Rename -> paths.singleOrNull()?.let { p -> relocate(mapOf(p to p.resolveSibling(name)), true) }
            Operation.Trash -> ws.moveToTrash(paths)
        }
    }

    fun paste(dir: Path, dragging: Boolean = false, move: Boolean = cut) {
        val paths = if (dragging) topLevel() else buffer
        if (paths.isEmpty()) return
        val pairs = paths.associateWith {
            if (!move && it.parent == dir) {
                val dot = it.name.lastIndexOf('.').takeIf { n -> n > 0 } ?: it.name.length
                dir.resolve(it.name.take(dot) + " - 副本" + it.name.drop(dot))
            } else dir.resolve(it.fileName)
        }
        if (pairs.values.distinct().size != pairs.size || paths.any { dir.startsWith(it) }) {
            ws.message("目标文件重名或位于源目录内")
            return
        }
        relocate(pairs, move)
    }

    private fun relocate(pairs: Map<Path,Path>, move: Boolean) {
        runOperation(pairs.keys.toList(), move, {
            for ((from,to) in pairs) {
                require(!Files.exists(to, LinkOption.NOFOLLOW_LINKS)) { "目标已存在：$to" }
                require(!to.startsWith(from)) { "无法移入自身" }
            }
            for ((from,to) in pairs) {
                if (move) Files.move(from, to) else copyTree(from, to)
            }
        }, pairs) {
            if (move) buffer = emptyList()
            pairs.values.firstOrNull()?.let(::reveal)
        }
    }

    private fun runOperation(paths: List<Path>, moving: Boolean, task: () -> Unit,
                             pairs: Map<Path,Path> = emptyMap(), done: () -> Unit) {
        if (ws.blocked) return
        val root = ws.root ?: return
        val affected = if (moving) ws.tabsUnder(paths) else emptyList()
        val originals = affected.associateWith { it.doc.file }
        if (affected.any { it.dirty || it.busy || it.doc.loadingEdit || it.doc.hasPendingCommands }) {
            ws.message("移动或重命名前，请等待编辑完成并保存相关文件")
            return
        }
        ws.changing = true
        affected.forEach { it.doc.lock(true) }
        ws.scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(root.toRealPath() == root)
                    require(originals.values.all { it.unchanged() }) { "磁盘文件已更改，请先重新加载" }
                    paths.forEach { require(it != root && it.startsWith(root) && it.parent.toRealPath().startsWith(root)) }
                    pairs.values.forEach { require(it.parent.toRealPath().startsWith(root)) }
                    task()
                }
                for (tab in affected) {
                    val path = tab.path ?: continue
                    val from = pairs.keys.first { path.startsWith(it) }
                    val target = pairs.getValue(from).resolve(from.relativize(path))
                    val at = tab.doc.offset
                    val cursor = tab.doc.caret
                    tab.install(withContext(Dispatchers.IO) { loadDocument(target, at, cursor) })
                }
                ws.changing = false
                done()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { ws.message(e.message ?: "操作失败") }
            finally {
                affected.forEach { it.doc.lock(false) }
                ws.changing = false
                refresh()
            }
        }
    }
}

private fun copyTree(source: Path, dest: Path) {
    Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.createDirectory(dest.resolve(source.relativize(dir)))
            return FileVisitResult.CONTINUE
        }
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            require(attrs.isRegularFile) { "不复制链接和特殊文件" }
            Files.copy(file, dest.resolve(source.relativize(file)))
            return FileVisitResult.CONTINUE
        }
    })
}

internal fun recycle(path: Path) {
    // Pass the path as data. Never interpolate a file name into a shell program.
    val method = if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) "DeleteDirectory" else "DeleteFile"
    val program = "Add-Type -AssemblyName Microsoft.VisualBasic; try { " +
        "[Microsoft.VisualBasic.FileIO.FileSystem]::$method(\$env:MTE_RECYCLE,'OnlyErrorDialogs','SendToRecycleBin','ThrowException') " +
        "} catch { exit 1 }"
    val shell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
    val process = ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", program)
    process.environment()["MTE_RECYCLE"] = path.toString()
    check(process.start().waitFor() == 0) { "无法移到回收站：$path" }
}
