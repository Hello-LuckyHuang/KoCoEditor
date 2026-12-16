package com.helloluckyhuang.mytextediter.ui.explorer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.ui.*
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import kotlinx.coroutines.*
import java.nio.file.Path
import kotlin.io.path.name

@Suppress("DEPRECATION")
@Composable
internal fun Explorer(ws: Workspace) {
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val tree = ws.tree
    val base = ws.root
    val clipboard = LocalClipboardManager.current
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<Path?>(null) }
    var menu by remember { mutableStateOf<IntOffset?>(null) }
    var drop by remember { mutableStateOf<Path?>(null) }
    var prefix by remember { mutableStateOf("") }
    var last by remember { mutableLongStateOf(0L) }
    val path = ws.active?.path
    LaunchedEffect(path, base) { if (path != null) tree.reveal(path) }
    LaunchedEffect(tree.rows, path) {
        val i = tree.rows.indexOfFirst { it.path == path }
        if (i >= 0 && path in tree.selected && list.layoutInfo.visibleItemsInfo.none { it.index == i }) list.scrollToItem(i)
    }
    fun open(node: Node, pin: Boolean = false) {
        if (node.directory) tree.toggle(node.path) else ws.open(node.path, pin = pin)
    }
    fun keyboard(event: KeyEvent): Boolean {
        if (tree.operation == Operation.Rename || event.type != KeyEventType.KeyDown || ws.blocked) return false
        val rows = tree.rows
        val i = rows.indexOfFirst { it.path == current }
        val node = rows.getOrNull(i)
        fun go(index: Int) {
            val p = rows.getOrNull(index)?.path ?: return
            tree.select(p, false, event.isShiftPressed)
            current = p
            if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) scope.launch { list.scrollToItem(index) }
        }
        if (event.isCtrlPressed) when (event.key) {
            Key.C -> tree.copy(false)
            Key.X -> tree.copy(true)
            Key.V -> tree.destination()?.let { tree.paste(it) }
            Key.A -> tree.selected = rows.map { it.path }.toSet()
            else -> return false
        } else when (event.key) {
            Key.DirectionUp -> go((i - 1).coerceAtLeast(0))
            Key.DirectionDown -> go(i + 1)
            Key.DirectionRight -> if (node != null && node.directory && node.path !in tree.expanded) open(node) else go(i + 1)
            Key.DirectionLeft -> if (node != null && node.path in tree.expanded) tree.collapse(node.path)
                else go(rows.indexOfFirst { it.path == node?.path?.parent })
            Key.Enter -> node?.let { open(it) }
            Key.F2 -> if (tree.selected.size == 1) tree.operation = Operation.Rename
            Key.F5 -> tree.refresh()
            Key.Delete -> if (tree.selected.isNotEmpty()) tree.operation = Operation.Trash
            Key.Escape -> ws.refocus()
            else -> {
                val c = event.utf16CodePoint.toChar()
                if (!c.isLetterOrDigit() && c !in "._-") return false
                val now = System.currentTimeMillis()
                prefix = (if (now - last < 800) prefix else "") + c
                last = now
                go(rows.indexOfFirst { it.path.name.startsWith(prefix, true) })
            }
        }
        return true
    }
    Column(Modifier.width(ws.width.dp).fillMaxHeight().clip(Island).background(Color(0xFFFAFBFC))) {
        Row(Modifier.fillMaxWidth().height(36.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Label("项目", Modifier.weight(1f), bold = true)
            if (base != null) {
                IconButton("file-plus-2", "新建文件") { tree.operation = Operation.File }
                IconButton("folder-plus", "新建文件夹") { tree.operation = Operation.Folder }
                IconButton("refresh-cw", "刷新  F5") { tree.refresh() }
                IconButton("chevrons-down-up", "全部折叠") { tree.collapse(base) }
            }
            IconButton("minus", "收起侧栏  Alt+1") { ws.sidebar = false }
        }
        if (base == null) {
            Box(Modifier.fillMaxWidth().padding(top = 20.dp), contentAlignment = Alignment.Center) {
                ButtonText("打开文件夹…", primary = true, onClick = ws::chooseFolder)
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                ButtonText("恢复上次工作区") { ws.restoreSession() }
            }
        } else {
            val rootInteraction = remember { MutableInteractionSource() }
            Row(Modifier.padding(horizontal = 4.dp).fillMaxWidth().height(29.dp)
                .choiceSurface(rootInteraction, rest = Chrome)
                .clickable(rootInteraction, indication = null) { tree.selected = emptySet(); current = null }
                .padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                FileIcon(base, true, true)
                Label(base.name.ifBlank { base.toString() }, Modifier.weight(1f).padding(start = 6.dp), bold = true)
                IconButton("ellipsis", "项目操作") { tree.selected = emptySet(); menu = IntOffset.Zero }
            }
            if (tree.error.isNotEmpty()) {
                val dismiss = remember { MutableInteractionSource() }
                Label(tree.error, Modifier.padding(horizontal = 4.dp).choiceSurface(dismiss)
                    .clickable(dismiss, indication = null) { tree.error = "" }.padding(4.dp), Color(0xFFA43C36))
            }
            Box(Modifier.fillMaxWidth().weight(1f).focusRequester(focus).onPreviewKeyEvent(::keyboard).focusable()
                .pointerInput(base) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull() ?: continue
                            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { c.position.y.toInt() in it.offset until it.offset + it.size }
                            val node = item?.let { tree.rows.getOrNull(it.index) }
                            if (e.type == PointerEventType.Press) {
                                focus.requestFocus()
                                current = node?.path
                                if (node == null) tree.selected = emptySet()
                                else if (e.buttons.isSecondaryPressed && node.path !in tree.selected)
                                    tree.select(node.path, false, false)
                                if (e.buttons.isSecondaryPressed) menu = IntOffset(c.position.x.toInt(), c.position.y.toInt())
                                if (e.buttons.isTertiaryPressed && node?.directory == false) ws.open(node.path, pin = true)
                            }
                        }
                    }
                }) {
                LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state = list) {
                    items(tree.rows, key = { it.path }) { node ->
                        val p = node.path
                        val expanded = p in tree.expanded
                        val interaction = remember { MutableInteractionSource() }
                        val hover by interaction.collectIsHoveredAsState()
                        val bg = when {
                            drop == p -> Color(0xFFB9D7FA)
                            p in tree.selected -> Selected
                            hover -> Chrome
                            else -> Color.Transparent
                        }
                        Row(Modifier.animateItem(fadeInSpec = tween(140), placementSpec = tween(160), fadeOutSpec = tween(100))
                            .padding(horizontal = 4.dp).fillMaxWidth().height(25.dp)
                            .controlSurface(bg, CompactShape).hoverable(interaction)
                            .pointerInput(p) {
                                var clicked = 0L
                                awaitEachGesture {
                                    val down = awaitFirstDown(false)
                                    if (!currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                                    val mods = currentEvent.keyboardModifiers
                                    if (p !in tree.selected || mods.isCtrlPressed || mods.isShiftPressed)
                                        tree.select(p, mods.isCtrlPressed, mods.isShiftPressed)
                                    val top = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == p }?.offset ?: 0
                                    var dragging = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull() ?: break
                                        if (!change.pressed) {
                                            if (dragging) {
                                                val target = drop
                                                drop = null
                                                if (target != null && target !in tree.selected) tree.paste(target, true, !event.keyboardModifiers.isCtrlPressed)
                                            } else if (!mods.isCtrlPressed && !mods.isShiftPressed) {
                                                tree.select(p, false, false)
                                                open(node, down.uptimeMillis - clicked < 450)
                                                clicked = down.uptimeMillis
                                            }
                                            break
                                        }
                                        if ((change.position - down.position).getDistance() > 5.dp.toPx()) dragging = true
                                        if (dragging) {
                                            change.consume()
                                            val y = top + change.position.y.toInt()
                                            val target = list.layoutInfo.visibleItemsInfo.firstOrNull { y in it.offset until it.offset + it.size }
                                            drop = target?.let { tree.rows.getOrNull(it.index) }?.takeIf { it.directory }?.path
                                        }
                                    }
                                }
                            }.padding(start = (6 + node.depth * 15).dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (node.directory) {
                                val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(140))
                                Icon("chevron-right", Muted, Modifier.size(15.dp).rotate(angle))
                            } else Spacer(Modifier.width(15.dp))
                            FileIcon(p, node.directory, expanded)
                            if (tree.operation == Operation.Rename && tree.selected.singleOrNull() == p) {
                                val input = rememberTextFieldState(p.name, TextRange(0, if (node.directory) p.name.length
                                    else p.name.lastIndexOf('.').takeIf { it > 0 } ?: p.name.length))
                                val rename = remember { FocusRequester() }
                                var active by remember { mutableStateOf(false) }
                                LaunchedEffect(Unit) { rename.requestFocus() }
                                Field(input, Modifier.weight(1f).focusRequester(rename).onFocusChanged {
                                    if (active && !it.hasFocus) tree.operation = null
                                    active = it.hasFocus
                                }.onPreviewKeyEvent {
                                    if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                                        tree.operation = null
                                        focus.requestFocus()
                                        true
                                    } else false
                                }, submit = {
                                    tree.operation = null
                                    if (input.text.toString() != p.name) tree.perform(Operation.Rename, input.text.toString())
                                    focus.requestFocus()
                                })
                            } else Label(p.name, Modifier.weight(1f).padding(start = 6.dp), if (path == p) Accent else InkColor, path == p)
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                menu?.let { point ->
                    val one = tree.selected.singleOrNull()
                    val commands = buildList {
                        add(Command("新建文件…") { tree.operation = Operation.File })
                        add(Command("新建文件夹…") { tree.operation = Operation.Folder })
                        if (one != null) {
                            add(Command("重命名…", "F2") { tree.operation = Operation.Rename })
                            add(Command("复制绝对路径") { clipboard.setText(AnnotatedString(one.toString())) })
                            add(Command("复制相对路径") { clipboard.setText(AnnotatedString(base.relativize(one).toString())) })
                            add(Command("复制文件名") { clipboard.setText(AnnotatedString(one.name)) })
                        }
                        if (tree.selected.isNotEmpty()) {
                            add(Command("复制", "Ctrl+C") { tree.copy(false) })
                            add(Command("剪切", "Ctrl+X") { tree.copy(true) })
                            add(Command("移到回收站…", "Delete") { tree.operation = Operation.Trash })
                        }
                        if (tree.canPaste) add(Command("粘贴", "Ctrl+V") { tree.destination()?.let { tree.paste(it) } })
                        val target = one ?: base
                        add(Command("在资源管理器中显示") { tree.system(target,"reveal") })
                        add(Command("在终端中打开") { tree.system(target,"terminal") })
                        if (one != null) add(Command("使用系统默认程序打开") { tree.system(one,"open") })
                        add(Command("属性") { tree.system(target,"properties") })
                        add(Command(if (tree.hidden) "不显示隐藏文件" else "显示隐藏文件") { tree.hidden = !tree.hidden; tree.refresh() })
                        add(Command("刷新", "F5") { tree.refresh() })
                        add(Command("打开其他文件夹…", run = ws::chooseFolder))
                    }
                    CommandPopup(point, commands) { menu = null }
                }
            }
            tree.operation?.takeUnless { it == Operation.Rename }?.let { op ->
                val input = rememberTextFieldState()
                val field = remember { FocusRequester() }
                val trash = op == Operation.Trash
                val paths = remember(op) { tree.topLevel() }
                val affected = if (trash) ws.tabsUnder(paths) else emptyList()
                val dirty = affected.count { it.dirty || it.doc.loadingEdit || it.doc.hasPendingCommands }
                fun close() { tree.operation = null }
                fun submit() { close(); tree.perform(op, input.text.toString(), paths) }
                DialogWindow(::close, title = op.label, state = rememberDialogState(width = 440.dp, height = if (trash) 218.dp else 185.dp),
                    resizable = false, onPreviewKeyEvent = {
                        if (it.key == Key.Escape && it.type == KeyEventType.KeyDown) { close(); true } else false
                    }) {
                    Column(Modifier.fillMaxSize().background(Paper).padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (trash) {
                            Label("将选中的 ${paths.size} 项及其内容移到回收站？", bold = true)
                            Label(paths.joinToString(limit = 5) { it.name })
                            if (dirty > 0) {
                                Label("将关闭 ${affected.size} 个标签，并丢弃其中 $dirty 个标签的未保存修改。", color = Color(0xFFA43C36))
                            } else if (affected.isNotEmpty()) Label("将自动关闭 ${affected.size} 个相关标签。")
                            Spacer(Modifier.weight(1f))
                        } else {
                            Label(tree.destination().toString())
                            Field(input, Modifier.fillMaxWidth().focusRequester(field), submit = ::submit)
                            LaunchedEffect(Unit) { field.requestFocus() }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            ButtonText("取消", onClick = ::close)
                            ButtonText(if (dirty > 0) "丢弃修改并移到回收站" else op.label, primary = true, onClick = ::submit)
                        }
                    }
                }
            }
        }
    }
    val resizeCursor = remember { PointerIcon(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.E_RESIZE_CURSOR)) }
    val divider = remember { MutableInteractionSource() }
    val hovered by divider.collectIsHoveredAsState()
    val dragging by divider.collectIsDraggedAsState()
    Box(Modifier.width(7.dp).fillMaxHeight().pointerHoverIcon(resizeCursor).hoverable(divider)
        .draggable(rememberDraggableState { delta -> ws.width = (ws.width + delta / density).coerceIn(205f, 480f) },
            Orientation.Horizontal, interactionSource = divider), contentAlignment = Alignment.Center) {
        if (hovered || dragging) {
            Box(Modifier.padding(vertical = 6.dp).width(2.dp).fillMaxHeight()
                .background(if (dragging) Accent else Muted, CompactShape))
        }
    }
}
