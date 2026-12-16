package com.helloluckyhuang.mytextediter

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import kotlinx.coroutines.*
import org.jetbrains.skia.FontMgr
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

internal const val MIN_SIZE = 10
internal const val MAX_SIZE = 36
internal const val DEFAULT_FONT = "Consolas"

internal data class EditorSettings(val font: String = DEFAULT_FONT, val size: Int = 16, val wrap: Boolean = false,
    val pairs: Boolean = true, val sticky: Boolean = true, val guides: Boolean = true,
    val occurrences: Boolean = true, val selection: Boolean = true, val rainbow: Boolean = true,
    val showWhitespace: Boolean = false
)

internal object Appearance {
    private val path = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), NAME, "settings.properties")
    var current by mutableStateOf(load())
        private set

    private fun load(): EditorSettings = runCatching {
        val p = Properties()
        Files.newInputStream(path).use { p.load(it) }
        EditorSettings(
            p.getProperty("font")?.takeIf { it.isNotBlank() } ?: DEFAULT_FONT,
            p.getProperty("size")?.toIntOrNull()?.takeIf { it in MIN_SIZE..MAX_SIZE } ?: 16,
            p.getProperty("wrap").toBoolean(),
            p.getProperty("pairs", "true").toBoolean(),
            p.getProperty("sticky", "true").toBoolean(),
            p.getProperty("guides", "true").toBoolean(),
            p.getProperty("occurrences", "true").toBoolean(),
            p.getProperty("selection", "true").toBoolean(),
            p.getProperty("rainbow", "true").toBoolean(),
            p.getProperty("showWhitespace", "false").toBoolean()
        )
    }.getOrDefault(EditorSettings())

    suspend fun save(value: EditorSettings) {
        withContext(Dispatchers.IO) {
            val p = Properties().apply {
                setProperty("font", value.font)
                setProperty("size", value.size.toString())
                setProperty("wrap", value.wrap.toString())
                setProperty("pairs", value.pairs.toString())
                setProperty("sticky", value.sticky.toString())
                setProperty("guides", value.guides.toString())
                setProperty("occurrences", value.occurrences.toString())
                setProperty("selection", value.selection.toString())
                setProperty("rainbow", value.rainbow.toString())
                setProperty("showWhitespace", value.showWhitespace.toString())
            }
            val out = ByteArrayOutputStream()
            p.store(out, NAME)
            Files.createDirectories(path.parent)
            atomicWrite(path) { file ->
                val bytes = ByteBuffer.wrap(out.toByteArray())
                while (bytes.hasRemaining()) file.write(bytes)
            }
        }
        current = value
    }
}

private enum class SettingsPage(val title: String) {
    Font("字体与字号"), Editing("编辑与显示"), Code("代码辅助")
}

private class Option(
    val page: SettingsPage, val section: String, val name: String,
    val description: String, aliases: String,
    val read: (EditorSettings) -> Boolean, val update: EditorSettings.(Boolean) -> EditorSettings
) {
    val keywords = "${page.title} $section $name $description $aliases"
}

private val options = listOf(
    Option(SettingsPage.Editing, "输入", "自动配对括号和引号",
        "输入左括号或引号时补全另一侧，也可包裹选中文本。", "自动闭合 自动补全 quote bracket pairs",
        EditorSettings::pairs) { copy(pairs = it) },
    Option(SettingsPage.Editing, "文本显示", "自动换行",
        "根据窗口宽度折行显示，保留文件原有的换行符。", "软换行 word wrap",
        EditorSettings::wrap) { copy(wrap = it) },
    Option(SettingsPage.Editing, "文本显示", "显示不可见字符",
        "标记空格、制表符和实际换行的位置。", "空白符 空白字符 tab whitespace",
        EditorSettings::showWhitespace) { copy(showWhitespace = it) },
    Option(SettingsPage.Code, "代码结构", "作用域吸顶",
        "滚动时在编辑区顶部保留外层作用域，点击可跳转。", "粘性滚动 黏性滚动 sticky scroll",
        EditorSettings::sticky) { copy(sticky = it) },
    Option(SettingsPage.Code, "代码结构", "缩进引导线",
        "用竖线标出缩进层级，突出当前层级。", "缩进线 indent guides",
        EditorSettings::guides) { copy(guides = it) },
    Option(SettingsPage.Code, "代码结构", "彩虹括号",
        "按嵌套层级区分配对括号的颜色。", "rainbow brackets",
        EditorSettings::rainbow) { copy(rainbow = it) },
    Option(SettingsPage.Code, "匹配高亮", "同名符号高亮",
        "高亮光标所在符号的其他出现位置。", "变量 单词 occurrences symbol",
        EditorSettings::occurrences) { copy(occurrences = it) },
    Option(SettingsPage.Code, "匹配高亮", "选中文本高亮",
        "选中文本时高亮其他相同内容。", "选区 selection highlight",
        EditorSettings::selection) { copy(selection = it) }
)

private val Muted = Color(0xFF586D7A)
private val Selected = Color(0xFFDCEEEA)

@Composable
private fun SettingsNavigation(current: SettingsPage?, select: (SettingsPage) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        for (page in SettingsPage.entries) {
            val selected = current == page
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val focused by interaction.collectIsFocusedAsState()
            val background = when {
                selected -> Selected
                focused || hovered -> Color(0xFFE4EBEF)
                else -> Color.Transparent
            }
            Row(Modifier.fillMaxWidth().height(37.dp).background(background)
                .selectable(selected, interaction, indication = null, role = Role.Tab) { select(page) },
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(23.dp).background(if (selected) Accent else Color.Transparent))
                Label(page.title, Modifier.padding(start = 16.dp), if (selected) Accent else InkColor, selected)
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(title, color = Accent, bold = true)
        Box(Modifier.padding(start = 10.dp).weight(1f).height(1.dp).background(Line))
    }
}

@Composable
internal fun SettingsWindow(editor: Editor) {
    val original = remember { Appearance.current }
    var page by remember { mutableStateOf(SettingsPage.Font) }
    val filter = rememberTextFieldState()
    val filterFocus = remember { FocusRequester() }
    val keyword = filter.text.toString().trim()
    val filtering = keyword.isNotEmpty()
    val tokens = remember(keyword) { keyword.split(Regex("\\s+")) }
    fun matches(text: String) = tokens.all { text.contains(it, ignoreCase = true) }
    fun clearFilter() = filter.setTextAndPlaceCursorAtEnd("")
    val showFont = if (filtering) matches("正文字体 系统字体 字体名称 font family") || keyword == SettingsPage.Font.title else page == SettingsPage.Font
    val showSize = if (filtering) matches("字体与字号 字体大小 字号 font size 缩放") else page == SettingsPage.Font
    val visible = remember(page, keyword) {
        options.filter { if (filtering) matches(it.keywords) else it.page == page }
    }
    val count = visible.size + (if (showFont) 1 else 0) + (if (showSize) 1 else 0)
    var draft by remember { mutableStateOf(original) }
    val sizeInput = rememberTextFieldState(original.size.toString())
    val size = sizeInput.text.toString().toIntOrNull()
    val valid = size != null && size in MIN_SIZE..MAX_SIZE
    val preview = if (valid) size else original.size
    val search = rememberTextFieldState()
    var fonts by remember { mutableStateOf(listOf(original.font)) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun close() { if (!saving) editor.dismiss() }
    fun setSize(n: Int) = sizeInput.setTextAndPlaceCursorAtEnd(n.coerceIn(MIN_SIZE, MAX_SIZE).toString())
    fun save() {
        if (saving) return
        if (!valid) { clearFilter(); page = SettingsPage.Font; return }
        val settings = draft.copy(size = preview)
        error = ""
        saving = true
        scope.launch {
            try {
                Appearance.save(settings)
                editor.resetZoom()
                editor.dismiss()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "无法保存设置" }
            finally { saving = false }
        }
    }

    // Enumerate system fonts only when the settings dialog is opened.
    LaunchedEffect(Unit) {
        fonts = withContext(Dispatchers.Default) {
            val manager = FontMgr.default
            (List(manager.familiesCount) { manager.getFamilyName(it) } + DEFAULT_FONT + original.font)
                .filter { it.isNotBlank() && !it.startsWith("@") }
                .distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
        }
    }
    val query = search.text.toString().trim()
    val filtered = remember(fonts, query) { fonts.filter { it.contains(query, ignoreCase = true) } }
    LaunchedEffect(filtered) {
        if (filtered.isNotEmpty()) list.scrollToItem(filtered.indexOf(draft.font).coerceAtLeast(0))
    }
    DialogWindow(onCloseRequest = ::close, title = "设置", resizable = false,
        state = rememberDialogState(width = 706.dp, height = 556.dp),
        onPreviewKeyEvent = {
            when {
                it.type != KeyEventType.KeyDown -> false
                it.key == Key.F && it.isCtrlPressed -> {
                    filterFocus.requestFocus()
                    filter.edit { selection = androidx.compose.ui.text.TextRange(0, length) }
                    true
                }
                it.key == Key.Escape && filter.composition != null -> false
                it.key == Key.Escape -> { if (filter.text.isNotEmpty()) clearFilter() else close(); true }
                it.key == Key.Tab && it.isCtrlPressed -> {
                    clearFilter()
                    val pages = SettingsPage.entries
                    page = pages[(page.ordinal + if (it.isShiftPressed) -1 else 1).mod(pages.size)]
                    true
                }
                else -> false
            }
        }) {
        Column(Modifier.fillMaxSize().background(Color.White)) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.width(168.dp).fillMaxHeight().background(Paper)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth().height(27.dp), verticalAlignment = Alignment.CenterVertically) {
                            Label("搜索设置", Modifier.weight(1f), bold = true)
                            if (filter.text.isEmpty()) Label("Ctrl+F", color = Muted)
                            else ButtonText("清除", onClick = ::clearFilter)
                        }
                        Field(filter, Modifier.fillMaxWidth().focusRequester(filterFocus))
                    }
                    SettingsNavigation(if (filtering) null else page) { clearFilter(); page = it }
                }
                Box(Modifier.fillMaxHeight().width(1.dp).background(Line))
                Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 22.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    BasicText(if (filtering) "搜索结果（$count）" else page.title, style = TextStyle(color = InkColor, fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                    val scroll = rememberScrollState()
                    LaunchedEffect(page, keyword) { scroll.scrollTo(0) }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxSize().padding(end = 12.dp).verticalScroll(scroll),
                            verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            if (count == 0) {
                                Label("没有匹配的设置，请尝试其他关键词。", color = Muted)
                            }
                            if (filtering && (showFont || showSize)) Section(SettingsPage.Font.title)
                            if (showFont) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Label("搜索系统字体")
                                    Field(search, Modifier.weight(1f))
                                }
                                Box(Modifier.height(146.dp).fillMaxWidth().border(1.dp, Line).padding(1.dp)) {
                                    if (filtered.isEmpty()) Label("没有匹配的字体", Modifier.padding(8.dp), Muted)
                                    LazyColumn(Modifier.fillMaxSize().padding(end = 13.dp).selectableGroup(), state = list) {
                                        items(filtered, key = { it }) { name ->
                                            val selected = draft.font == name
                                            val interaction = remember { MutableInteractionSource() }
                                            val hover by interaction.collectIsHoveredAsState()
                                            val focused by interaction.collectIsFocusedAsState()
                                            val bg = if (selected) Selected else if (hover || focused) Paper else Color.White
                                            Box(Modifier.fillMaxWidth().height(26.dp).background(bg)
                                                .selectable(selected, interaction, indication = null) { draft = draft.copy(font = name) }
                                                .padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                                                Label(name, color = if (selected) Accent else InkColor, bold = selected)
                                            }
                                        }
                                    }
                                    VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                                }
                            }
                            if (showSize) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Label(draft.font, Modifier.weight(1f), bold = true)
                                    Label("字号")
                                    ButtonText("−") { setSize(preview - 1) }
                                    Field(sizeInput, Modifier.width(52.dp), submit = ::save)
                                    ButtonText("+") { setSize(preview + 1) }
                                    Label("$MIN_SIZE – $MAX_SIZE", color = Muted)
                                }
                            }
                            if (showFont || showSize) {
                                Label("预览", color = Muted)
                                FontPreview(draft.font, preview, draft.wrap, Modifier.fillMaxWidth().height(110.dp))
                            }
                            val groups = visible.groupBy { if (filtering) it.page.title else it.section }
                            for ((heading, entries) in groups) {
                                Section(heading)
                                for (option in entries) key(option) {
                                    Check(option.name, option.description, option.read(draft)) {
                                        draft = option.update(draft, it)
                                    }
                                }
                            }
                        }
                        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
            Row(Modifier.fillMaxWidth().background(Paper).padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ButtonText("恢复全部默认值") {
                    draft = EditorSettings()
                    setSize(draft.size)
                    search.setTextAndPlaceCursorAtEnd("")
                    if (query.isEmpty()) scope.launch { list.scrollToItem(fonts.indexOf(DEFAULT_FONT).coerceAtLeast(0)) }
                }
                Label(if (!valid) "字号请输入 $MIN_SIZE 到 $MAX_SIZE 的整数" else error, Modifier.weight(1f), Syntax.ERROR)
                ButtonText("取消", onClick = ::close)
                ButtonText(if (saving) "保存中…" else "确定", primary = true, onClick = ::save)
            }
        }
    }
}

@Composable
private fun FontPreview(font: String, sizeSp: Int, wrap: Boolean, modifier: Modifier) {
    Canvas(modifier.background(Color.White).border(1.dp, Line).padding(9.dp).clipToBounds()) {
        val text = "示例文本   AaBb   0123456789\nThe quick brown fox jumps over the lazy dog."
        TextLayout(font, sizeSp.sp.toPx()).use { layout ->
            val paragraph = layout.paragraph(text, if (wrap) size.width else 100000f)
            try { drawIntoCanvas { paragraph.paint(it.skiaCanvas, 0f, 0f) } }
            finally { paragraph.close() }
        }
    }
}
@Composable
private fun Check(label: String, description: String, checked: Boolean, change: (Boolean) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    Row(Modifier.fillMaxWidth().background(if (hovered || focused) Paper else Color.Transparent)
        .toggleable(checked, interaction, indication = null, role = Role.Checkbox, onValueChange = change)
        .padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Canvas(Modifier.padding(top = 2.dp).size(15.dp).background(if (checked) Accent else Color.White).border(1.dp, Accent)) {
            if (checked) {
                val u = this.size.width / 15
                drawLine(Color.White, Offset(3*u, 7*u), Offset(6*u, 10*u), 1.8f*u)
                drawLine(Color.White, Offset(6*u, 10*u), Offset(12*u, 4*u), 1.8f*u)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Label(label)
            Label(description, color = Muted)
        }
    }
}
