package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import kotlinx.coroutines.delay

@Composable
internal fun WindowNotifications(ws: Workspace) {
    val prefs = Appearance.current
    if (prefs.quietNotifications) {
        if (ws.notices.isNotEmpty()) SideEffect { ws.notices.clear() }
        return
    }
    val editor = ws.active
    val external = editor?.external == true
    val progress = editor?.takeIf { it.busy }?.progress.orEmpty()
    var showProgress by remember(editor, progress) { mutableStateOf(false) }
    if (progress.isNotEmpty()) LaunchedEffect(editor, progress) {
        delay(450)
        showProgress = true
    }
    if (ws.notices.isEmpty() && !external && !showProgress) return
    Box(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 44.dp,
        bottom = if (prefs.statusBar) 36.dp else 12.dp), contentAlignment = Alignment.BottomEnd) {
        Column(Modifier.width(358.dp).verticalScroll(rememberScrollState(), reverseScrolling = true),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (external) key(editor) {
                NoticeCard("磁盘文件已更改或移除 · " + editor.path?.fileName, dismiss = { editor.external = false }) {
                    ButtonText("稍后提醒") { editor.external = false }
                    ButtonText("重新加载") { if (!ws.blocked) ws.reload(editor) }
                }
            }
            if (showProgress) NoticeCard(progress)
            for (notice in ws.notices) key(notice) {
                NoticeCard(notice.text, autoClose = true, dismiss = { ws.notices.remove(notice) })
            }
        }
    }
}

@Composable
private fun NoticeCard(text: String, autoClose: Boolean = false, dismiss: (() -> Unit)? = null,
                       actions: (@Composable RowScope.() -> Unit)? = null) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    val currentDismiss by rememberUpdatedState(dismiss)
    LaunchedEffect(hovered, autoClose) {
        if (autoClose && !hovered) {
            delay(4500)
            visible.targetState = false
        }
    }
    if (visible.isIdle && !visible.currentState && !visible.targetState) {
        LaunchedEffect(Unit) { currentDismiss?.invoke() }
    }
    AnimatedVisibility(visible, enter = fadeIn(tween(Appearance.duration(120))) +
        slideInVertically(tween(Appearance.duration(145))) { it / 4 },
        exit = fadeOut(tween(Appearance.duration(100))) + shrinkVertically(tween(Appearance.duration(130)))) {
        Column(Modifier.fillMaxWidth().shadow(5.dp, Island).controlSurface(Surface, Island, Line)
            .hoverable(source).semantics { liveRegion = LiveRegionMode.Polite }.padding(10.dp, 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon("bell", Accent)
                BasicText(text, Modifier.weight(1f).heightIn(max = 112.dp).verticalScroll(rememberScrollState()),
                    style = LocalUiStyle.current.copy(color = InkColor))
                if (dismiss != null) IconButton("x", "关闭通知", compact = true) { visible.targetState = false }
            }
            if (actions != null) Row(Modifier.fillMaxWidth().padding(top = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), content = actions)
        }
    }
}
