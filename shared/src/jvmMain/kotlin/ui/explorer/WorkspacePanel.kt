package com.helloluckyhuang.mytextediter.ui.explorer

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.helloluckyhuang.mytextediter.app.*
import com.helloluckyhuang.mytextediter.search.SearchOptions
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.ui.*
import com.helloluckyhuang.mytextediter.ui.components.*
import com.helloluckyhuang.mytextediter.workspace.*
import kotlin.io.path.name
import kotlinx.coroutines.*

@Composable
internal fun WorkspacePanel(ws: Workspace, mode: Panel, docked: Boolean = false) {
    val root = ws.root ?: return
    val quick = mode == Panel.Quick
    val replace = mode == Panel.Replace
    val term = rememberTextFieldState()
    val value = rememberTextFieldState()
    val include = rememberTextFieldState()
    val exclude = rememberTextFieldState(Appearance.current.exclusions)
    var regex by remember { mutableStateOf(false) }
    var exact by remember { mutableStateOf(false) }
    var word by remember { mutableStateOf(false) }
    var ignore by remember { mutableStateOf(true) }
    val query = Query(term.text.toString(),SearchOptions(regex,exact,word),include.text.toString(),exclude.text.toString(),ignore,quick)
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var results by remember(query) { mutableStateOf<Results?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    var index by remember(query) { mutableIntStateOf(0) }
    var confirm by remember(query,value.text.toString()) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val exit = remember { DialogExit() }
    fun close() {
        if (saving) return
        job?.cancel()
        ws.panel = null
        ws.refocus()
    }
    fun notice(text: String) {
        status = ""
        ws.message(text)
    }
    fun open(row: ResultRow) {
        if (saving || exit.closing) return
        if (row.range != null && ws.tabs.any { it.path == row.path && it.dirty }) {
            notice("该文件有未保存的修改，保存后请重新搜索")
            return
        }
        if (row.range == null) {
            exit.finish { ws.open(row.path) }
        } else {
            val file = results?.files?.firstOrNull { it.file.path == row.path }?.file ?: return
            scope.launch {
                if (withContext(Dispatchers.IO) { file.unchanged() }) {
                    exit.finish { ws.open(row.path, hit = row.range, expected = file) }
                } else notice("文件已变化，请刷新搜索结果")
            }
        }
    }
    fun runSearch() {
        job?.cancel()
        results = null
        confirm = false
        if (!quick && query.text.isEmpty()) { status = "输入内容搜索磁盘文件"; return }
        status = "搜索中…"
        job = scope.launch {
            try {
                delay(180)
                val ui = coroutineContext
                val data = withContext(Dispatchers.IO) {
                    searchProject(root,query) { n -> withContext(ui) { status = "已扫描 $n 个文件" } }
                }
                results = data
                status = (if (quick) "显示 ${data.rows.size} 项" else "${data.files.size} 个文件，${data.files.sumOf { it.count }} 处匹配") +
                    "    跳过 ${data.skipped} 项" + if (data.truncated) "    结果已截断" else ""
                index = 0
                list.scrollToItem(0)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice(e.message ?: "搜索失败") }
            catch (_: StackOverflowError) { notice("表达式嵌套过深") }
            finally { if (job === coroutineContext[Job]) job = null }
        }
    }
    fun apply() {
        if (exit.closing) return
        val data = results ?: return
        if (data.files.isEmpty() || saving) return
        if (data.truncated) { notice("结果已截断，请缩小查找范围再替换"); return }
        val paths = data.files.map { it.file.path }.toSet()
        val opened = ws.tabs.filter { it.path in paths }
        if (opened.any { it.dirty || it.busy || it.doc.loadingEdit || it.doc.hasPendingCommands }) {
            notice("匹配文件含未保存的修改，保存并重新搜索后才能替换")
            return
        }
        if (!confirm) { confirm = true; return }
        val text = value.text.toString()
        confirm = false
        saving = true
        ws.changing = true
        scope.launch {
            try {
                val (ok,skipped) = withContext(Dispatchers.IO) { replaceProject(data.files,query,text) }
                results = null
                for (tab in opened) {
                    val path = tab.path ?: continue
                    val offset = tab.doc.offset
                    val file = data.files.first { it.file.path == path }.file
                    val loaded = withContext(Dispatchers.IO) {
                        if (file.unchanged()) null else runCatching { loadDocument(path, offset) }.getOrNull()
                    }
                    if (loaded != null && !tab.dirty) tab.install(loaded)
                }
                notice("已替换 $ok 个文件，跳过或失败 $skipped 个")
            } catch (e: Exception) { notice(e.message ?: "替换失败") }
            finally { saving = false; ws.changing = false }
        }
    }
    LaunchedEffect(query,revision) { if (!saving) runSearch() }
    val title = when (mode) {
        Panel.Quick -> "快速打开文件"
        Panel.Search -> "在文件中查找"
        Panel.Replace -> "在文件中替换"
    }
    DesktopDialog("$title  —  ${root.name}", 782.dp, if (quick) 470.dp else 584.dp, exit, ::close,
        docked = docked, dismissible = !saving, preview = { event ->
            if (saving) true
            else if (event.type != KeyEventType.KeyDown || term.composition != null || value.composition != null) false
            else when (event.key) {
                Key.DirectionUp, Key.DirectionDown -> {
                    val n = results?.rows?.size ?: 0
                    if (n > 0) {
                        index = (index + if (event.key == Key.DirectionUp) -1 else 1).mod(n)
                        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) scope.launch { list.scrollToItem(index) }
                    }
                    true
                }
                else -> false
            }
        }) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(Modifier.fillMaxSize().background(Chrome).padding(10.dp),verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (!saving) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Label(if (quick) "文件名" else "查找")
                    Field(term,Modifier.weight(1f).focusRequester(focus), submit = {
                        results?.rows?.getOrNull(index)?.let(::open) ?: runSearch()
                    })
                    if (!quick) {
                        IconButton("case-sensitive","区分大小写",exact) { exact = !exact }
                        IconButton("whole-word","全词匹配",word) { word = !word }
                        IconButton("regex","正则表达式",regex) { regex = !regex }
                    }
                    ButtonText(".gitignore",ignore) { ignore = !ignore }
                    IconButton("refresh-cw", "刷新") { revision++ }
                }
                if (!quick) Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("包含")
                    Field(include,Modifier.weight(1f))
                    Label("排除")
                    Field(exclude,Modifier.weight(1f))
                    if (!docked) Label("逗号分隔",color = Muted)
                }
                if (replace) Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("替换")
                    Field(value,Modifier.weight(1f))
                    ButtonText(if (confirm) "确认写入磁盘" else "全部替换…",primary = true,onClick = ::apply)
                }
                if (confirm) Label("即将修改 ${results?.files?.size} 个文件。写入后无法在编辑器中撤销。",color = Color(0xFFAC4323),bold = true)
            }
            val rows = results?.rows.orEmpty()
            Box(Modifier.fillMaxWidth().weight(1f).clip(Island).background(Surface)) {
                LazyColumn(Modifier.fillMaxSize().padding(end = 12.dp),state = list) {
                    itemsIndexed(rows) { i,row ->
                        Column(Modifier.padding(horizontal = 3.dp)) {
                            if (!quick && rows.getOrNull(i-1)?.path != row.path) {
                                val header = remember { MutableInteractionSource() }
                                Label(root.relativize(row.path).toString(), Modifier.fillMaxWidth()
                                    .choiceSurface(header, rest = Paper)
                                    .clickable(header, indication = null) { open(row) }.padding(7.dp), Accent, true)
                            }
                            val interaction = remember { MutableInteractionSource() }
                            Row(Modifier.fillMaxWidth().height(27.dp).choiceSurface(interaction, i == index, Selected)
                                .clickable(interaction, indication = null) { open(row) }
                                .padding(horizontal = 10.dp),verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (quick) {
                                    FileIcon(row.path)
                                    Label(row.path.name,bold = true)
                                    Label(root.relativize(row.path.parent).toString(),Modifier.weight(1f),Muted)
                                } else {
                                    val text = buildAnnotatedString {
                                        append(row.snippet)
                                        if (!row.highlight.isEmpty()) addStyle(SpanStyle(background = tone(Color(0xFFFFDB8C), 0xFF795429)),
                                            row.highlight.first,row.highlight.last+1)
                                    }
                                    BasicText(text,style = TextStyle(color = InkColor,fontSize = 13.sp),maxLines = 1,overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(if (saving) "正在写入磁盘…" else status,Modifier.weight(1f),Muted)
                if (job != null) ButtonText("停止") { job?.cancel(); job = null; notice("已停止") }
            }
        }
    }
}
