package com.helloluckyhuang.mytextediter

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.Role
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

@Composable
internal fun SettingsWindow(editor: Editor) {
    val original = remember { Appearance.current }
    var font by remember { mutableStateOf(original.font) }
    var wrap by remember { mutableStateOf(original.wrap) }
    var pairs by remember { mutableStateOf(original.pairs) }
    var sticky by remember { mutableStateOf(original.sticky) }
    var occurrences by remember { mutableStateOf(original.occurrences) }
    var selection by remember { mutableStateOf(original.selection) }
    var showWhitespace by remember { mutableStateOf(original.showWhitespace) }
    var rainbow by remember { mutableStateOf(original.rainbow) }
    var guides by remember { mutableStateOf(original.guides) }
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
        if (!valid || saving) return
        val settings = EditorSettings(font, preview, wrap, pairs, sticky, guides, occurrences, selection, rainbow, showWhitespace)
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
        if (filtered.isNotEmpty()) list.scrollToItem(filtered.indexOf(font).coerceAtLeast(0))
    }
    DialogWindow(onCloseRequest = ::close, title = "设置", resizable = false,
        state = rememberDialogState(width = 638.dp, height = 548.dp),
        onPreviewKeyEvent = {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false
        }) {
        Column(Modifier.fillMaxSize().background(Paper).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.width(245.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("搜索系统字体", bold = true)
                    Field(search, Modifier.fillMaxWidth())
                    Box(Modifier.weight(1f).fillMaxWidth().background(Color.White).border(1.dp, Line).padding(1.dp)) {
                        if (filtered.isEmpty()) Label("没有匹配的字体", Modifier.padding(8.dp))
                        LazyColumn(Modifier.fillMaxSize().padding(end = 13.dp), state = list) {
                            items(filtered, key = { it }) { name ->
                                val selected = font == name
                                Box(Modifier.fillMaxWidth().height(26.dp)
                                    .background(if (selected) Color(0xFFDAEDE9) else Color.Transparent)
                                    .clickable { font = name }.padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.CenterStart) {
                                    Label(name, color = if (selected) Accent else InkColor, bold = selected)
                                }
                            }
                        }
                        VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Label("正文字体    $font", bold = true)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Label("字号")
                        ButtonText("−") { setSize(preview - 1) }
                        Field(sizeInput, Modifier.width(58.dp), submit = ::save)
                        ButtonText("+") { setSize(preview + 1) }
                        Label("$MIN_SIZE – $MAX_SIZE", color = Color(0xFF627480))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                        Check("自动换行", wrap) { wrap = it }
                        Check("自动配对括号和引号", pairs) { pairs = it }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                        Check("作用域吸顶", sticky) { sticky = it }
                        Check("缩进引导线", guides) { guides = it }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                        Check("同名符号高亮", occurrences) { occurrences = it }
                        Check("选中文本高亮", selection) { selection = it }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                        Check("彩虹括号", rainbow) { rainbow = it }
                        Check("显示不可见字符", showWhitespace) { showWhitespace = it }
                    }
                    Label("预览", bold = true)
                    FontPreview(font, preview, wrap, Modifier.weight(1f).fillMaxWidth())
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ButtonText("恢复默认值") {
                    font = DEFAULT_FONT
                    setSize(16)
                    wrap = false
                    pairs = true
                    sticky = true
                    guides = true
                    rainbow = true
                    showWhitespace = false
                    occurrences = true
                    selection = true
                    search.setTextAndPlaceCursorAtEnd("")
                    scope.launch { list.scrollToItem(fonts.indexOf(DEFAULT_FONT).coerceAtLeast(0)) }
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
private fun Check(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.height(26.dp).toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Canvas(Modifier.size(15.dp).background(if (checked) Accent else Color.White).border(1.dp, Accent)) {
            if (checked) {
                val u = this.size.width / 15
                drawLine(Color.White, Offset(3*u, 7*u), Offset(6*u, 10*u), 1.8f*u)
                drawLine(Color.White, Offset(6*u, 10*u), Offset(12*u, 4*u), 1.8f*u)
            }
        }
        Label(label)
    }
}
