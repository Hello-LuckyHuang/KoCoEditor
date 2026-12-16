package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.helloluckyhuang.mytextediter.app.loadDocument
import com.helloluckyhuang.mytextediter.app.Loaded
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.app.StartupTrace
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.AppIcon
import com.helloluckyhuang.mytextediter.ui.components.LocalUiStyle
import com.helloluckyhuang.mytextediter.ui.components.Palette
import com.helloluckyhuang.mytextediter.ui.settings.themeDefaults
import com.helloluckyhuang.mytextediter.workspace.restoreSession
import com.helloluckyhuang.mytextediter.workspace.Workspace
import java.nio.file.Path
import kotlinx.coroutines.launch
import org.jetbrains.skia.impl.Library

private class EditorWindowState(val initial: Loaded, val trace: StartupTrace? = null, val startup: Boolean = false, val folder: Path? = null)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
fun launchEditor(args: Array<String>) {
    val trace = StartupTrace.fromEnvironment()
    val read = java.util.concurrent.CompletableFuture.supplyAsync {
        // Read persisted display settings alongside native library startup.
        Appearance.current
        try { loadDocument(args.firstOrNull()?.let { Path.of(it) }) }
        catch (e: Exception) { loadDocument(null).copy(error = e.message ?: "无法打开文件") }
    }
    Library.staticLoad()
    application {
        val prefs = Appearance.current
        val dark = when (prefs.mode) {
            "深色" -> true
            "浅色" -> false
            else -> androidx.compose.foundation.isSystemInDarkTheme()
        }
        val colors = remember(prefs, dark) {
            val id = if (dark) "theme.dark.${prefs.dark}" else "theme.light.${prefs.light}"
            val values = prefs.extra[id]?.split(",")?.takeIf { it.size == themeDefaults(dark).size && it.all { hex -> hex.matches(Regex("#[0-9A-Fa-f]{6}")) } }
            (values ?: themeDefaults(dark)).map { 0xFF000000.toInt() or it.drop(1).toInt(16) }
        }
        SideEffect { Palette.dark = dark; Palette.editor = colors }
        val icon = remember(prefs.icon) { AppIcon(when (prefs.icon) {
            "松绿" -> Color(0xFF006955)
            "紫罗兰" -> Color(0xFF69499B)
            else -> Color(0xFF3F6093)
        }) }
        val projects = remember { mutableStateMapOf<Workspace, () -> Unit>() }
        val windows = remember { mutableStateListOf(EditorWindowState(read.join(), trace, startup = true)) }
        if (windows.isEmpty()) exitApplication()
        for (tab in windows) key(tab) {
            val scope = rememberCoroutineScope()
            val workspace = remember {
                Workspace(scope, tab.initial, { windows.add(EditorWindowState(loadDocument(null))) }, { windows.remove(tab) },
                    { windows.add(EditorWindowState(it)) },
                    { windows.add(EditorWindowState(loadDocument(null), folder = it)) })
            }
            DisposableEffect(workspace) { onDispose { workspace.dispose() } }
            val bounds = remember {
                if (Appearance.current.rememberBounds) Appearance.bounds() else null
            }
            val windowState = rememberWindowState(
                width = (bounds?.width ?: 1060).dp, height = (bounds?.height ?: 720).dp,
                position = bounds?.let { WindowPosition(it.x.dp, it.y.dp) }
                    ?: WindowPosition.Aligned(androidx.compose.ui.Alignment.Center))
            LaunchedEffect(workspace) {
                tab.folder?.let { workspace.openProject(it) }
                if (tab.startup && args.isEmpty() && workspace.active == null && !workspace.blocked) {
                    workspace.restoreSession(automatic = true)
                }
            }
            val bindings = remember(workspace) { ShortcutBindings() }
            val shift = remember(workspace) { DoubleShift() }
            val customTitle = remember { !prefs.systemTitle }
            Window(
                undecorated = customTitle,
                onCloseRequest = workspace::closeWindow,
                onPreviewKeyEvent = { bindings.handle(it, workspace) || shift.handle(it, workspace) },
                state = windowState,
                title = workspace.active?.title ?: NAME, icon = icon
            ) {
                DisposableEffect(workspace, window) {
                    val previousDrop = window.dropTarget
                    val drop = java.awt.dnd.DropTarget(window, object : java.awt.dnd.DropTargetAdapter() {
                        override fun drop(event: java.awt.dnd.DropTargetDropEvent) {
                            val flavor = java.awt.datatransfer.DataFlavor.javaFileListFlavor
                            if (workspace.blocked || !event.isDataFlavorSupported(flavor)) { event.rejectDrop(); return }
                            event.acceptDrop(java.awt.dnd.DnDConstants.ACTION_COPY)
                            val file = runCatching { (event.transferable.getTransferData(flavor) as List<*>).firstOrNull() as? java.io.File }.getOrNull()
                            event.dropComplete(file != null)
                            if (file != null) scope.launch {
                                val directory = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { file.isDirectory }
                                if (directory) workspace.dropped(file.toPath()) else workspace.open(file.toPath())
                            }
                        }
                    })
                    projects[workspace] = {
                        windowState.isMinimized = false
                        window.toFront()
                        window.requestFocus()
                    }
                    onDispose {
                        if (window.dropTarget === drop) window.dropTarget = previousDrop
                        projects.remove(workspace)
                        if (tab.trace == null && Appearance.current.rememberBounds && windowState.placement == WindowPlacement.Floating)
                            Appearance.saveBounds(window.bounds)
                    }
                }
                val scrollbars = LocalScrollbarStyle.current
                val density = LocalDensity.current
                val scale = (prefs.zoom.removeSuffix("%").toIntOrNull() ?: 100).coerceIn(75, 200) / 100f
                val style = remember(prefs.uiFont, prefs.uiSize, prefs.uiWeight) {
                    TextStyle(fontFamily = prefs.uiFont.takeUnless { it == "系统字体" }?.let { FontFamily(it) },
                        fontSize = (prefs.uiSize.toIntOrNull() ?: 13).coerceIn(10, 20).sp,
                        fontWeight = FontWeight((prefs.uiWeight.toIntOrNull() ?: 400).coerceIn(100, 900)))
                }
                CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale),
                    LocalUiStyle provides style, LocalProjectWindows provides projects, LocalScrollbarStyle provides remember(scrollbars) { scrollbars.copy(shape = CircleShape) }) {
                    EditorWindow(workspace, tab.trace)
                }
                if (tab.trace != null) LaunchedEffect(tab.trace) {
                    tab.trace.finish()
                    if (System.getenv("MTE_BENCH_EXIT") == "1" && workspace.active?.dirty != true) windows.remove(tab)
                }
            }
        }
    }
}
