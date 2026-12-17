package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import java.awt.Cursor

@Composable
private fun Split(horizontal: Boolean, ratio: Float, resize: (Float) -> Unit,
                  first: @Composable () -> Unit, second: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val span = if (horizontal) maxWidth else maxHeight
        val length = with(LocalDensity.current) { (span - 7.dp).toPx().coerceAtLeast(1f) }
        val min = with(LocalDensity.current) { (if (horizontal) 180.dp else 112.dp).toPx() / length }.coerceAtMost(.5f)
        val weight = ratio.coerceIn(min, 1f - min)
        val source = remember { MutableInteractionSource() }
        val hover by source.collectIsHoveredAsState()
        val drag by source.collectIsDraggedAsState()
        val pointer = remember(horizontal) {
            PointerIcon(Cursor.getPredefinedCursor(if (horizontal) Cursor.E_RESIZE_CURSOR else Cursor.N_RESIZE_CURSOR))
        }
        var dragWeight by remember { mutableFloatStateOf(weight) }
        val state = rememberDraggableState { delta ->
            dragWeight = (dragWeight + delta / length).coerceIn(min, 1f - min)
            resize(dragWeight)
        }
        @Composable fun handle() {
            val bar = if (horizontal) Modifier.width(7.dp).fillMaxHeight() else Modifier.height(7.dp).fillMaxWidth()
            Box(bar.pointerHoverIcon(pointer).hoverable(source)
                .draggable(state, if (horizontal) Orientation.Horizontal else Orientation.Vertical, interactionSource = source, onDragStarted = { dragWeight = weight })
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { resize(.5f) }) }, contentAlignment = Alignment.Center) {
                val stroke = if (horizontal) Modifier.width(2.dp).fillMaxHeight() else Modifier.height(2.dp).fillMaxWidth()
                Box(stroke.background(if (drag || hover) Accent else Line, CompactShape))
            }
        }
        if (horizontal) Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(weight)) { first() }
            handle()
            Box(Modifier.weight(1f - weight)) { second() }
        } else Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(weight)) { first() }
            handle()
            Box(Modifier.weight(1f - weight)) { second() }
        }
    }
}

@Composable
internal fun EditorPanes(ws: Workspace, node: Pane, trace: StartupTrace?) {
    when (node) {
        is Branch -> Split(node.horizontal, node.ratio, { node.ratio = it },
            { EditorPanes(ws, node.first, trace) }, { EditorPanes(ws, node.second, trace) })
        is EditorGroup -> key(node) {
            val editor = node.selected
            val session = node.active as? com.helloluckyhuang.mytextediter.terminal.TerminalSession
            Column(Modifier.fillMaxSize().onGloballyPositioned { node.bounds = it.boundsInRoot() }
                .clip(Island).background(Surface)) {
                AnimatedVisibility(node.active != null,
                    enter = expandVertically(tween(Appearance.duration(140)), expandFrom = Alignment.Top) + fadeIn(tween(Appearance.duration(120))),
                    exit = shrinkVertically(tween(Appearance.duration(140)), shrinkTowards = Alignment.Top) + fadeOut(tween(Appearance.duration(100)))) {
                    TabStrip(ws, node, trace)
                }
                if (session != null) key(session) { TerminalContent(ws.terminal, session) }
                else if (editor == null) {
                    if (node !== ws.groups.bottom) EmptyWorkspace(ws, trace)
                }
                else key(editor) {
                    @Composable fun content(inner: Boolean) {
                        val view = if (inner) node.second else node
                        val doc = editor.view(view)
                        val focused = ws.groups.key === view
                        Column(Modifier.fillMaxSize().pointerInput(doc, node, inner) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.type == PointerEventType.Press && ws.groups.key !== view) {
                                        ws.focusGroup(node, editor, inner)
                                        if (ws.groups.key !== view) event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }) {
                            if (editor in node.paired) Spacer(Modifier.fillMaxWidth().height(2.dp)
                                .background(if (focused) Accent else Line))
                            EditorContent(editor, trace, doc, focused)
                        }
                    }
                    if (editor in node.paired) Split(true, node.innerRatio, { node.innerRatio = it },
                        { content(false) }, { content(true) })
                    else content(false)
                }
            }
        }
    }
}
