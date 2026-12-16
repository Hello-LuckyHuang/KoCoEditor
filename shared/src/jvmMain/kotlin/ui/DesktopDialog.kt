package com.helloluckyhuang.mytextediter.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.*

// Keep the modal barrier until the exit animation finishes. Only the first
// click/keypress may schedule an action, including destructive operations.
internal class DialogExit {
    var pending by mutableStateOf<(() -> Unit)?>(null)
        private set
    val closing get() = pending != null
    fun finish(action: () -> Unit) {
        if (!closing) pending = action
    }
    fun cancel() = finish {}
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DesktopDialog(
    title: String?, width: Dp, height: Dp, exit: DialogExit, onDismiss: () -> Unit,
    dismissible: Boolean = true, docked: Boolean = false, preview: (KeyEvent) -> Boolean = { false },
    content: @Composable ColumnScope.() -> Unit
) {
    val progress = remember { Animatable(0f) }
    val dismiss by rememberUpdatedState(onDismiss)
    val pending = exit.pending
    LaunchedEffect(pending) {
        if (pending == null) progress.animateTo(1f, tween(Appearance.duration(145), easing = LinearOutSlowInEasing))
        else {
            progress.animateTo(0f, tween(Appearance.duration(100), easing = FastOutLinearInEasing))
            dismiss()
            pending()
        }
    }
    if (docked) {
        Column(Modifier.width(382.dp).fillMaxHeight().padding(end = 6.dp)
            .graphicsLayer { alpha = progress.value }.controlSurface(Line, Island)
            .onPreviewKeyEvent {
                if (preview(it)) true
                else if (dismissible && it.type == KeyEventType.KeyDown && it.key == Key.Escape) { exit.cancel(); true }
                else false
            }) {
            Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Label(title.orEmpty(), Modifier.weight(1f), bold = true)
                if (dismissible) IconButton("x", "关闭", onClick = exit::cancel)
            }
            content()
        }
        return
    }
    Dialog(onDismissRequest = { if (dismissible) exit.cancel() }, properties = DialogProperties(
        usePlatformDefaultWidth = false, scrimColor = Color(0x330C1721), animateTransition = false,
        dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible
    )) {
        Column(Modifier.padding(16.dp).width(width).height(height)
            .graphicsLayer {
                alpha = progress.value
                scaleX = 0.98f + 0.02f * alpha
                scaleY = scaleX
                translationY = -8.dp.toPx() * (1f - alpha)
            }.shadow(10.dp, Island).controlSurface(Surface, Island, Line)
            .onPreviewKeyEvent {
                when {
                    exit.closing -> true
                    preview(it) -> true
                    it.type == KeyEventType.KeyDown && it.key == Key.Escape -> {
                        if (dismissible) exit.cancel()
                        true
                    }
                    else -> false
                }
            }) {
            if (title != null) {
                Row(Modifier.fillMaxWidth().background(Paper).padding(start = 15.dp, end = 7.dp).height(38.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(title, Modifier.weight(1f), bold = true)
                    if (dismissible) IconButton("x", "关闭  Esc", onClick = exit::cancel)
                }
            }
            content()
        }
    }
}

@Composable
internal fun WorkspaceProgress(busy: Boolean) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) {
            kotlinx.coroutines.delay(180)
            visible = true
        }
    }
    if (!visible) return
    val exit = remember { DialogExit() }
    LaunchedEffect(busy) { if (!busy) exit.cancel() }
    DesktopDialog(null, 300.dp, 82.dp, exit, onDismiss = { visible = false }, dismissible = false) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Label("正在处理文件…")
        }
    }
}
