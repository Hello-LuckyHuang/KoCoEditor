package com.helloluckyhuang.mytextediter

import androidx.compose.runtime.*
import androidx.compose.ui.awt.ComposePanel
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import java.awt.*
import java.awt.event.*
import java.nio.CharBuffer
import java.nio.file.*
import javax.swing.*
import javax.swing.text.PlainDocument
import javax.swing.undo.UndoManager

internal data class Loaded(val file: TextFile, val section: Section?, val doc: PlainDocument?, val page: Page?)
internal fun readDocument(path: Path, at: Long): Loaded {
    val file = TextFile.open(path)
    val section = file.smallSection()
    return if (section == null) Loaded(file, null, null, file.page(at))
    else Loaded(file, section, document(section.text), null)
}
private fun document(text: String) = PlainDocument().apply { insertString(0, text, null) }

internal class Editor(private val trace: StartupTrace? = null) : JFrame(NAME) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    private var busy by mutableStateOf(false)
    private var zoom by mutableStateOf(16)
    private var source: TextFile? = null
    private var part = Section(0, 0, "")
    private var browser: Browser? = null
    private var dirty = false
    private var firstFrame = true
    private val undo = UndoManager()
    private val status = JLabel()
    private val info = JLabel()
    private val languageBadge = JLabel().apply {
        foreground = Color(0x006955)
        border = BorderFactory.createEmptyBorder(0, 8, 0, 16)
    }
    private var code: CodeSupport? = null
    private var help: JPanel? = null
    private var keywords = emptyList<String>()
    private val search = JTextField(28)
    private val result = JLabel()
    private val searchBar = JPanel(FlowLayout(FlowLayout.LEFT, 7, 4))
    private var searchJob: Job? = null
    private var previous = ""
    private var next = 0L
    private val text = object : JTextArea() {
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!busy && browser == null) firstPaint()
        }
    }
    private val pane = JScrollPane(text)
    private val center = JPanel(BorderLayout())
    private val tools = JPanel(BorderLayout())
    private var toolbar: ComposePanel? = null

    private fun firstPaint() {
        if (!firstFrame || !isShowing) return
        firstFrame = false
        trace?.painted(this, false)
        EventQueue.invokeLater { if (isDisplayable) attachToolbar() }
    }

    init {
        status.putClientProperty("html.disable", true)
        iconImage = icon
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = closeEditor()
        })
        minimumSize = Dimension(720, 420)
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        setSize(minOf(1060, screen.width - 40), minOf(720, screen.height - 40))
        setLocationRelativeTo(null)
        jMenuBar = menus()
        tools.preferredSize = Dimension(0, 39)
        tools.background = Color(0xF3F7F8)
        val header = JPanel(BorderLayout())
        header.add(tools)
        header.add(searchBar, BorderLayout.SOUTH)
        add(header, BorderLayout.NORTH)
        add(center)
        add(JPanel(BorderLayout()).apply {
            background = Color(0xEDF3F5)
            border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1,0,0,0, Color(0xD5DFE2)),
                BorderFactory.createEmptyBorder(4,12,4,12))
            add(status)
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                add(languageBadge, BorderLayout.WEST)
                add(info, BorderLayout.EAST)
            }, BorderLayout.EAST)
        }, BorderLayout.SOUTH)
        searchBar.apply {
            add(JLabel("查找"))
            add(search)
            add(JButton("下一处 (F3)").apply { addActionListener { findNext() } })
            add(JButton("关闭 (Esc)").apply { addActionListener { hideSearch() } })
            add(result)
            isVisible = false
        }
        search.addActionListener { findNext() }
        rootPane.registerKeyboardAction({
            if (help != null) showHelp(null) else hideSearch()
        }, KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW)
        text.apply {
            inputMap.put(KeyStroke.getKeyStroke("ctrl SPACE"), "complete")
            inputMap.put(KeyStroke.getKeyStroke("ctrl J"), "complete")
            actionMap.put("complete", object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) { if (!busy) support()?.request(Feature.COMPLETE) }
            })
            margin = Insets(8, 12, 8, 12)
            tabSize = 4
            foreground = Color(0x1D303E)
            selectionColor = Color(0xB8DBFA)
            selectedTextColor = foreground
            addCaretListener { caretStatus() }
            componentPopupMenu = JPopupMenu().apply {
                add("撤销").addActionListener { undoEdit() }
                addSeparator()
                add("剪切").addActionListener { cut() }
                add("复制").addActionListener { copy() }
                add("粘贴").addActionListener { paste() }
                add("全选").addActionListener { selectAll() }
            }
        }
        pane.border = BorderFactory.createMatteBorder(1, 0, 0, 0, Color(0xD5DFE2))
        pane.setRowHeaderView(object : JComponent() {
            override fun getPreferredSize() = Dimension(60, text.preferredSize.height)
            override fun paintComponent(g: Graphics) {
                g.color = Color(0xF5F8FA)
                g.fillRect(0,0,width,height)
                g.font = text.font
                g.color = Color(0x82949D)
                val h = g.fontMetrics.height
                val clip = g.clipBounds
                for (i in maxOf(0, clip.y/h - 1)..minOf(text.lineCount-1, (clip.y+clip.height)/h)) {
                    val label = (i+1).toString()
                    g.drawString(label, width-10-g.fontMetrics.stringWidth(label), text.insets.top + i*h + g.fontMetrics.ascent)
                }
            }
        })
    }

    private fun attachToolbar() {
        if (toolbar != null) return
        val panel = ComposePanel()
        toolbar = panel
        val onPaint: (() -> Unit)? = trace?.let { measurement ->
            { EventQueue.invokeLater { measurement.painted(this, true) } }
        }
        panel.setContent { App(busy, zoom, onPaint) { action -> EventQueue.invokeLater { act(action) } } }
        tools.add(panel)
        tools.revalidate()
    }

    fun showEditor() {
        if (source == null) install(part, document(""), null)
        isVisible = true
        focusContent()
    }

    fun closeAfterBenchmark() {
        if (!dirty && !busy && source != null) closeEditor()
    }

    fun destroy() {
        code?.close()
        browser?.stop()
        scope.cancel()
        dispose()
    }

    private fun closeEditor() {
        if (busy) return
        ordered { guard { closed(this) } }
    }

    private fun ordered(run: () -> Unit) {
        browser?.enqueue(run) ?: run()
    }

    private fun guard(then: () -> Unit) {
        if (busy) return
        if (!dirty) return then()
        when (JOptionPane.showConfirmDialog(this, "是否保存对当前文件的修改？", NAME, JOptionPane.YES_NO_CANCEL_OPTION)) {
            JOptionPane.YES_OPTION -> save(false, then)
            JOptionPane.NO_OPTION -> then()
        }
    }

    private fun menus() = JMenuBar().apply {
        fun JMenu.command(name: String, shortcut: String, run: () -> Unit) {
            add(JMenuItem(name).apply {
                accelerator = KeyStroke.getKeyStroke(shortcut)
                addActionListener { if (!busy) run() }
            })
        }
        add(JMenu("文件(F)").apply {
            mnemonic = KeyEvent.VK_F
            command("新建窗口", "ctrl N") { act(Action.New) }
            command("打开…", "ctrl O") { act(Action.Open) }
            addSeparator()
            command("保存", "ctrl S") { act(Action.Save) }
            command("另存为…", "ctrl shift S") { act(Action.SaveAs) }
            addSeparator()
            command("关闭窗口", "ctrl W") { closeEditor() }
        })
        add(JMenu("编辑(E)").apply {
            mnemonic = KeyEvent.VK_E
            command("撤销", "ctrl Z") { undoEdit() }
            command("重做", "ctrl Y") { browser?.redo() ?: run { if (undo.canRedo()) undo.redo() } }
            addSeparator()
            command("剪切", "ctrl X") { browser?.cut() ?: this@Editor.text.cut() }
            command("复制", "ctrl C") { browser?.copySelection() ?: this@Editor.text.copy() }
            command("粘贴", "ctrl V") { browser?.paste() ?: this@Editor.text.paste() }
            command("全选", "ctrl A") { browser?.selectAll() ?: this@Editor.text.selectAll() }
            addSeparator()
            command("查找…", "ctrl F") { act(Action.Find) }
            command("查找下一处", "F3") { findNext() }
        })
        add(JMenu("查看(V)").apply {
            mnemonic = KeyEvent.VK_V
            command("放大", "ctrl EQUALS") { act(Action.Larger) }
            command("缩小", "ctrl MINUS") { act(Action.Smaller) }
            command("恢复默认字号", "ctrl 0") { applyZoom(16) }
        })
        add(JMenu("代码(C)").apply {
            mnemonic = KeyEvent.VK_C
            command("关键词高亮…", "ctrl shift K") { configureKeywords() }
            addSeparator()
            command("代码补全", "ctrl J") { support()?.request(Feature.COMPLETE) }
            command("查看说明", "F1") { support()?.request(Feature.HOVER) }
            command("转到定义", "F12") { support()?.request(Feature.DEFINITION) }
            command("下一条诊断", "F8") { support()?.nextProblem() }
            addSeparator()
            add("启动或重启语言服务").addActionListener { if (!busy) { stopSupport(); support() } }
            add("停止语言服务").addActionListener { stopSupport() }
            add("语言服务器配置…").addActionListener {
                if (!busy && configureServers(this@Editor) && code != null) { stopSupport(); support() }
            }
        })
    }

    private fun message(value: String) {
        status.text = value.lineSequence().firstOrNull().orEmpty().take(110)
    }

    private fun stopSupport() {
        code?.close()
        code = null
        languageBadge.text = when {
            browser != null -> "仅本地高亮"
            source == null -> ""
            else -> "LSP 未启动"
        }
    }

    private fun support(): CodeSupport? {
        val path = source?.path
        if (path == null || browser != null || text.document.length > 1_000_000) {
            message(if (path == null) "请先保存文件以识别语言" else "大文件仅启用本地高亮")
            return null
        }
        if (code?.failed == true) stopSupport()
        focusContent()
        return code ?: CodeSupport(path, text, languageBadge, ::message, ::showHelp) { target, position ->
            guard {
                work("正在打开定义…", { readDocument(target, 0) }) { data ->
                    source = data.file
                    install(data.section, data.doc, data.page)
                    if (browser == null) text.caretPosition = text.offsetAt(position)
                    else message("定义文件较大，已按需打开")
                }
            }
        }.also { code = it }
    }

    private fun showHelp(value: String?) {
        if (value == null && help == null) return
        help?.let { center.remove(it) }
        help = null
        if (value != null) {
            val area = JTextArea(value).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                margin = Insets(6, 12, 6, 12)
                font = editorFont(14)
                rows = (lineCount + value.length / 90).coerceIn(2, 7)
                caretPosition = 0
            }
            help = JPanel(BorderLayout()).apply {
                val header = JPanel(BorderLayout()).apply {
                    background = Color(0xEDF3F5)
                    border = BorderFactory.createEmptyBorder(2, 12, 2, 8)
                    add(JLabel("语言服务"))
                    add(JButton("关闭 (Esc)").apply { addActionListener { showHelp(null); focusContent() } }, BorderLayout.EAST)
                }
                add(header, BorderLayout.NORTH)
                add(JScrollPane(area).apply { border = null })
            }
            center.add(help, BorderLayout.SOUTH)
            EventQueue.invokeLater {
                text.modelToView2D(text.caretPosition)?.let { text.scrollRectToVisible(it.bounds) }
            }
        }
        center.revalidate()
        center.repaint()
    }

    private fun highlight() {
        val syntax = Syntax(languageOf(source?.path), keywords)
        val view = browser
        if (view != null) view.highlight(syntax)
        else (text.ui as? SyntaxUI)?.updateSyntax(syntax) ?: text.setUI(SyntaxUI(syntax))
    }

    private fun configureKeywords() {
        val field = JTextArea(keywords.joinToString("\n"), 9, 38).apply { font = editorFont(15) }
        val panel = JPanel(BorderLayout(0, 7)).apply {
            add(JLabel("每行一个关键词，区分大小写。清空后仅保留语法高亮。"), BorderLayout.NORTH)
            add(JScrollPane(field))
        }
        if (JOptionPane.showConfirmDialog(this, panel, "当前窗口的关键词高亮", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
        val items = field.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
        if (items.size > 64 || items.any { it.length > 256 }) {
            message("最多 64 个关键词，每个最多 256 个字符")
            return
        }
        keywords = items
        highlight()
        focusContent()
    }

    private fun undoEdit() {
        if (!busy) browser?.undo() ?: run { if (undo.canUndo()) undo.undo() }
    }

    private fun act(action: Action) {
        if (busy) return
        when (action) {
            Action.New -> newWindow()
            Action.Open -> choose(false)?.let { path -> ordered { guard { load(path) } } }
            Action.Save -> ordered { save(false) }
            Action.SaveAs -> ordered { save(true) }
            Action.Larger -> applyZoom(zoom + 1)
            Action.Smaller -> applyZoom(zoom - 1)
            Action.Find -> {
                searchBar.isVisible = true
                val view = browser
                if (view == null) text.selectedText?.let { search.text = it.take(1024) }
                else if (view.end - view.start in 1L..4096L) {
                    val selected = runCatching { view.file.selectedText(view.start, view.end) }.getOrNull()
                    if (selected != null && '\n' !in selected) search.text = selected.take(1024)
                }
                search.selectAll()
                search.requestFocusInWindow()
            }
        }
    }

    private fun choose(save: Boolean): Path? {
        val dialog = FileDialog(this, if (save) "另存为" else "打开", if (save) FileDialog.SAVE else FileDialog.LOAD)
        if (save) dialog.file = source?.path?.fileName?.toString() ?: "未命名.txt"
        dialog.isVisible = true
        val path = dialog.file?.let { Path.of(dialog.directory, it) }
        dialog.dispose()
        return path
    }

    private fun applyZoom(value: Int) {
        zoom = value.coerceIn(10, 36)
        text.font = editorFont(zoom)
        browser?.zoom(zoom)
    }

    private fun focusContent() {
        browser?.focusSheet() ?: text.requestFocusInWindow()
    }

    private fun caption() {
        title = (if (dirty) "* " else "") + (source?.path?.toString() ?: "未命名") + "  —  " + NAME
        val size = (browser?.file ?: source)?.let { "%,d B".format(it.size) } ?: ""
        val codec = source?.charset?.name() ?: "UTF-8"
        val format = when (browser?.eol ?: part.eol) {
            "\r\n" -> "CRLF"
            "\n" -> "LF"
            else -> "CR"
        }
        val language = languageOf(source?.path).let { if (it == "plaintext") "纯文本" else it }
        info.text = "$language     $size     $codec     $format"
    }

    private fun caretStatus() {
        if (browser != null || busy) return
        val pos = text.caretPosition
        val row = text.getLineOfOffset(pos)
        val col = pos - text.getLineStartOffset(row) + 1
        status.text = "行 " + (row + 1) + "    列 $col"
        pane.rowHeader?.repaint()
    }

    fun openInitial(loaded: Loaded?, error: Throwable?) {
        if (loaded != null) {
            source = loaded.file
            install(loaded.section, loaded.doc, loaded.page)
        }
        showEditor()
        if (error != null) JOptionPane.showMessageDialog(this, error.cause?.message ?: error.message, NAME, JOptionPane.ERROR_MESSAGE)
    }

    private fun install(section: Section?, doc: PlainDocument?, page: Page?, caret: Long? = null, saved: Boolean = false) {
        showHelp(null)
        hideSearch()
        if (!saved || page != null || code?.path != source?.path) stopSupport()
        search.text = ""
        browser?.stop()
        browser = null
        center.removeAll()
        dirty = false
        undo.discardAllEdits()
        part = section ?: Section(0, 0, "")
        text.document = doc ?: document("")
        text.caretPosition = 0
        if (page != null) {
            browser = Browser(scope, source!!, page, { status.text = it }, { modified ->
                dirty = modified
                searchJob?.cancel()
                previous = ""
                result.text = ""
                caption()
            }, ::firstPaint, caret ?: source!!.bom.toLong())
            center.add(browser)
        } else {
            text.document.addUndoableEditListener {
                undo.addEdit(it.edit)
                if (!dirty) {
                    dirty = true
                    caption()
                }
            }
            center.add(pane)
            pane.viewport.viewPosition = Point()
        }
        highlight()
        if (code != null) code?.saved() else {
            languageBadge.text = if (browser != null && languageOf(source?.path) != "plaintext") "仅本地高亮" else ""
        }
        applyZoom(zoom)
        caption()
        caretStatus()
        center.revalidate()
        center.repaint()
        EventQueue.invokeLater { focusContent() }
    }

    private fun <T> work(label: String, task: () -> T, done: (T) -> Unit) {
        busy = true
        browser?.lock(true)
        text.isEditable = false
        status.text = label
        hideSearch()
        scope.launch {
            try {
                val data = withContext(Dispatchers.IO) { task() }
                busy = false
                browser?.lock(false)
                text.isEditable = true
                done(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                busy = false
                browser?.lock(false)
                text.isEditable = true
                status.text = "操作失败"
                val reason = if (e is java.nio.charset.CharacterCodingException)
                    "文字编码无效，已停止操作以保护原文。" else e.message ?: e.toString()
                JOptionPane.showMessageDialog(this@Editor, reason, NAME, JOptionPane.ERROR_MESSAGE)
            }
        }
    }

    private fun load(path: Path, at: Long = 0) {
        work("正在打开…", { readDocument(path, at) }) {
            source = it.file
            install(it.section, it.doc, it.page)
        }
    }

    private fun save(choosePath: Boolean, after: (() -> Unit)? = null) {
        if (busy) return
        val file = source
        val dest = if (choosePath || file == null) choose(true) ?: return else file.path
        val view = browser
        if (view != null) {
            if (!choosePath && !dirty) {
                after?.invoke()
                return
            }
            val snapshot = view.file
            val at = view.offset
            val cursor = view.caret
            work("正在保存…", {
                snapshot.save(dest)
                val saved = TextFile.open(dest)
                saved to saved.page(at)
            }) { (saved, page) ->
                source = saved
                install(null, null, page, cursor)
                after?.invoke()
            }
            return
        }
        val section = part
        val value = text.text
        val caret = text.caretPosition
        work("正在保存…", {
            if (file != null) file.save(section, value, dest)
            else atomicWrite(dest) { out ->
                val data = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(section.restore(value)))
                while (data.hasRemaining()) out.write(data)
            }
            readDocument(dest, section.start)
        }) {
            source = it.file
            install(it.section, it.doc, it.page, saved = true)
            if (it.doc != null) text.caretPosition = minOf(caret, it.doc.length)
            after?.invoke()
        }
    }

    private fun hideSearch() {
        searchJob?.cancel()
        previous = ""
        result.text = ""
        searchBar.isVisible = false
        focusContent()
    }

    private fun findNext() {
        val query = search.text
        if (!searchBar.isVisible || query.isEmpty()) return act(Action.Find)
        val view = browser
        if (view == null) {
            val value = text.text
            val start = value.indexOf(query, text.selectionEnd).let { if (it < 0) value.indexOf(query) else it }
            result.text = if (start < 0) "未找到" else ""
            if (start >= 0) {
                text.requestFocusInWindow()
                text.select(start, start + query.length)
            }
            return
        }
        searchJob?.cancel()
        val from = if (query == previous) next else view.offset
        val snapshot = view.file
        result.text = "正在查找…"
        searchJob = scope.launch {
            try {
                val pos = withContext(Dispatchers.IO) { snapshot.find(query, from) { !isActive } }
                previous = query
                if (pos != null) {
                    next = pos + query.toByteArray(view.file.charset).size
                    result.text = "偏移 $pos B"
                    view.select(pos, next)
                    view.focusSheet()
                } else {
                    next = 0
                    result.text = "已到末尾，再按 F3 从头查找"
                }
            } catch (e: Exception) {
                if (e !is CancellationException) result.text = "查找失败"
            }
        }
    }
}
