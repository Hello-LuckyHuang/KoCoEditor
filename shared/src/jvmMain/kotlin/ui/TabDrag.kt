package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.unit.*
import com.helloluckyhuang.mytextediter.app.Editor
import com.helloluckyhuang.mytextediter.terminal.TerminalSession
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import kotlin.math.roundToInt

private class Strip(val bounds: Rect, val state: LazyListState)
private class Drop(val group: EditorGroup, val index: Int, val marker: Rect?, val bounds: Rect = group.bounds)
private class TabDrag(val ws: Workspace) {
    val strips = mutableMapOf<EditorGroup, Strip>()
    var hiddenDock = Rect.Zero
    var tab by mutableStateOf<DockTab?>(null)
    var point by mutableStateOf(Offset.Zero)
    var drop by mutableStateOf<Drop?>(null)

    fun update(source: EditorGroup, at: Offset) {
        point = at
        drop = destination(source, at)
    }

    private fun destination(source: EditorGroup, at: Offset): Drop? {
        val bottom = ws.groups.bottom
        if (!ws.terminal.visible && at in hiddenDock) return Drop(bottom, bottom.items.size, null, hiddenDock)
        val group = if (ws.terminal.visible && at in bottom.bounds) bottom
            else ws.groups.leaves.firstOrNull { at in it.bounds } ?: return null
        val strip = strips[group]
        if (strip == null || at !in strip.bounds)
            return if (group === source) null else Drop(group, group.items.size, null)
        val items = strip.state.layoutInfo.visibleItemsInfo
        val x = at.x - strip.bounds.left
        val before = items.firstOrNull { x < it.offset + it.size / 2f }
        val index = before?.index ?: items.lastOrNull()?.let { it.index + 1 } ?: 0
        val edge = before?.offset ?: items.lastOrNull()?.let { it.offset + it.size } ?: 0
        val px = (strip.bounds.left + edge).coerceIn(strip.bounds.left, strip.bounds.right)
        return Drop(group, index, Rect(px, strip.bounds.top, px, strip.bounds.bottom))
    }

    fun clear() { tab = null; drop = null }
}

private val LocalDrag = staticCompositionLocalOf<TabDrag> { error("Missing tab drag surface") }

@Composable
internal fun Modifier.dropStrip(group: EditorGroup, state: LazyListState): Modifier {
    val drag = LocalDrag.current
    DisposableEffect(group, state) {
        onDispose { if (drag.strips[group]?.state === state) drag.strips.remove(group) }
    }
    return onGloballyPositioned { drag.strips[group] = Strip(it.boundsInRoot(), state) }
}

@Composable
internal fun Modifier.dragTab(group: EditorGroup, editor: DockTab): Modifier {
    val drag = LocalDrag.current
    val position = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { position[0] = it }.pointerInput(group, editor, drag) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEvent.buttons.isPrimaryPressed || drag.ws.blocked) return@awaitEachGesture
            val coordinates = position[0] ?: return@awaitEachGesture
            val start = coordinates.localToRoot(down.position)
            var moving = false
            try {
                while (coordinates.isAttached) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!coordinates.isAttached) break
                    val at = coordinates.localToRoot(change.position)
                    if (!moving) {
                        if (!change.pressed) break
                        if ((at - start).getDistance() < viewConfiguration.touchSlop) continue
                        moving = true
                        drag.tab = editor
                    }
                    change.consume()
                    if (drag.tab !== editor) break
                    drag.update(group, at)
                    if (!change.pressed) {
                        drag.drop?.let { drag.ws.dropTab(group, editor, it.group, it.index) }
                        break
                    }
                }
            } finally {
                if (moving) drag.clear()
            }
        }
    }
}

@Composable
internal fun EditorSurfaceWithDrag(ws: Workspace, content: @Composable () -> Unit) {
    val dockHeight = with(androidx.compose.ui.platform.LocalDensity.current) { 44.dp.toPx() }
    val drag = remember(ws) { TabDrag(ws) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned {
        origin = it.positionInRoot()
        val bounds = it.boundsInRoot()
        drag.hiddenDock = bounds.copy(top = bounds.bottom - minOf(bounds.height / 4, dockHeight))
    }.onPreviewKeyEvent {
        if (drag.tab != null && it.key == Key.Escape && it.type == KeyEventType.KeyDown) {
            drag.clear()
            true
        } else false
    }) {
        CompositionLocalProvider(LocalDrag provides drag, content = content)
        val editor = drag.tab ?: return@Box
        val color = Accent
        Canvas(Modifier.matchParentSize()) {
            val drop = drag.drop ?: return@Canvas
            val rect = drop.bounds.translate(-origin)
            val marker = drop.marker?.translate(-origin)
            if (marker == null) drawRoundRect(color.copy(alpha = .09f), rect.topLeft, rect.size, CornerRadius(6.dp.toPx()))
            drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(6.dp.toPx()), Stroke(1.5.dp.toPx()))
            if (marker != null) drawLine(color, marker.topLeft, marker.bottomLeft, 3.dp.toPx())
        }
        val title = when (editor) {
            is Editor -> editor.path?.fileName?.toString() ?: editor.virtualName ?: "未命名"
            is TerminalSession -> editor.name
            else -> return@Box
        }
        Label(if (drag.drop?.group === ws.groups.bottom && !ws.terminal.visible) "移至下边栏 · $title" else title,
            Modifier.offset {
                val p = drag.point - origin
                IntOffset(p.x.roundToInt() + 10.dp.roundToPx(), p.y.roundToInt() +
                    (if (drag.drop?.group === ws.groups.bottom) -38.dp else 12.dp).roundToPx())
            }.widthIn(max = 230.dp).controlSurface(Surface, CompactShape, Accent)
                .padding(horizontal = 10.dp, vertical = 5.dp))
    }
}
