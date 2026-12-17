package com.helloluckyhuang.mytextediter.ui

import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.workspace.*

internal fun MenuBuilder.splitCommands(group: EditorGroup, tab: Editor) {
    for (dir in Direction.entries) {
        val key = when (dir) {
            Direction.Up -> "Ctrl+K Ctrl+\\"
            Direction.Right -> "Ctrl+\\"
            else -> ""
        }
        item("向" + dir.label + "拆分", key) { ws.divide(group, tab, dir) }
    }
    section()
    for (dir in Direction.entries) {
        item(dir.label + "移", enabled = group.tabs.size > 1 || ws.groups.neighbor(group, dir) != null) {
            ws.divide(group, tab, dir, move = true)
        }
    }
    section()
    item(if (tab in group.paired) "合并组内视图" else "在组中拆分", "Ctrl+K Ctrl+Shift+\\") {
        ws.toggleInner(group, tab)
    }
}

internal fun tabMenu(ws: Workspace, group: EditorGroup, tab: Editor) = MenuBuilder(ws).apply {
    val tabs = group.tabs
    val i = tabs.indexOf(tab)
    val path = tab.path
    val root = ws.root
    val inside = path != null && root != null && path.startsWith(root)
    fun close(title: String, candidates: List<Editor>, key: String = "") {
        val targets = candidates.filterNot { it.pinned }
        item(title, key, targets.isNotEmpty()) { ws.closeViews(group, targets) }
    }
    item("关闭", "Ctrl+F4") { ws.closeViews(group, listOf(tab)) }
    close("关闭其他标签", tabs - tab)
    close("关闭左侧标签", tabs.take(i))
    close("关闭右侧标签", tabs.drop(i + 1))
    close("关闭已保存", tabs.filter { it.savedTab() }, "Ctrl+K U")
    close("全部关闭", tabs, "Ctrl+K W")
    item("重新打开关闭的标签", "Ctrl+Shift+T", ws.canReopen, action = ws::reopen)
    section()
    item("复制路径", "Shift+Alt+C", path != null) { ws.copyPath(tab) }
    item("复制相对路径", "Ctrl+K Ctrl+Shift+C", inside) { ws.copyPath(tab, true) }
    item("复制文件名", enabled = path != null) { path?.let { ws.active?.doc?.writeClipboard?.invoke(it.fileName.toString()) } }
    section()
    item("在终端中打开", enabled = path != null) { path?.let { ws.tree.system(it, "terminal") } }
    item("在文件资源管理器中显示", "Shift+Alt+R", path != null) { path?.let { ws.tree.system(it, "reveal") } }
    item("在资源管理器视图中显示", enabled = inside) {
        ws.focusGroup(group, tab)
        ws.sidebar = true
        path?.let { ws.tree.reveal(it) }
    }
    section()
    item("保持打开状态", "Ctrl+K Enter", tab.preview) { tab.preview = false }
    item(if (tab.pinned) "取消固定" else "固定", "Ctrl+K Shift+Enter") { tab.togglePin() }
    section()
    item("向右拆分", "Ctrl+\\") { ws.divide(group, tab, Direction.Right) }
    submenu("拆分和移动") { splitCommands(group, tab) }
    section()
    item("移动到新窗口") { ws.transfer(group, tab, move = true) }
    item("复制到新窗口", "Ctrl+K O") { ws.transfer(group, tab, move = false) }
}.items
