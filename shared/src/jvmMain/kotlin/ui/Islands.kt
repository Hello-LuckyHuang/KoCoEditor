package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import kotlinx.coroutines.launch
import java.nio.file.Path
import kotlin.math.abs

internal val Chrome = Color(0xFFEEF0F3)
internal val Island = RoundedCornerShape(7.dp)
internal val Selected = Color(0xFFDCEAEF)
internal val Muted = Color(0xFF617080)

@Composable
internal fun FileIcon(path: Path?, folder: Boolean = false, open: Boolean = false) {
    val ext = path?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase()
    val tint = when (ext) {
        "kt", "kts" -> Color(0xFF8854C8)
        "py", "ts", "md" -> Color(0xFF3479B9)
        "java", "html", "xml" -> Color(0xFFCD663B)
        "js", "json", "yaml" -> Color(0xFFC3932E)
        else -> Muted
    }
    Canvas(Modifier.size(16.dp)) {
        val u = size.width / 16
        fun bar(c: Color, x: Int, y: Int, w: Int, h: Int) =
            drawRoundRect(c, Offset(x*u,y*u), Size(w*u,h*u), CornerRadius(u,u))
        if (folder) {
            bar(Muted,1,2,6,5)
            bar(Muted,1,4,14,10)
            if (open) bar(Color(0xFF95ACBA),1,6,14,8)
        } else {
            bar(tint,3,1,10,14)
            bar(Color.White,4,2,8,12)
            for (i in 0..2) bar(tint,5,5+3*i,if (i == 2) 4 else 6,1)
        }
    }
}

@Composable
internal fun FolderRail(ws: Workspace) {
    val interaction = remember { MutableInteractionSource() }
    val hover by interaction.collectIsHoveredAsState()
    Box(Modifier.width(37.dp).fillMaxHeight().padding(top = 4.dp), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.size(29.dp).clip(RoundedCornerShape(5.dp))
            .background(if (ws.sidebar) Color(0xFFCFDFE7) else if (hover) Color.White else Color.Transparent)
            .hoverable(interaction).clickable { ws.sidebar = !ws.sidebar }, contentAlignment = Alignment.Center) {
            FileIcon(null, true, ws.sidebar)
        }
    }
}

@Composable
internal fun TabStrip(ws: Workspace, trace: StartupTrace?) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val active = ws.active
    val tabs = ws.tabs
    var menu by remember { mutableStateOf<Editor?>(null) }
    LaunchedEffect(active, tabs.size) {
        val i = tabs.indexOf(active)
        val info = list.layoutInfo
        if (i >= 0 && info.visibleItemsInfo.none { it.index == i && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset })
            list.scrollToItem(i)
    }
    Row(Modifier.fillMaxWidth().height(36.dp).background(Color(0xFFF7F8FA)).drawWithContent {
        drawContent()
        trace?.painted(true)
    }, verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f).fillMaxHeight().pointerInput(list) {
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
        }, state = list) {
            items(tabs, key = { it }) { tab ->
                val selected = active === tab
                val interaction = remember { MutableInteractionSource() }
                val hover by interaction.collectIsHoveredAsState()
                val path = tab.path
                val name = path?.fileName?.toString() ?: "未命名"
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
                Row(Modifier.fillMaxHeight().widthIn(min = 106.dp, max = 234.dp)
                    .background(if (selected) Color.White else if (hover) Chrome else Color.Transparent)
                    .hoverable(interaction).drawWithContent {
                        drawContent()
                        if (selected) drawRect(Accent, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()))
                    }.pointerInput(tab) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Press) when {
                                    event.buttons.isTertiaryPressed -> tab.close()
                                    event.buttons.isSecondaryPressed -> menu = tab
                                }
                            }
                        }
                    }.pointerInput(tab) {
                        var delta = 0f
                        detectHorizontalDragGestures(onDragStart = { delta = 0f }) { change, dx ->
                            change.consume()
                            delta += dx
                            if (abs(delta) > size.width * .6f) {
                                val i = tabs.indexOf(tab)
                                val to = i + if (delta > 0) 1 else -1
                                if (i >= 0 && to in tabs.indices) tabs.add(to, tabs.removeAt(i))
                                delta = 0f
                            }
                        }
                    }.combinedClickable(onClick = { ws.activate(tab) }, onDoubleClick = { ws.activate(tab); tab.pinned = true })
                    .padding(start = 10.dp, end = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FileIcon(path)
                    Label((if (tab.pinned) "◆ " else "") + name + suffix, Modifier.weight(1f, fill = false),
                        if (selected) InkColor else Muted, selected)
                    Box(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).clickable { tab.close() },
                        contentAlignment = Alignment.Center) {
                        Label(if (tab.dirty && !hover) "●" else "×", color = if (tab.dirty) Accent else Muted)
                    }
                    if (menu === tab) {
                        val i = tabs.indexOf(tab)
                        fun close(group: List<Editor>) = ws.closeTabs(group.filterNot { it.pinned })
                        CommandPopup(IntOffset(0, with(LocalDensity.current) { 32.dp.roundToPx() }), listOf(
                            Command(if (tab.pinned) "取消固定" else "固定标签") { tab.pinned = !tab.pinned },
                            Command("关闭标签", "Ctrl+W", tab::close),
                            Command("关闭其他标签") { close(tabs - tab) },
                            Command("关闭左侧标签") { close(tabs.take(i)) },
                            Command("关闭右侧标签") { close(tabs.drop(i + 1)) },
                            Command("关闭全部未固定标签") { close(tabs.toList()) },
                            Command("重新打开关闭的标签", "Ctrl+Shift+T", ws::reopen)
                        )) { menu = null }
                    }
                }
            }
        }
        ButtonText("+") { ws.newTab() }
    }
}
