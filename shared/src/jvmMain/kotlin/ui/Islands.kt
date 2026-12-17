package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import com.helloluckyhuang.mytextediter.terminal.*
import kotlinx.coroutines.launch

internal val Chrome get() = tone(Color(0xFFEEF0F3), 0xFF191B1F)
internal val Island = PanelShape
internal val Selected get() = tone(Color(0xFFDCEAEF), 0xFF344D62)
internal val Muted get() = tone(Color(0xFF617080), 0xFFA1AEBC)

@Composable
internal fun EmptyWorkspace(ws: Workspace, trace: StartupTrace?) {
    Box(Modifier.fillMaxSize().drawWithContent { drawContent(); trace?.painted(false) },
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 312.dp).verticalScroll(rememberScrollState()).padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon("files", Color(0xFFABBBC9), Modifier.size(40.dp))
            Spacer(Modifier.height(10.dp))
            Label("MyTextEditer", color = Muted, bold = true)
            Spacer(Modifier.height(13.dp))
            StartAction("file-plus-2", "新建文件", "Ctrl+N", ws::newTab)
            StartAction("file", "打开文件", "Ctrl+O", ws::chooseFile)
            StartAction("folder-open", "打开文件夹", "Ctrl+Shift+O", ws::chooseFolder)
            if (ws.canReopen) StartAction("history", "恢复关闭的文件", "Ctrl+Shift+T", ws::reopen)
            StartAction("search", "随处搜索", "双击 Shift", ws::searchEverywhere)
            StartAction("folder-clock", "恢复上次工作区", "") { ws.restoreSession() }
        }
    }
}

@Composable
private fun StartAction(icon: String, title: String, shortcut: String, run: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().height(34.dp).choiceSurface(interaction)
        .clickable(interaction, indication = null, onClick = run).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, Accent)
        Label(uiText(title), Modifier.weight(1f), Accent)
        Label(shortcut, color = Muted)
    }
}

@Composable
internal fun TabStrip(ws: Workspace, group: EditorGroup, trace: StartupTrace?) {
    val list = rememberLazyListState()
    val active = group.active
    val tabs = group.tabs
    val entries = group.items
    val bottom = group === ws.groups.bottom
    val focused = ws.groups.current === group && !ws.terminal.focused
    fun newTab() {
        if (bottom) return ws.terminal.open()
        if (group.active is TerminalSession) ws.terminal.select(group.active as TerminalSession)
        else group.selected?.let { ws.focusGroup(group, it) }
        ws.newTab()
    }
    var menu by remember { mutableStateOf<Editor?>(null) }
    LaunchedEffect(active, entries.toList()) {
        withFrameNanos { }
        val i = active?.let { entries.indexOf(it) } ?: -1
        val info = list.layoutInfo
        if (i >= 0 && info.visibleItemsInfo.none { it.index == i && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset })
            list.requestScrollToItem(i)
    }
    Row(Modifier.fillMaxWidth().tabStripSurface().drawWithContent {
        drawContent()
        trace?.painted(true)
    }, verticalAlignment = Alignment.CenterVertically) {
        val prefs = Appearance.current
        LazyRow(Modifier.weight(1f).fillMaxHeight().dropStrip(group, list).pointerInput(prefs.doubleNew) {
            if (prefs.doubleNew) detectTapGestures(onDoubleTap = { at ->
                if (list.layoutInfo.visibleItemsInfo.none { at.x >= it.offset && at.x < it.offset + it.size }) newTab()
            })
        }.tabWheel(list), state = list) {
            items(entries, key = { it }) { tab ->
                val selected = active === tab
                if (tab is TerminalSession) {
                    val source = remember { MutableInteractionSource() }
                    Box(tabAnimation()) {
                        WorkspaceTab(tab, selected, ws.terminal.focusedSession === tab, source,
                            drag = Modifier.dragTab(group, tab), closeLabel = "关闭 ${tab.name}",
                            onSelect = { ws.terminal.select(tab) }, onClose = { ws.terminal.kill(tab) }) {
                            Icon("terminal", if (selected) Accent else Muted)
                            Label(tab.name + if (tab.ended && tab.restored == null) " · 已退出" else "",
                                color = if (selected) InkColor else Muted, bold = selected)
                        }
                    }
                    return@items
                }
                if (tab !is Editor) return@items
                fun close() = ws.closeViews(group, listOf(tab))
                val interaction = remember { MutableInteractionSource() }
                val hover by interaction.collectIsHoveredAsState()
                val path = tab.path
                val name = path?.fileName?.toString() ?: tab.virtualName ?: "未命名"
                val suffix = if (tabs.count { it.path?.fileName == path?.fileName } > 1) {
                    val parent = path?.parent
                    if (parent == null) "  ${tabs.indexOf(tab) + 1}" else {
                        val depth = (1..parent.nameCount).firstOrNull { n ->
                            tabs.none { it !== tab && it.path?.fileName == path.fileName &&
                                it.path?.parent?.endsWith(parent.subpath(parent.nameCount - n, parent.nameCount)) == true }
                        }
                        "  " + (depth?.let { parent.subpath(parent.nameCount - it, parent.nameCount) } ?: parent)
                    }
                } else ""
                Box(tabAnimation()) {
                    WorkspaceTab(tab, selected, focused, interaction,
                        maxWidth = if (prefs.fullNames) 2400.dp else 234.dp,
                        drag = Modifier.dragTab(group, tab), dirty = tab.dirty && !hover,
                        onSelect = { ws.focusGroup(group, tab) }, onClose = ::close,
                        onMenu = { menu = tab }, onDoubleClick = {
                            if (prefs.doubleClose) close()
                            else { ws.focusGroup(group, tab); tab.preview = false; tab.pinned = true }
                        }) {
                        FileIcon(path)
                        if (tab.pinned) Icon("pin", Accent, Modifier.size(13.dp))
                        Label((if (tab.preview) "◦ " else "") + name + suffix, color = if (selected) InkColor else Muted, bold = selected)
                    }
                    if (menu === tab && tab in tabs) {
                        val offset = with(LocalDensity.current) { 35.dp.roundToPx() }
                        MainMenuPopup(offset, tabMenu(ws, group, tab), switch = {}, width = 332.dp) { menu = null; ws.refocus() }
                    }
                }
            }
        }
        if (bottom) {
            IconButton("plus", "新建终端") { ws.terminal.open() }
            Box {
                var expanded by remember { mutableStateOf(false) }
                IconButton("chevron-down", "选择终端类型", active = expanded) { expanded = !expanded }
                if (expanded) {
                    val offset = with(LocalDensity.current) { 29.dp.roundToPx() }
                    val choices = Shell.entries.map { shell ->
                        MenuItem(shell.label) { ws.terminal.open(shell = shell) }
                    }
                    MainMenuPopup(offset, choices, switch = {}, width = 168.dp, alignment = Alignment.TopEnd) {
                        expanded = false
                    }
                }
            }
            IconButton("minus", "收起下边栏，保留标签", onClick = ws.terminal::toggle)
        } else {
            if (active is Editor) IconButton("split-editor", "向右拆分  Ctrl+\\") {
                ws.divide(group, active, Direction.Right)
            }
            IconButton("plus", "新建标签  Ctrl+N", onClick = ::newTab)
        }
        Spacer(Modifier.width(5.dp))
    }
}

internal fun Modifier.tabStripSurface() = height(36.dp).background(tone(Color(0xFFF7F8FA), 0xFF25282D))

@Composable
internal fun Modifier.tabWheel(list: LazyListState): Modifier {
    val scope = rememberCoroutineScope()
    return this.pointerInput(list) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                val c = event.changes.firstOrNull() ?: continue
                if (c.scrollDelta.y != 0f && list.layoutInfo.totalItemsCount > 1) {
                    val delta = c.scrollDelta.y * 72.dp.toPx()
                    scope.launch { list.scrollBy(delta) }
                    c.consume()
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceTab(
    identity: Any, selected: Boolean, focused: Boolean, interaction: MutableInteractionSource,
    maxWidth: Dp = 234.dp, drag: Modifier = Modifier, dirty: Boolean = false,
    closeLabel: String = "关闭标签", onSelect: () -> Unit, onClose: () -> Unit,
    onMenu: (() -> Unit)? = null, onDoubleClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    Box(Modifier
        .fillMaxHeight().widthIn(min = 106.dp, max = maxWidth)
        .padding(horizontal = 2.dp, vertical = 3.dp)
        .choiceSurface(interaction, selected, Surface)
        .drawWithContent {
            drawContent()
            if (selected) {
                val inset = 7.dp.toPx()
                drawRoundRect(if (focused) Accent else Muted, Offset(inset, size.height - 2.dp.toPx()),
                    Size(size.width - 2 * inset, 2.dp.toPx()), CornerRadius(1.dp.toPx()))
            }
        }.pointerInput(identity) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Press) when {
                        event.buttons.isTertiaryPressed -> onClose()
                        event.buttons.isSecondaryPressed -> onMenu?.invoke()
                    }
                }
            }
        }.then(drag).combinedClickable(interactionSource = interaction, indication = null,
            onClick = onSelect, onDoubleClick = onDoubleClick)
        .padding(start = 10.dp, end = 5.dp),
        contentAlignment = Alignment.CenterStart) {
        Row(Modifier.padding(end = 26.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            content()
        }
        Box(Modifier.align(Alignment.CenterEnd).size(20.dp)) {
            if (dirty) {
                Icon("circle", Accent, Modifier.size(20.dp).clip(CompactShape).clickable { onClose() }.padding(5.dp))
            } else IconButton("x", closeLabel, compact = true, onClick = onClose)
        }
    }
}

internal fun LazyItemScope.tabAnimation() = Modifier.animateItem(
    fadeInSpec = tween(Appearance.duration(135)), placementSpec = tween(Appearance.duration(165)),
    fadeOutSpec = tween(Appearance.duration(115))
)
