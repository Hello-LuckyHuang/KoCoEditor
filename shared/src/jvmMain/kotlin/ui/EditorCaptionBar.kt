package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.Workspace
import top.yukonga.miuix.kmp.window.LocalMiuixWindowInfo
import top.yukonga.miuix.kmp.window.MiuixCaptionBar
import top.yukonga.miuix.kmp.window.WindowDraggableArea

@Composable
internal fun EditorCaptionBar(ws: Workspace, trace: StartupTrace?) {
    if (LocalMiuixWindowInfo.current.captionBarHeight <= 0.dp) {
        // Fullscreen hides the window controls, but menu commands remain accessible.
        CaptionContent(ws, trace, draggable = false)
    } else {
        MiuixCaptionBar(color = Chrome, contentColor = InkColor) {
            CaptionContent(ws, trace, draggable = true)
        }
    }
}

@Composable
private fun CaptionContent(ws: Workspace, trace: StartupTrace?, draggable: Boolean) {
    val editor = ws.active
    val offset = with(LocalDensity.current) { 28.dp.roundToPx() }
    var project by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<MainMenu?>(null) }
    fun dismiss() { menu = null; ws.refocus() }
    @Composable
    fun popup(current: MainMenu) = key(current) {
        MainMenuPopup(offset, menuItems(ws, current), switch = { step ->
            menu = MainMenu.entries[(current.ordinal + step).mod(MainMenu.entries.size)]
        }, dismiss = ::dismiss)
    }

    BoxWithConstraints(Modifier.fillMaxWidth().height(36.dp).padding(start = 6.dp)
        .drawWithContent { drawContent(); if (editor == null) trace?.painted(true) }) {
        val projectWidth = (maxWidth - 144.dp).coerceAtLeast(0.dp)
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(if (ws.sidebar) "panel-left-close" else "panel-left-open",
                if (ws.sidebar) "收起项目侧栏  Alt+1" else "打开项目侧栏  Alt+1", ws.sidebar) { ws.sidebar = !ws.sidebar }
            if (projectWidth >= 74.dp) {
                Box(Modifier.widthIn(max = projectWidth)) {
                    ProjectSwitcher(ws, project, offset) { show ->
                        if (!show) { project = false; ws.refocus() }
                        else if (!ws.blocked) project = true
                    }
                }
            }
            Box(Modifier.padding(horizontal = 5.dp).width(1.dp).height(15.dp).controlSurface(Line))
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val measure = rememberTextMeasurer()
                val style = LocalUiStyle.current
                val labels = MainMenu.entries.map { uiText(it.label) }
                val menuWidth = remember(measure, labels, style) {
                    labels.sumOf { measure.measure(it, style = style, maxLines = 1).size.width }
                }
                val compact = with(LocalDensity.current) {
                    maxWidth < menuWidth.toDp() + 23.dp * labels.size + 76.dp
                }
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    if (compact) {
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            IconButton("ellipsis", "主菜单", expanded || menu != null) {
                                if (!ws.blocked) expanded = true
                            }
                            if (expanded) MainMenuPopup(offset, MainMenu.entries.map { item ->
                                MenuItem(item.label) { menu = item }
                            }, switch = {}, dismiss = { expanded = false })
                            menu?.let { popup(it) }
                        }
                    } else {
                        for (item in MainMenu.entries) Box {
                            ButtonText(labels[item.ordinal], menu == item) {
                                if (!ws.blocked) menu = item
                            }
                            if (menu == item) popup(item)
                        }
                    }
                    // Only the unused strip is a native caption hit target.
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        val name = editor?.path?.fileName?.toString() ?: editor?.virtualName
                            ?: if (editor == null) NAME else "未命名"
                        Label((if (editor?.dirty == true) "* " else "") + name,
                            Modifier.padding(horizontal = 12.dp), color = Muted)
                        if (draggable) WindowDraggableArea()
                    }
                }
            }
        }
    }
}
