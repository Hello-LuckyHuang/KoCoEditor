package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.helloluckyhuang.mytextediter.app.PaletteMode
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.Workspace

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun CommandPalette(ws: Workspace, mode: PaletteMode) = key(mode) {
    val everywhere = mode == PaletteMode.Everywhere
    val shortcuts = mode == PaletteMode.Shortcuts
    val field = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    var area by remember { mutableStateOf(if (everywhere) SearchArea.All else SearchArea.Commands) }
    val query = field.text.toString().trim()
    val (rows, hint) = paletteResults(ws, mode, area, query)
    // Project files and indexed scopes may arrive in either order.
    var selection by remember(query, area) { mutableStateOf<PaletteRow?>(null) }
    val selected = remember(rows, selection) {
        rows.indexOfFirst { it === selection }.coerceAtLeast(0)
    }
    val current = rows.getOrNull(selected)
    if (selection !== current) SideEffect { selection = current }
    val list = rememberLazyListState()
    val progress = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun close(after: (() -> Unit)? = null) {
        if (closing) return
        pending = after
        closing = true
    }
    fun choose(i: Int) {
        selection = rows.getOrNull(i)
        if (!shortcuts) rows.getOrNull(i)?.let { close(it.run) }
    }
    fun change(next: SearchArea) {
        area = next
        focus.requestFocus()
    }
    LaunchedEffect(closing) {
        if (!closing) progress.animateTo(1f, tween(145, easing = LinearOutSlowInEasing))
        else {
            progress.animateTo(0f, tween(100, easing = FastOutLinearInEasing))
            ws.dismiss()
            pending?.invoke()
        }
    }
    Dialog(onDismissRequest = { close() }, properties = DialogProperties(
        usePlatformDefaultWidth = false, scrimColor = Color(0x330C1721), animateTransition = false
    )) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(Modifier.padding(16.dp).width(if (everywhere) 650.dp else 574.dp).height(436.dp)
            .graphicsLayer {
                alpha = progress.value
                scaleX = 0.98f + 0.02f * alpha
                scaleY = scaleX
                translationY = -8.dp.toPx() * (1f - alpha)
            }.shadow(10.dp, Island).controlSurface(Color.White, Island, Line)
            .onPreviewKeyEvent {
                if (closing) true
                else if (it.type != KeyEventType.KeyDown || field.composition != null) false
                else when (it.key) {
                    Key.Escape -> { close(); true }
                    Key.Tab -> {
                        if (everywhere) {
                            val tabs = SearchArea.entries
                            change(tabs[(area.ordinal + if (it.isShiftPressed) -1 else 1).mod(tabs.size)])
                        }
                        everywhere
                    }
                    Key.DirectionDown, Key.DirectionUp -> {
                        if (rows.isNotEmpty()) selection = rows[(selected + if (it.key == Key.DirectionDown) 1 else -1).mod(rows.size)]
                        true
                    }
                    Key.PageDown, Key.PageUp -> {
                        val step = maxOf(1, list.layoutInfo.visibleItemsInfo.size - 1)
                        if (rows.isNotEmpty()) selection = rows[(selected + if (it.key == Key.PageDown) step else -step).coerceIn(rows.indices)]
                        true
                    }
                    Key.Enter, Key.NumPadEnter -> { choose(selected); true }
                    else -> false
                }
            }) {
            Row(Modifier.fillMaxWidth().background(Paper).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon("search", Accent)
                Label(when (mode) {
                    PaletteMode.Everywhere -> "随处搜索"
                    PaletteMode.Shortcuts -> "键盘快捷方式"
                    PaletteMode.Commands -> "命令面板"
                }, bold = true)
                if (everywhere) Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SearchArea.entries.forEach { tab ->
                        ButtonText(tab.label, active = area == tab) { change(tab) }
                    }
                } else Spacer(Modifier.weight(1f))
                IconButton("x", "关闭  Esc") { close() }
            }
            Field(field, Modifier.padding(10.dp, 8.dp).fillMaxWidth().focusRequester(focus))
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 5.dp)) {
                if (rows.isEmpty()) Label(hint.ifEmpty { "没有匹配结果" }, Modifier.padding(12.dp), Muted)
                LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state = list) {
                    itemsIndexed(rows) { i, row ->
                        val source = remember { MutableInteractionSource() }
                        Row(Modifier.fillMaxWidth().height(if (everywhere) 44.dp else 30.dp)
                            .choiceSurface(source, selected == i)
                            .clickable(source, indication = null) { choose(i) }.padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            if (row.path != null) FileIcon(row.path) else Icon(row.icon, Muted)
                            if (everywhere) Column(Modifier.weight(1f)) {
                                Label(row.title)
                                Label(row.detail, color = Muted)
                            } else {
                                Label(row.detail, Modifier.width(122.dp), Muted)
                                Label(row.title, Modifier.weight(1f))
                            }
                            if (row.shortcut.isNotEmpty()) Label(row.shortcut, color = Muted)
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
            key(query, area) { ScrollToSelection(list, if (rows.isEmpty()) -1 else selected) }
            Row(Modifier.fillMaxWidth().background(Paper).padding(12.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val help = when {
                    shortcuts -> "按菜单、命令名称或快捷键筛选"
                    everywhere -> "Tab 切换分类    ↑ ↓ 选择    Enter 打开"
                    else -> "↑ ↓ 选择    Enter 执行    Esc 关闭"
                }
                Label(help, Modifier.weight(1f), Muted)
                if (hint.isNotEmpty() && rows.isNotEmpty()) Label(hint, color = Muted)
            }
        }
    }
}
