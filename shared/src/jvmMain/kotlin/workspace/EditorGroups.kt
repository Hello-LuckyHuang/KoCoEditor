package com.helloluckyhuang.mytextediter.workspace

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.terminal.TerminalSession
import kotlin.math.abs

private const val MAX_PANES = 4

internal enum class Direction(val horizontal: Boolean, val before: Boolean, val label: String) {
    Up(false, true, "上"), Down(false, false, "下"), Left(true, true, "左"), Right(true, false, "右")
}

internal interface DockTab
internal sealed interface Pane
internal class Branch(val horizontal: Boolean, a: Pane, b: Pane) : Pane {
    var first by mutableStateOf(a)
    var second by mutableStateOf(b)
    var ratio by mutableFloatStateOf(.5f)
}

internal class EditorGroup : Pane {
    val items = mutableStateListOf<DockTab>()
    val tabs by derivedStateOf { items.filterIsInstance<Editor>() }
    var active by mutableStateOf<DockTab?>(null)
    val selected get() = active as? Editor
    var bounds = Rect.Zero
    val second = Any()
    val paired = mutableStateListOf<Editor>()
    var innerRatio by mutableFloatStateOf(.5f)
    fun add(tab: DockTab, index: Int = items.size) {
        if (tab !in items) items.add(index.coerceIn(0, items.size), tab)
        if (active == null) active = tab
    }
    fun remove(tab: DockTab) {
        val i = items.indexOf(tab)
        if (i < 0) return
        if (tab is Editor) {
            if (paired.remove(tab)) tab.releaseView(second)
            tab.releaseView(this)
        }
        items.removeAt(i)
        if (active === tab) active = items.getOrNull(i) ?: items.lastOrNull()
    }
}

// The workspace registry owns each file once. Leaves own only tab order and views.
internal class EditorGroups(initial: List<Editor>) {
    var current by mutableStateOf(EditorGroup().apply { initial.forEach(::add) })
    var root by mutableStateOf<Pane>(current)
        private set
    val leaves = mutableStateListOf(current)
    val bottom = EditorGroup()
    val all get() = leaves + bottom
    var secondary by mutableStateOf(false)
    val key get() = if (secondary) current.second else current

    val visibleCount get() = leaves.size + leaves.count { it.selected in it.paired }

    // A hidden tab may have been split before the other groups filled the window.
    private fun fitSelected(group: EditorGroup) {
        val tab = group.selected ?: return
        if (visibleCount > MAX_PANES && group.paired.remove(tab)) tab.releaseView(group.second)
    }

    fun owner(tab: DockTab) = if (tab in current.items) current else all.firstOrNull { tab in it.items }
    fun shared(tab: Editor) = all.count { tab in it.tabs } > 1

    fun select(group: EditorGroup, tab: Editor, inner: Boolean = false): Boolean {
        if (group !in all || tab !in group.tabs) return false
        val right = inner && tab in group.paired && (group.selected in group.paired || visibleCount < MAX_PANES)
        if (!tab.focusView(if (right) group.second else group)) return false
        current = group
        group.active = tab
        fitSelected(group)
        secondary = right
        return true
    }

    private fun replace(node: Pane, target: EditorGroup, replacement: Pane?): Pane? {
        if (node === target) return replacement
        if (node is Branch) {
            node.first = replace(node.first, target, replacement) ?: return node.second
            node.second = replace(node.second, target, replacement) ?: return node.first
        }
        return node
    }

    fun remove(group: EditorGroup, tab: DockTab) {
        if (group === current && group.active === tab) secondary = false
        group.remove(tab)
        fitSelected(group)
        if (group === bottom && group.items.isEmpty() && current === bottom) current = leaves.first()
        if (group !== bottom && group.items.isEmpty() && leaves.size > 1) {
            root = checkNotNull(replace(root, group, null))
            leaves.remove(group)
            if (current === group) current = leaves.first()
        }
    }

    fun forget(tab: Editor) {
        all.forEach { remove(it, tab) }
    }

    fun neighbor(group: EditorGroup, dir: Direction): EditorGroup? {
        val a = group.bounds
        val h = dir.horizontal
        return leaves.filter { other ->
            val b = other.bounds
            other !== group && when (dir) {
                Direction.Left -> b.right <= a.left && b.bottom > a.top && b.top < a.bottom
                Direction.Right -> b.left >= a.right && b.bottom > a.top && b.top < a.bottom
                Direction.Up -> b.bottom <= a.top && b.right > a.left && b.left < a.right
                Direction.Down -> b.top >= a.bottom && b.right > a.left && b.left < a.right
            }
        }.minByOrNull {
            val b = it.bounds
            val gap = when (dir) {
                Direction.Left -> a.left - b.right
                Direction.Right -> b.left - a.right
                Direction.Up -> a.top - b.bottom
                Direction.Down -> b.top - a.bottom
            }
            gap * 10000f + abs(if (h) a.center.y - b.center.y else a.center.x - b.center.x)
        }
    }

    fun split(group: EditorGroup, dir: Direction): EditorGroup? {
        if (visibleCount >= MAX_PANES) return null
        if (group === bottom) return null
        val target = EditorGroup()
        val branch = if (dir.before) Branch(dir.horizontal, target, group) else Branch(dir.horizontal, group, target)
        root = checkNotNull(replace(root, group, branch))
        leaves.add(leaves.indexOf(group) + if (dir.before) 0 else 1, target)
        return target
    }
}

private fun Workspace.limitReached() = message("当前窗口最多可显示 ${MAX_PANES} 个编辑面板。请先关闭或合并一个面板，再拆分。")

internal fun Workspace.dropTab(source: EditorGroup, tab: DockTab, target: EditorGroup, index: Int) {
    if (blocked || source !in groups.all || target !in groups.all || tab !in source.items) return
    if (source === target) {
        val from = source.items.indexOf(tab)
        val to = (if (index > from) index - 1 else index).coerceIn(source.items.indices)
        if (from != to) source.items.add(to, source.items.removeAt(from))
    } else {
        if (tab is Editor) {
            if (tab in target.items) {
                focusGroup(target, tab)
                message("目标面板已打开此标签。")
                return
            }
            if (tab.busy || tab.doc.loadingEdit || tab.doc.hasPendingCommands) {
                message("文件正在更新，请稍后再移动标签。")
                return
            }
            tab.moveView(source, target)
        }
        target.add(tab, index)
        groups.remove(source, tab)
    }
    when (tab) {
        is Editor -> {
            tab.preview = false
            focusGroup(target, tab)
        }
        is TerminalSession -> terminal.select(tab)
    }
}

internal fun Workspace.divide(group: EditorGroup, tab: Editor, dir: Direction, move: Boolean = false) {
    if (blocked || tab !in group.tabs || tab.busy || tab.doc.loadingEdit || tab.doc.hasPendingCommands) return
    if (group === groups.bottom) {
        val main = groups.leaves.first()
        if (move) dropTab(group, tab, main, main.items.size)
        else {
            if (tab !in main.items) {
                tab.duplicateView(group, main)
                main.add(tab)
            }
            focusGroup(main, tab)
        }
        return
    }
    val neighbor = if (move) groups.neighbor(group, dir) else null
    if (move && neighbor == null && group.items.size == 1) return
    val target = neighbor ?: groups.split(group, dir) ?: return limitReached()
    if (move) return dropTab(group, tab, target, target.items.size)
    tab.duplicateView(if (group === groups.current && tab === active) groups.key else group, target)
    target.add(tab)
    focusGroup(target, tab)
}

internal fun Workspace.toggleInner(group: EditorGroup, tab: Editor) {
    if (blocked || tab !in group.tabs || tab.doc.loadingEdit || tab.doc.hasPendingCommands) return
    if (group.paired.remove(tab)) {
        tab.releaseView(group.second)
        focusGroup(group, tab)
    } else {
        if (groups.visibleCount >= MAX_PANES && group.selected !in group.paired) return limitReached()
        tab.duplicateView(group, group.second)
        group.paired.add(tab)
        focusGroup(group, tab, true)
    }
}
