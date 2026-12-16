package com.helloluckyhuang.mytextediter.ui

import androidx.compose.runtime.*
import com.helloluckyhuang.mytextediter.app.PaletteMode
import com.helloluckyhuang.mytextediter.search.SearchOptions
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.workspace.*
import java.nio.file.Path
import kotlinx.coroutines.*

internal enum class SearchArea(val label: String) {
    All("全部"), Files("文件"), Scopes("作用域"), Commands("命令"), Text("文本")
}

internal class PaletteRow(
    val title: String, val detail: String, val shortcut: String = "", val path: Path? = null,
    val icon: String = "chevron-right", val run: () -> Unit
)

internal fun commandRows(ws: Workspace, shortcuts: Boolean): List<PaletteRow> = buildList {
    fun addItem(group: String, item: MenuItem) {
        if (item.children.isNotEmpty()) {
            item.children.forEach { addItem(group + " › " + item.title, it) }
        } else if (if (shortcuts) item.shortcut.isNotEmpty() else item.enabled) {
            add(PaletteRow(item.title, group, item.shortcut, icon = commandIcon(item.title) ?: "chevron-right", run = item.action))
        }
    }
    for (menu in MainMenu.entries) menuItems(ws, menu).forEach { addItem(menu.label, it) }
}.distinctBy { it.title }

private fun Path.displayPath(root: Path?) = if (root != null && startsWith(root)) root.relativize(this).toString() else toString()

@Composable
internal fun paletteResults(ws: Workspace, mode: PaletteMode, area: SearchArea, query: String): Pair<List<PaletteRow>, String> {
    val root = ws.root
    val everywhere = mode == PaletteMode.Everywhere
    val shortcuts = mode == PaletteMode.Shortcuts
    val commands = remember(ws, mode) {
        commandRows(ws, shortcuts).filterNot {
            mode == PaletteMode.Commands && it.shortcut == "Ctrl+Shift+P" ||
                everywhere && it.shortcut == "双击 Shift"
        }
    }
    val tabs = remember(ws) { ws.tabs.sortedBy { it !== ws.active } }
    val opened = remember(tabs) { tabs.mapNotNull { it.path }.toSet() }
    var recent by remember { mutableStateOf<List<Path>>(emptyList()) }
    if (everywhere && Appearance.current.recentFiles) LaunchedEffect(ws) {
        recent = runCatching { FileHistory.recent() }.getOrDefault(emptyList())
    }
    val local = remember(area, query, mode, recent) {
        buildList {
            if (area == SearchArea.All || area == SearchArea.Files) {
                for (tab in tabs) {
                    val path = tab.path
                    val name = path?.fileName?.toString() ?: "未命名"
                    val detail = path?.displayPath(root) ?: name
                    if (fuzzy(detail, query) != null)
                        add(PaletteRow(name, "已打开 · $detail", path = path, icon = "file") { ws.activate(tab) })
                }
                for (path in recent) if (path !in opened && fuzzy(path.toString(), query) != null)
                    add(PaletteRow(path.fileName.toString(), "最近 · $path", path = path, icon = "file") { ws.open(path) })
            }
            if (area == SearchArea.Commands || area == SearchArea.All && query.isNotEmpty()) {
                addAll(commands.filter { row ->
                    (row.detail + " " + row.title + " " + row.shortcut).contains(query, ignoreCase = true) ||
                        query.isNotEmpty() && fuzzy(row.title, query) != null
                })
            }
        }
    }
    var scopes by remember(area, query) { mutableStateOf<List<PaletteRow>>(emptyList()) }
    if (everywhere && (area == SearchArea.Scopes || area == SearchArea.All && query.isNotEmpty())) {
        val snapshots = tabs.map { it to it.doc.indexedScopes }
        LaunchedEffect(snapshots, query, area) {
            scopes = withContext(Dispatchers.Default) {
                buildList {
                    for ((editor, blocks) in snapshots) {
                        for (block in blocks) {
                            ensureActive()
                            val title = block.title.trim()
                            if (title.isBlank() || !title.contains(query, ignoreCase = true)) continue
                            add(PaletteRow(title, "作用域 · " + (editor.path?.displayPath(root) ?: "未命名"), icon = "file-code") {
                                ws.activate(editor)
                                editor.doc.select(block.header, block.header)
                            })
                            if (size >= 150) return@buildList
                        }
                    }
                }
            }
        }
    }
    val text = area == SearchArea.Text
    val scan = root != null && query.isNotEmpty() && (text || area == SearchArea.Files || area == SearchArea.All)
    var disk by remember(query, area, root) { mutableStateOf<List<PaletteRow>>(emptyList()) }
    var status by remember(query, area, root) { mutableStateOf(if (scan) "搜索中…" else "") }
    LaunchedEffect(query, area, root) {
        if (!scan) return@LaunchedEffect
        delay(if (text) 260 else 130)
        try {
            val request = Query(query, SearchOptions(false, false, false), "", Appearance.current.exclusions, true, !text)
            val (rows, note) = withContext(Dispatchers.IO) {
                val result = searchProject(root, request) {}
                val files = result.files.associateBy { it.file.path }
                val matches = result.rows.asSequence().filter { text || it.path !in opened }.take(400).map { row ->
                    val path = row.path
                    val snapshot = files[path]?.file
                    PaletteRow(if (text) row.snippet else path.fileName.toString(), path.displayPath(root), path = path) {
                        ws.open(path, hit = row.range, expected = snapshot)
                    }
                }.toList()
                val note = when {
                    result.truncated || result.rows.size > 400 -> "仅显示前 400 项"
                    text && result.skipped > 0 -> "已跳过 " + result.skipped + " 项"
                    else -> ""
                }
                matches to note
            }
            disk = rows
            status = note
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = e.message ?: "搜索失败" }
    }
    val rows = remember(local, scopes, disk) { local + scopes + disk }
    val hint = when {
        text && root == null -> "请先打开项目文件夹"
        text && query.isEmpty() -> "输入要在项目磁盘文件中查找的文本"
        area == SearchArea.Scopes -> if (rows.isEmpty()) "已打开的文档中没有匹配的作用域" else "已打开文档的作用域"
        area == SearchArea.Files && query.isEmpty() -> "输入文件名搜索项目"
        area == SearchArea.All && query.isEmpty() && rows.isEmpty() -> "输入文件名、作用域或命令名称"
        else -> status
    }
    return rows to hint
}
