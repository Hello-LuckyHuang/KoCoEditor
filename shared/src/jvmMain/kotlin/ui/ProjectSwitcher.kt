package com.helloluckyhuang.mytextediter.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.helloluckyhuang.mytextediter.app.Prompt
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.ProjectHistory
import com.helloluckyhuang.mytextediter.workspace.Workspace
import java.nio.file.Path
import kotlin.random.Random
import kotlinx.coroutines.*

internal val LocalProjectWindows = staticCompositionLocalOf<Map<Workspace, () -> Unit>> { emptyMap() }

private val Path.projectName get() = fileName?.toString() ?: toString()

private fun projectInitials(name: String): String {
    val first = name.codePoints().filter { Character.isLetterOrDigit(it) }.findFirst().orElse(name.codePointAt(0))
    if (Character.UnicodeScript.of(first) == Character.UnicodeScript.HAN) return Character.toString(first)

    val latin = name.filter { it in 'A'..'Z' || it in 'a'..'z' || it.isDigit() }
    val capitals = latin.filter { it.isUpperCase() || it.isDigit() }
    return (if (capitals.length >= 2) capitals else latin).take(2).uppercase()
        .ifEmpty { Character.toString(first) }
}

private fun projectGradient(path: Path): Brush {
    // Seed by project so both badge sizes keep the same colors across launches.
    val random = Random(path.hashCode())
    val hue = random.nextFloat() * 360f
    val nearby = (hue + random.nextInt(10, 25)) % 360f
    return Brush.linearGradient(listOf(Color.hsv(hue, 0.64f, 0.61f), Color.hsv(nearby, 0.78f, 0.46f)))
}

@Composable
private fun Badge(path: Path, compact: Boolean) {
    val letters = remember(path) { projectInitials(path.projectName) }
    val gradient = remember(path) { projectGradient(path) }
    val single = letters.codePointCount(0, letters.length) == 1
    val maxSize = if (compact) { if (single) 12.sp else 10.sp } else { if (single) 16.sp else 13.sp }
    Box(Modifier.size(if (compact) 19.dp else 26.dp).background(gradient, if (compact) CompactShape else ControlShape)
        .padding(horizontal = 1.dp), contentAlignment = Alignment.Center) {
        BasicText(letters, style = TextStyle(color = Color.White, fontWeight = FontWeight.Medium),
            autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = maxSize, stepSize = 0.5.sp),
            softWrap = false, maxLines = 1)
    }
}

@Composable
internal fun ProjectSwitcher(ws: Workspace, expanded: Boolean, offset: Int, toggle: (Boolean) -> Unit) {
    val root = ws.root
    val source = remember { MutableInteractionSource() }
    Box(Modifier.padding(start = 4.dp)) {
        Row(Modifier.height(27.dp).choiceSurface(source, expanded, Selected)
            .semantics { contentDescription = "切换项目" }
            .clickable(source, indication = null, role = Role.Button) { toggle(!expanded) }
            .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (root != null) Badge(root, true) else Icon("folder", Muted)
            Label(root?.projectName ?: "项目", Modifier.widthIn(max = 154.dp))
            Icon("chevron-right", Muted, Modifier.size(13.dp).rotate(if (expanded) -90f else 90f))
        }
        if (expanded) ProjectPopup(ws, offset) { toggle(false) }
    }
}

private class ProjectEntry(val title: String, val icon: String = "", val path: Path? = null,
    val section: String? = null, val recent: Boolean = false, val run: () -> Unit)

private fun shortPath(path: Path): String {
    val home = Path.of(System.getProperty("user.home"))
    return if (path.startsWith(home)) "~\\" + home.relativize(path) else path.toString()
}

@Composable
private fun ProjectPopup(ws: Workspace, offset: Int, dismiss: () -> Unit) {
    val windows = LocalProjectWindows.current
    val scope = rememberCoroutineScope()
    var history by remember { mutableStateOf<List<Path>>(emptyList()) }
    suspend fun refresh(remove: Path? = null) {
        try {
            history = if (!Appearance.current.recentDirs) emptyList() else if (remove == null) ProjectHistory.recent() else ProjectHistory.record(remove, remove = true)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { ws.message("无法更新最近项目") }
    }
    LaunchedEffect(Unit) { refresh() }
    val entries = buildList {
        add(ProjectEntry("新建项目…", "plus") { ws.prompt = Prompt.Project(false) })
        add(ProjectEntry("打开…", "folder") { ws.chooseFolder() })
        add(ProjectEntry("克隆仓库…", "git-branch") { ws.prompt = Prompt.Project(true) })
        if (ws.root != null) add(ProjectEntry("关闭文件夹", "x") { ws.useFolder(null) })
        val opened = mutableSetOf<Path>()
        val workspaces = listOf(ws) + windows.keys.filter { it !== ws }
        for (other in workspaces) {
            val path = other.root ?: continue
            if (!opened.add(path)) continue
            add(ProjectEntry(path.projectName, path = path, section = if (opened.size == 1) "打开的项目" else null) {
                if (other === ws) ws.sidebar = true else windows[other]?.invoke()
            })
        }
        history.filterNot { it in opened }.forEach { path ->
            add(ProjectEntry(path.projectName, path = path, recent = true) {
                ws.openProject(path)
            })
        }
    }
    var selected by remember { mutableIntStateOf(-1) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maxHeight = with(LocalDensity.current) {
        (windowHeight.toDp() - 48.dp).coerceIn(1.dp, 525.dp)
    }
    val recentStart = entries.indexOfFirst { it.recent }.let { if (it < 0) entries.size else it }
    fun pick(item: ProjectEntry) { dismiss(); item.run() }
    fun forget(path: Path) { selected = -1; scope.launch { refresh(path) } }
    Popup(alignment = Alignment.TopStart, offset = IntOffset(0, offset + 3),
        properties = PopupProperties(focusable = true), onDismissRequest = dismiss,
        onPreviewKeyEvent = {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.Escape -> { dismiss(); true }
                Key.DirectionDown -> { selected = (selected + 1) % entries.size; true }
                Key.DirectionUp -> { selected = if (selected <= 0) entries.lastIndex else selected - 1; true }
                Key.Enter -> { entries.getOrNull(selected)?.let(::pick); true }
                Key.Delete -> { entries.getOrNull(selected)?.takeIf { it.recent }?.path?.let(::forget); true }
                else -> false
            }
        }) {
        Column(Modifier.width(398.dp).heightIn(max = maxHeight)
            .controlSurface(Surface, Island, Line).padding(5.dp)) {
            val hasRecent = recentStart < entries.size
            // Keep room for the recent list even with many open project windows.
            val reserved = if (hasRecent) minOf(132.dp, maxHeight * .45f) else 0.dp
            ProjectList(entries.subList(0, recentStart), 0, selected, ws.root, ::pick, ::forget,
                Modifier.heightIn(max = (maxHeight - 10.dp - reserved).coerceAtLeast(0.dp)))
            if (hasRecent) {
                ProjectSection("最近的项目")
                ProjectList(entries.subList(recentStart, entries.size), recentStart, selected,
                    ws.root, ::pick, ::forget, Modifier.weight(1f, fill = false))
            }
        }
    }
}

@Composable
private fun ProjectSection(title: String) {
    Box(Modifier.padding(6.dp, 5.dp).fillMaxWidth().height(1.dp).background(Line))
    Label(title, Modifier.padding(start = 9.dp, bottom = 4.dp), Muted, true)
}

@Composable
private fun ProjectList(entries: List<ProjectEntry>, start: Int, selected: Int, root: Path?,
    pick: (ProjectEntry) -> Unit, forget: (Path) -> Unit, modifier: Modifier) {
    val list = rememberLazyListState()
    Box(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxWidth().padding(end = 10.dp), state = list) {
            itemsIndexed(entries) { index, entry ->
                val i = start + index
                entry.section?.let { ProjectSection(it) }
                val interaction = remember { MutableInteractionSource() }
                val hover by interaction.collectIsHoveredAsState()
                val path = entry.path
                Row(Modifier.fillMaxWidth().height(if (path == null) 29.dp else 49.dp)
                    .choiceSurface(interaction, selected == i)
                    .clickable(interaction, indication = null) { pick(entry) }.padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (path == null) {
                        Icon(entry.icon)
                        Label(entry.title)
                        if (i == 1) { Spacer(Modifier.weight(1f)); Label("Ctrl+Shift+O", color = Muted) }
                    } else {
                        Badge(path, false)
                        Column(Modifier.weight(1f)) {
                            Label(entry.title, bold = path == root)
                            BasicText(remember(path) { shortPath(path) }, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = TextStyle(color = Muted, fontSize = 12.sp))
                        }
                        if (entry.recent && (hover || selected == i)) {
                            IconButton("x", "从最近项目移除", compact = true) { forget(path) }
                        } else if (path == root) Label("当前", color = Accent)
                    }
                }
            }
        }
        if (list.canScrollForward || list.canScrollBackward) {
            VerticalScrollbar(rememberScrollbarAdapter(list),
                Modifier.matchParentSize().wrapContentWidth(Alignment.End))
        }
    }
    val target = selected - start
    LaunchedEffect(target, entries.size) {
        if (target in entries.indices && list.layoutInfo.visibleItemsInfo.none {
                it.index == target && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset
            }) list.scrollToItem(target)
    }
}
