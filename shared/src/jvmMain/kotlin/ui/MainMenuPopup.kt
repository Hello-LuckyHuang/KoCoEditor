package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.Workspace

private object BesideRow : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
        layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = if (anchorBounds.right + popupContentSize.width <= windowSize.width)
            anchorBounds.right else anchorBounds.left - popupContentSize.width
        return IntOffset(x.coerceAtLeast(0), anchorBounds.top.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
    }
}

private fun List<MenuItem>.next(index: Int, step: Int): Int {
    val from = if (index < 0 && step < 0) size else index
    for (n in 1..size) {
        val i = (from + n * step).mod(size)
        if (get(i).enabled) return i
    }
    return -1
}

@Composable
internal fun MainMenuPopup(offset: Int, items: List<MenuItem>, switch: (Int) -> Unit, dismiss: () -> Unit) {
    var index by remember { mutableIntStateOf(-1) }
    var expanded by remember { mutableIntStateOf(-1) }
    var child by remember { mutableIntStateOf(-1) }
    val children = items.getOrNull(expanded)?.children.orEmpty()
    fun choose(item: MenuItem) {
        if (item.enabled) { dismiss(); item.action() }
    }
    fun enter(i: Int) {
        val item = items.getOrNull(i) ?: return
        if (!item.enabled) return
        if (item.children.isEmpty()) choose(item)
        else { expanded = i; child = item.children.next(-1, 1) }
    }
    Popup(alignment = Alignment.TopStart, offset = IntOffset(0, offset), onDismissRequest = dismiss,
        properties = PopupProperties(focusable = true), onPreviewKeyEvent = {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.DirectionDown, Key.DirectionUp -> {
                    val step = if (it.key == Key.DirectionDown) 1 else -1
                    if (children.isEmpty()) index = items.next(index, step)
                    else child = children.next(child, step)
                    true
                }
                Key.DirectionLeft, Key.Escape -> {
                    if (expanded >= 0) expanded = -1
                    else if (it.key == Key.Escape) dismiss() else switch(-1)
                    true
                }
                Key.DirectionRight -> {
                    if (children.isEmpty() && items.getOrNull(index)?.children?.isNotEmpty() == true) enter(index)
                    else switch(1)
                    true
                }
                Key.Enter -> {
                    if (child >= 0 && children.isNotEmpty()) children.getOrNull(child)?.let(::choose)
                    else enter(index)
                    true
                }
                else -> false
            }
        }) {
        MenuList(items, index, hover = { i ->
            index = i
            child = -1
            expanded = if (items[i].enabled && items[i].children.isNotEmpty()) i else -1
        }, select = ::enter) { i ->
            if (expanded == i) {
                Popup(popupPositionProvider = BesideRow, properties = PopupProperties(focusable = false)) {
                    MenuList(children, child, hover = { child = it }, select = { choose(children[it]) })
                }
            }
        }
    }
}

@Composable
private fun ScrollToSelection(list: LazyListState, index: Int) {
    LaunchedEffect(index) {
        if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index && it.offset >= 0 &&
                it.offset + it.size <= list.layoutInfo.viewportEndOffset }) list.scrollToItem(index)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun MenuList(items: List<MenuItem>, index: Int, hover: (Int) -> Unit, select: (Int) -> Unit,
                     submenu: @Composable (Int) -> Unit = {}) {
    val list = rememberLazyListState()
    ScrollToSelection(list, index)
    Box(Modifier.width(285.dp).heightIn(max = 520.dp).controlSurface(Color.White, Island, Line).padding(4.dp)) {
        LazyColumn(state = list) {
            itemsIndexed(items) { i, item ->
                if (item.divider) Box(Modifier.padding(7.dp, 4.dp).height(1.dp).fillMaxWidth().background(Line))
                Box {
                    val source = remember { MutableInteractionSource() }
                    val text = if (item.enabled) InkColor else Color(0xFF9CA7AE)
                    Row(Modifier.fillMaxWidth().height(27.dp)
                        .onPointerEvent(PointerEventType.Enter) { hover(i) }
                        .choiceSurface(source, item.enabled && i == index)
                        .clickable(source, indication = null, enabled = item.enabled) { select(i) }
                        .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(24.dp)) {
                            if (item.checked) Label("✓", color = Accent, bold = true)
                            else commandIcon(item.title)?.let { Icon(it, if (item.enabled) Muted else text) }
                        }
                        Label(item.title, Modifier.weight(1f), text)
                        if (item.children.isNotEmpty()) Icon("chevron-right", text, Modifier.size(14.dp))
                        else Label(item.shortcut, color = if (item.enabled) Muted else text)
                    }
                    submenu(i)
                }
            }
        }
        if (list.canScrollForward || list.canScrollBackward)
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.matchParentSize().wrapContentWidth(Alignment.End))
    }
}

@Composable
internal fun CommandPalette(ws: Workspace, shortcuts: Boolean) {
    val field = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    val query = field.text.toString().trim()
    val commands = remember(ws, shortcuts) {
        buildList<Pair<String, MenuItem>> {
            for (menu in MainMenu.entries) for (item in menuItems(ws, menu)) {
                if (item.children.isEmpty()) add(menu.label to item)
                else item.children.forEach { add((menu.label + " › " + item.title) to it) }
            }
        }.distinctBy { it.second.title }.filter { if (shortcuts) it.second.shortcut.isNotEmpty() else it.second.enabled }
    }
    val rows = remember(query, commands) {
        commands.filter { (group, item) -> ("$group  " + item.title + "  " + item.shortcut).contains(query, ignoreCase = true) }
    }
    var selected by remember(query) { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    fun run(item: MenuItem) {
        if (shortcuts || !item.enabled) return
        ws.dismiss()
        item.action()
    }
    DialogWindow(onCloseRequest = ws::dismiss, title = if (shortcuts) "键盘快捷方式" else "命令面板",
        state = rememberDialogState(width = 560.dp, height = 440.dp), onPreviewKeyEvent = {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.Escape -> { ws.dismiss(); true }
                Key.DirectionDown, Key.DirectionUp -> {
                    if (rows.isNotEmpty()) selected = (selected + if (it.key == Key.DirectionDown) 1 else -1).mod(rows.size)
                    true
                }
                else -> false
            }
        }) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(Modifier.fillMaxSize().background(Paper).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(field, Modifier.fillMaxWidth().focusRequester(focus), submit = { rows.getOrNull(selected)?.let { run(it.second) } })
            Box(Modifier.weight(1f).fillMaxWidth().controlSurface(Color.White, Island, Line).padding(4.dp)) {
                if (rows.isEmpty()) Label("没有匹配的命令", Modifier.padding(10.dp), Muted)
                LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state = list) {
                    itemsIndexed(rows) { i, (group, item) ->
                        val source = remember { MutableInteractionSource() }
                        Row(Modifier.fillMaxWidth().height(30.dp).choiceSurface(source, selected == i)
                            .clickable(source, indication = null) { selected = i; run(item) }.padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Label(group, Modifier.width(135.dp), Muted)
                            Label(item.title, Modifier.weight(1f))
                            Label(item.shortcut, color = Muted)
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
            ScrollToSelection(list, if (rows.isEmpty()) -1 else selected)
            Label(if (shortcuts) "按菜单、命令名称或快捷键筛选" else "↑ ↓ 选择     Enter 执行     Esc 关闭", color = Muted)
        }
    }
}
