package com.helloluckyhuang.mytextediter

import org.eclipse.lsp4j.*
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.EventQueue
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.Shape
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.DefaultHighlighter
import javax.swing.text.JTextComponent
import javax.swing.text.View

internal fun JTextArea.offsetAt(pos: Position): Int {
    val line = pos.line.coerceIn(0, lineCount - 1)
    val start = getLineStartOffset(line)
    val last = if (line + 1 == lineCount) document.length else getLineEndOffset(line) - 1
    return start + pos.character.coerceIn(0, last - start)
}

private class Underline(color: Color) : DefaultHighlighter.DefaultHighlightPainter(color) {
    override fun paintLayer(g: Graphics, start: Int, end: Int, bounds: Shape, c: JTextComponent, view: View): Shape {
        val a = c.modelToView2D(start)?.bounds ?: return bounds
        val b = c.modelToView2D(end)?.bounds ?: return bounds
        val right = if (a.y == b.y) b.x else bounds.bounds.maxX.toInt()
        g.color = color
        val y = a.y + a.height - 2
        for (x in a.x until maxOf(a.x + 3, right) step 4) {
            g.drawLine(x, y, x + 2, y - 2)
            g.drawLine(x + 2, y - 2, x + 4, y)
        }
        return Rectangle(a.x, y - 2, maxOf(4, right - a.x + 4), 4)
    }
}

// Only instantiated on explicit activation for a regular text document.
internal class CodeSupport(
    val path: Path, private val text: JTextArea, private val badge: JLabel,
    private val report: (String) -> Unit, private val help: (String?) -> Unit,
    private val open: (Path, Position) -> Unit
) : DocumentListener, LspEvents, AutoCloseable {
    private var revision = 1
    private var sent = 1
    private var serial = 0
    private var closed = false
    var failed = false
        private set
    private val highlights = ArrayList<Any>()
    private var problems = emptyList<Diagnostic>()
    private val session = LspSession(path, languageOf(path), this)
    private val debounce = Timer(180) { flush() }.apply { isRepeats = false }
    private var popup: JPopupMenu? = null
    private var document = text.document

    init {
        badge.text = "LSP 启动中"
        document.addDocumentListener(this)
        session.start(text.text, revision)
    }

    private fun ui(block: () -> Unit) = EventQueue.invokeLater { if (!closed) block() }

    override fun connected() = ui { badge.text = "LSP 就绪" }
    override fun error(reason: String, fatal: Boolean) = ui {
        if (fatal) {
            failed = true
            debounce.stop()
            clearMarks()
            badge.text = "LSP 不可用"
        }
        report(reason)
    }

    private fun clearMarks() {
        highlights.forEach { text.highlighter.removeHighlight(it) }
        highlights.clear()
        problems = emptyList()
    }

    override fun diagnostics(version: Int, items: List<Diagnostic>) = ui {
        if (version != revision || failed) return@ui
        clearMarks()
        problems = items.sortedBy { text.offsetAt(it.range.start) }
        for (item in problems) {
            val start = text.offsetAt(item.range.start)
            val end = text.offsetAt(item.range.end).coerceAtLeast(start + 1).coerceAtMost(document.length)
            val ink = when (item.severity) {
                DiagnosticSeverity.Error -> Syntax.ERROR
                DiagnosticSeverity.Warning -> Syntax.WARNING
                else -> Syntax.KEY
            }
            if (end > start) highlights.add(text.highlighter.addHighlight(start, end, Underline(ink)))
        }
        badge.text = if (problems.isEmpty()) "LSP 就绪" else "LSP · ${problems.size} 个问题"
    }

    fun nextProblem() {
        val item = problems.firstOrNull { text.offsetAt(it.range.start) > text.caretPosition }
            ?: problems.firstOrNull() ?: return report("暂无诊断")
        text.requestFocusInWindow()
        text.caretPosition = text.offsetAt(item.range.start)
        report(item.message)
        showHelp(item.message)
    }

    private fun modified() {
        if (closed || failed) return
        revision++
        help(null)
        popup?.isVisible = false
        if (problems.isNotEmpty()) {
            clearMarks()
            badge.text = "LSP 就绪"
        }
        debounce.restart()
    }

    override fun insertUpdate(e: DocumentEvent) = modified()
    override fun removeUpdate(e: DocumentEvent) = modified()
    override fun changedUpdate(e: DocumentEvent) {}

    fun saved() {
        document.removeDocumentListener(this)
        document = text.document
        document.addDocumentListener(this)
        clearMarks()
        revision++
        flush(true)
    }

    private fun flush(saved: Boolean = false) {
        debounce.stop()
        if (closed || failed || sent == revision && !saved) return
        if (document.length > 1_000_000) {
            failed = true
            session.close()
            badge.text = "仅本地高亮"
            report("文档过大，语言服务已停止")
            return
        }
        sent = revision
        session.sync(text.text, revision, saved)
    }

    fun request(feature: Feature) {
        flush()
        if (failed || closed) return
        val caret = text.caretPosition
        val line = text.getLineOfOffset(caret)
        val pos = Position(line, caret - text.getLineStartOffset(line))
        val requested = revision
        val token = ++serial
        session.request(feature, pos) { answer -> ui {
            if (token != serial || revision != requested || caret != text.caretPosition || !text.isShowing || !text.isEditable) return@ui
            when (answer) {
                is Answer.Choices -> complete(answer.items)
                is Answer.Help -> showHelp(answer.text)
                is Answer.Target -> {
                    if (sameDocument(answer.uri, path)) {
                        text.requestFocusInWindow()
                        text.caretPosition = text.offsetAt(answer.start)
                    } else {
                        val target = runCatching { Path.of(URI(answer.uri)) }.getOrNull()
                        if (target != null && target.isAbsolute && !target.toString().startsWith("\\\\")) open(target, answer.start)
                        else report("无法打开该定义位置")
                    }
                }
                Answer.Empty -> report("未找到定义")
            }
        } }
    }

    private fun show(menu: JPopupMenu) {
        val rect = text.modelToView2D(text.caretPosition)?.bounds ?: return
        popup?.isVisible = false
        popup = menu
        menu.show(text, rect.x, rect.y + rect.height)
    }

    private fun showHelp(value: String) {
        if (value.isBlank()) return report("没有可用的说明")
        help(value.trim().take(16384))
    }

    private fun complete(items: List<CompletionItem>) {
        val at = text.caretPosition
        val value = text.text
        var from = at
        while (from > 0 && value[from - 1].isJavaIdentifierPart()) from--
        val prefix = value.substring(from, at)
        val choices = items.asSequence()
            .filter { (it.filterText ?: it.label).startsWith(prefix, ignoreCase = true) }
            .sortedBy { it.sortText ?: it.label }.distinctBy { it.label }.take(14).toList()
        if (choices.isEmpty()) return report("没有匹配的补全项")
        val menu = JPopupMenu()
        for (item in choices) {
            val label = JMenuItem().apply {
                putClientProperty("html.disable", true)
                text = item.label.take(88)
                addActionListener {
                    if (!this@CodeSupport.text.isEditable || closed) return@addActionListener
                    val edit = item.textEdit
                    val range = edit?.left?.range ?: edit?.right?.replace
                    val insert = edit?.left?.newText ?: edit?.right?.newText ?: item.insertText ?: item.label
                    val field = this@CodeSupport.text
                    val a = range?.let { field.offsetAt(it.start) } ?: from
                    val b = range?.let { field.offsetAt(it.end) } ?: at
                    if (a <= b) {
                        field.replaceRange(insert, a, b)
                        field.caretPosition = a + insert.length
                        field.requestFocusInWindow()
                    }
                }
            }
            menu.add(label)
        }
        show(menu)
        MenuSelectionManager.defaultManager().selectedPath = arrayOf<MenuElement>(menu, menu.getComponent(0) as JMenuItem)
    }

    override fun close() {
        closed = true
        help(null)
        debounce.stop()
        popup?.isVisible = false
        document.removeDocumentListener(this)
        clearMarks()
        session.close()
    }
}

internal fun configureServers(parent: Component): Boolean {
    val file = LanguageServers.config
    return try {
        val content = if (Files.exists(file)) Files.readString(file).removePrefix("\uFEFF") else "{}"
        val area = JTextArea(content, 12, 60).apply { font = editorFont(14) }
        val panel = JPanel(BorderLayout(0, 7)).apply {
            add(JLabel("按语言 ID 配置本机程序和参数，未指定时自动查找 PATH。仅使用信任的程序。"), BorderLayout.NORTH)
            add(JScrollPane(area))
            add(JLabel(file.toString()), BorderLayout.SOUTH)
        }
        while (JOptionPane.showConfirmDialog(parent, panel, "语言服务器配置", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                LanguageServers.parse(area.text)
                Files.createDirectories(file.parent)
                Files.writeString(file, area.text)
                return true
            } catch (e: IllegalArgumentException) {
                JOptionPane.showMessageDialog(parent, e.message, NAME, JOptionPane.WARNING_MESSAGE)
            } catch (e: com.google.gson.JsonParseException) {
                JOptionPane.showMessageDialog(parent, "JSON 格式错误，配置未保存", NAME, JOptionPane.WARNING_MESSAGE)
            }
        }
        false
    } catch (e: Exception) {
        JOptionPane.showMessageDialog(parent, e.message, NAME, JOptionPane.ERROR_MESSAGE)
        false
    }
}
