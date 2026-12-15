package com.helloluckyhuang.mytextediter

import kotlinx.coroutines.*
import java.awt.*
import java.awt.datatransfer.StringSelection
import java.awt.event.*
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import javax.swing.*
import kotlin.math.*

private const val SCALE = 10_000_000
private const val LEFT = 132

// The packaged Windows runtime maps its logical monospace family to Consolas with CJK fallback.
internal fun editorFont(size: Int): Font = Font(Font.MONOSPACED, Font.PLAIN, size)

internal class Browser(
    private val scope: CoroutineScope, private val original: TextFile, private var page: Page,
    private val report: (String) -> Unit, private val changed: (Boolean) -> Unit, private val painted: () -> Unit,
    initialCaret: Long = original.bom.toLong()
) : JPanel(BorderLayout()) {
    var file = original
        private set
    val eol = page.rows.firstOrNull { it.delimiter.isNotEmpty() }?.delimiter ?: "\r\n"
    var caret = initialCaret.coerceIn(original.bom.toLong(), original.size)
        private set
    private var mark = caret
    val start get() = min(caret, mark)
    val end get() = max(caret, mark)
    private var desiredX: Int? = null
    private var blinkOn = true
    private val metrics get() = sheet.getFontMetrics(sheet.font)
    private val blink = Timer(500) {
        blinkOn = !blinkOn
        if (loaded(caret)) sheet.repaint(caretBounds().apply { width = 3 })
    }
    private val vertical = JScrollBar(JScrollBar.VERTICAL)
    private val horizontal = JScrollBar(JScrollBar.HORIZONTAL)
    private var updating = false
    // Positions are local to this page. A page change preserves the top row's byte
    // address and fractional displacement; no global line count is required.
    private var position = page.anchor.toDouble()
    private val top get() = position.toInt()
    val offset get() = page.rows[top].offset
    internal val pixelOffset get() = ((position - top) * heightOfRow).roundToInt()
    private val maxPosition get() = max(0.0, page.rows.size - max(1, sheet.height).toDouble() / heightOfRow)
    private var job: Job? = null
    private var pending: Request? = null
    private var generation = 0L
    private var waitingForSeek = false
    private var dragging = false
    private var dragPosition = 0.0
    private var dragTarget = 0L
    private var lastSample = -1L
    private var distance = 0.0
    private var timeLeft = 0.0
    private var lastTick = 0L
    private val clock = Timer(12) { tick() }.apply { isCoalesce = true }
    internal val scrolling get() = loadingEdit || clock.isRunning || waitingForSeek || job?.isActive == true
    private var stopped = false
    private var lastReported = -1L
    private var lastReportTime = 0L
    private val heightOfRow: Int get() = sheet.getFontMetrics(sheet.font).height + 5
    private val visibleRows: Int get() = ((sheet.height + heightOfRow - 1) / heightOfRow).coerceAtLeast(1)

    // The event thread owns front. During a distant seek, one IO coroutine owns
    // back and paints only BufferedImages using a snapshot, never Swing components.
    private var front = RowCache()
    private var back = RowCache()
    private var lastLayout: RowLayout? = null
    private var pageFile = original
    private var syntax = Syntax(languageOf(original.path))

    fun highlight(style: Syntax) {
        syntax = style
        lastLayout = null
        sheet.repaint()
    }

    private data class RowLayout(
        val width: Int, val h: Int, val font: Font, val baseline: Int, val left: Int, val dpi: Double,
        val document: TextFile, val syntax: Syntax
    ) {
        private val gutter = font.deriveFont(12f)

        fun draw(g: Graphics2D, row: Row) {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB)
            g.color = Color.WHITE
            g.fillRect(0, 0, width + 1, h + 1)
            g.color = Color(0xF5F8FA)
            g.fillRect(0, 0, LEFT - 12, h)
            g.font = gutter
            g.color = Color(0x68808D)
            g.drawString(row.offset.toString(), 10, baseline)
            if (row.continued) g.drawString("↳", LEFT - 29, baseline)
            g.font = font
            g.clipRect(LEFT - 6, 0, width, h)
            val normal = Color(0x1D303E)
            val text = row.text.replace("\t", "    ")
            var at = 0
            var x = LEFT - left
            fun draw(to: Int, color: Color) {
                if (to <= at) return
                val part = text.substring(at, to)
                g.color = color
                g.drawString(part, x, baseline)
                if (to < text.length) x += g.fontMetrics.stringWidth(part)
                at = to
            }
            if (syntax.active) for (span in syntax.line(text).spans) {
                draw(span.start, normal)
                draw(span.end, span.color)
            }
            draw(text.length, normal)
            g.dispose()
        }
    }

    private class RowCache {
        private var previous: RowLayout? = null
        private val images = HashMap<Long, BufferedImage>()
        private val free = ArrayDeque<BufferedImage>()

        fun retain(layout: RowLayout?, first: Long, last: Long) {
            if (previous != layout || layout == null) {
                val old = previous
                if (old != null && layout != null && layout.width == old.width &&
                    layout.h == old.h && layout.dpi == old.dpi) free.addAll(images.values)
                else free.clear()
                previous = layout
                images.clear()
            } else {
                images.entries.removeIf { (pos, image) ->
                    val discard = pos !in first..last
                    if (discard) free.addLast(image)
                    discard
                }
            }
        }

        fun bitmap(layout: RowLayout, row: Row) = images.getOrPut(row.offset) {
            val dpi = layout.dpi
            val image = free.removeFirstOrNull() ?: BufferedImage(
                ceil(layout.width * dpi).toInt(), ceil(layout.h * dpi).toInt(), BufferedImage.TYPE_INT_RGB
            )
            val canvas = image.createGraphics()
            canvas.scale(dpi, dpi)
            layout.draw(canvas, row)
            image
        }

        fun render(layout: RowLayout, page: Page, count: Int) {
            val first = min(page.anchor, max(0, page.rows.size - count))
            val last = min(page.rows.lastIndex, first + count)
            retain(layout, page.rows[first].offset, page.rows[last].offset)
            for (i in first..last) bitmap(layout, page.rows[i])
        }
    }

    private val sheet: JComponent = object : JComponent() {
        override fun getInputMethodRequests(): TextInput = input
        override fun paintComponent(g: Graphics) {
            val scale = (g as Graphics2D).transform
            val h = heightOfRow
            val shift = pixelOffset
            val last = min(page.rows.lastIndex, top + (height + shift - 1).coerceAtLeast(0) / h)
            val dpi = scale.scaleX
            val layout = RowLayout(width, h, font, getFontMetrics(font).ascent + 2, horizontal.value, dpi, pageFile, syntax)
            lastLayout = layout.takeIf {
                dpi > 0 && dpi == scale.scaleY && width.toDouble() * height * dpi * dpi <= 9_000_000
            }
            front.retain(lastLayout, offset, page.rows[last].offset)
            for (i in top..last) {
                val row = page.rows[i]
                val y = h * (i - top) - shift
                if (!g.hitClip(0, y, width, h)) continue
                if (lastLayout != null) {
                    val bitmap = front.bitmap(layout, row)
                    if (dpi == 1.0) g.drawImage(bitmap, 0, y, null)
                    else {
                        // Map cached device pixels 1:1 without resampling glyphs at fractional scales.
                        val origin = (round(y * dpi + scale.translateY) - scale.translateY) / dpi
                        g.drawImage(bitmap, AffineTransform(1 / dpi, 0.0, 0.0, 1 / dpi, 0.0, origin), null)
                    }
                } else layout.draw(g.create(0, y, width, h) as Graphics2D, row)
                paintInput(g, row, y, layout)
            }
            val bottom = (last - top + 1) * h - shift
            g.color = Color.WHITE
            g.fillRect(0, bottom, width, height - bottom)
            painted()
        }
    }

    private val input: TextInput = TextInput(sheet, ::caretBounds, ::insert)

    init {
        add(sheet)
        add(vertical, BorderLayout.EAST)
        add(horizontal, BorderLayout.SOUTH)
        sheet.isFocusable = true
        sheet.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = refresh()
        })
        horizontal.unitIncrement = 48
        horizontal.addAdjustmentListener { sheet.repaint() }
        vertical.addAdjustmentListener { event ->
            if (!updating && !stopped && !locked && !loadingEdit) scrollBarChanged(event)
        }
        addMouseWheelListener {
            if (it.isShiftDown) horizontal.value += it.wheelRotation * 72
            else {
                val lines = if (it.scrollType == MouseWheelEvent.WHEEL_BLOCK_SCROLL)
                    max(1, visibleRows - 1) else it.scrollAmount
                enqueue { scroll(it.preciseWheelRotation * lines) }
            }
        }
        sheet.cursor = Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR)
        sheet.focusTraversalKeysEnabled = false
        sheet.enableInputMethods(true)
        sheet.addInputMethodListener(input)
        sheet.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = resetBlink()
            override fun focusLost(e: FocusEvent) {
                blink.stop()
                sheet.repaint()
            }
        })
        sheet.componentPopupMenu = JPopupMenu().apply {
            add("撤销").addActionListener { undo() }
            add("重做").addActionListener { redo() }
            addSeparator()
            add("剪切").addActionListener { cut() }
            add("复制").addActionListener { copySelection() }
            add("粘贴").addActionListener { paste() }
            add("全选").addActionListener { selectAll() }
        }
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1) return
                focusSheet()
                enqueue { place(e.x, e.y, e.isShiftDown, e.clickCount) }
            }
            override fun mouseDragged(e: MouseEvent) {
                if (e.modifiersEx and MouseEvent.BUTTON1_DOWN_MASK == 0) return
                lastDrag = e.point
                if (e.y !in 0 until sheet.height) autoScroll.start() else autoScroll.stop()
                if (!loadingEdit && !locked) place(e.x, e.y, true, 1)
            }
            override fun mouseReleased(e: MouseEvent) { autoScroll.stop() }
        }
        sheet.addMouseListener(mouse)
        sheet.addMouseMotionListener(mouse)
        sheet.addKeyListener(object : KeyAdapter() {
            private var high: Char? = null
            override fun keyTyped(e: KeyEvent) {
                if (e.isControlDown && !e.isAltDown || e.isMetaDown) return
                val c = e.keyChar
                if (c == KeyEvent.CHAR_UNDEFINED || c.isISOControl()) return
                if (c.isHighSurrogate()) { high = c; return }
                val value = if (c.isLowSurrogate()) (high ?: return).toString() + c else c.toString()
                high = null
                insert(value)
                e.consume()
            }

            override fun keyPressed(e: KeyEvent) {
                if (e.isAltDown || e.isMetaDown) return
                when (e.keyCode) {
                    KeyEvent.VK_BACK_SPACE -> erase(true)
                    KeyEvent.VK_DELETE -> erase(false)
                    KeyEvent.VK_TAB -> insert("\t")
                    KeyEvent.VK_ENTER -> insert("\n")
                    KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_HOME, KeyEvent.VK_END,
                    KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN ->
                        navigate(e.keyCode, e.isShiftDown, e.isControlDown)
                    else -> return
                }
                e.consume()
            }
        })
    }

    private var lastDrag = Point()
    private val autoScroll = Timer(45) {
        if (!loadingEdit) {
            val dy = if (lastDrag.y < 0) -1 else 1
            val steps = 1 + (max(-lastDrag.y, lastDrag.y - sheet.height) / heightOfRow).coerceIn(0, 7)
            navigate(if (dy < 0) KeyEvent.VK_UP else KeyEvent.VK_DOWN, true, false, steps)
        }
    }

    private fun place(x: Int, y: Int, extend: Boolean, clicks: Int) {
        halt()
        val row = page.rows[(top + (y.coerceIn(0, max(0, sheet.height - 1)) + pixelOffset) / heightOfRow)
            .coerceIn(page.rows.indices)]
        if (!row.editable) return invalidRow()
        val column = row.columnAt(x - LEFT + horizontal.value, metrics)
        desiredX = null
        if (clicks >= 3 || x < LEFT - 6 && !extend) {
            mark = row.offset
            move(row.end, true)
        } else if (clicks == 2 && row.text.isNotEmpty()) {
            val words = java.text.BreakIterator.getWordInstance()
            words.setText(row.text)
            val i = min(column, row.text.lastIndex)
            mark = row.atColumn(words.preceding(i + 1), file.charset)
            move(row.atColumn(words.following(i), file.charset), true)
        } else move(row.atColumn(column, file.charset), extend, false)
    }

    private fun invalidRow() = report("当前行包含无效编码或二进制内容，无法在行内编辑")

    private fun caretBounds(): Rectangle {
        val i = page.index(caret)
        val row = page.rows[i]
        val x = LEFT - horizontal.value + row.xAt(row.column(caret, file.charset), metrics)
        return Rectangle(x, (i - top) * heightOfRow - pixelOffset, 1, heightOfRow)
    }

    private fun paintInput(g: Graphics2D, row: Row, y: Int, layout: RowLayout) {
        fun x(at: Long) = LEFT - layout.left + row.xAt(row.column(at, file.charset), metrics)
        if (start < end && row.offset < end && row.end > start) {
            val from = max(LEFT - 5, x(start))
            val to = x(end) + if (end >= row.end && row.delimiter.isNotEmpty()) metrics.charWidth(' ') else 0
            g.color = Color(44, 139, 228, 74)
            g.fillRect(from, y, max(0, to - from), layout.h)
        }
        if (!sheet.hasFocus() || caret < row.offset || caret >= row.end && !(row === page.rows.last() && caret == row.end)) return
        val left = x(caret)
        if (left < LEFT - 6) return
        val composing = input.composition
        if (composing.isNotEmpty()) {
            val w = metrics.stringWidth(composing)
            g.color = Color.WHITE
            g.fillRect(left, y, w, layout.h)
            g.color = Color(0x006955)
            g.font = layout.font
            g.drawString(composing, left, y + layout.baseline)
            g.drawLine(left, y + layout.baseline + 2, left + w, y + layout.baseline + 2)
        } else if (blinkOn && !locked) {
            g.color = Color(0x102F41)
            g.fillRect(left, y + 1, 2, layout.h - 3)
        }
    }

    private fun resetBlink() {
        blinkOn = true
        if (sheet.hasFocus()) blink.restart()
        sheet.repaint()
    }

    // Serialize input only while a new caret window is being read. Scroll samples
    // can be superseded. Edits, keyboard commands and save must remain ordered.
    private val commands = ArrayDeque<() -> Unit>()
    private var loadingEdit = false
    private var editingJob: Job? = null
    private var locked = false
    private var draining = false

    fun lock(value: Boolean) {
        locked = value
        if (value) {
            halt()
            autoScroll.stop()
        }
        sheet.repaint()
    }

    fun enqueue(command: () -> Unit) {
        if (locked || stopped) return
        commands.addLast(command)
        drain()
    }

    private fun drain() {
        if (draining) return
        draining = true
        try {
            while (!loadingEdit && !locked && !stopped && commands.isNotEmpty()) commands.removeFirst()()
        } finally { draining = false }
    }

    private fun loaded(at: Long) = at >= page.rows.first().offset &&
        (at < page.rows.last().end || page.rows.last().end == file.size && at <= file.size)

    private fun readCaret(at: Long, resume: (() -> Unit)? = null) {
        halt()
        val oldOffset = offset
        val fraction = position - top
        val snapshot = file
        loadingEdit = true
        editingJob = scope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) { snapshot.page(at) }
                if (stopped) return@launch
                val i = fresh.index(oldOffset)
                page = fresh
                pageFile = snapshot
                position = if (fresh.rows[i].offset == oldOffset) i + fraction
                    else max(0.0, fresh.anchor - visibleRows / 2.0)
                loadingEdit = false
                reveal()
                if (resume != null) commands.addFirst(resume)
                drain()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                commands.clear()
                loadingEdit = false
                report(e.message ?: "读取失败")
            }
        }
    }

    private fun reveal() {
        val index = page.index(caret)
        val rows = max(1.0, sheet.height.toDouble() / heightOfRow)
        position = position.coerceIn(index + 1 - rows, index.toDouble())
        val row = page.rows[index]
        val x = row.xAt(row.column(caret, file.charset), metrics)
        val width = max(1, sheet.width - LEFT - 12)
        val left = horizontal.value.coerceIn(max(0, x - width), x)
        if (left != horizontal.value) horizontal.setValues(left, width, 0, max(horizontal.maximum, left + width))
        lastReported = -1
        refresh()
        resetBlink()
    }

    private fun move(to: Long, extend: Boolean, show: Boolean = true) {
        halt()
        caret = to
        if (!extend) mark = to
        if (!loaded(to)) readCaret(to)
        else if (show) reveal() else {
            lastReported = -1
            refresh()
            resetBlink()
        }
    }

    fun select(from: Long, to: Long) = enqueue {
        mark = from
        desiredX = null
        move(to, true)
    }

    fun selectAll() = enqueue {
        mark = file.bom.toLong()
        desiredX = null
        move(file.size, true)
    }

    private fun atCaret(action: (Row, Int) -> Unit) {
        val index = page.index(caret)
        val row = page.rows[index]
        if (!loaded(caret) || index < visibleRows && page.rows.first().offset > file.bom ||
            index + visibleRows >= page.rows.size && page.rows.last().end < file.size) {
            readCaret(caret) { atCaret(action) }
        } else if (row.editable) action(row, index) else invalidRow()
    }

    private fun adjacent(row: Row, i: Int, backwards: Boolean, word: Boolean = false): Long {
        val col = row.column(caret, file.charset)
        if (backwards && col == 0) {
            val prev = page.rows.getOrNull(i - 1) ?: return caret
            if (!prev.editable) { invalidRow(); return caret }
            val end = if (!row.continued || prev.text.isEmpty()) prev.text.length
                else prev.text.offsetByCodePoints(prev.text.length, -1)
            return prev.atColumn(end, file.charset)
        }
        if (!backwards && col == row.text.length) return row.end
        val next = if (word) {
            val words = java.text.BreakIterator.getWordInstance()
            words.setText(row.text)
            if (backwards) words.preceding(col) else words.following(col)
        } else row.text.offsetByCodePoints(col, if (backwards) -1 else 1)
        return row.atColumn(next, file.charset)
    }

    internal fun navigate(key: Int, extend: Boolean, ctrl: Boolean, steps: Int = 1) = enqueue {
        if (ctrl && (key == KeyEvent.VK_HOME || key == KeyEvent.VK_END)) {
            desiredX = null
            move(if (key == KeyEvent.VK_HOME) file.bom.toLong() else file.size, extend)
            return@enqueue
        }
        atCaret { row, i ->
            val to = when (key) {
                KeyEvent.VK_HOME -> row.offset
                KeyEvent.VK_END -> row.atColumn(row.text.length, file.charset)
                KeyEvent.VK_LEFT -> if (!extend && start < end) start else adjacent(row, i, true, ctrl)
                KeyEvent.VK_RIGHT -> if (!extend && start < end) end else adjacent(row, i, false, ctrl)
                else -> {
                    val dx = desiredX ?: row.xAt(row.column(caret, file.charset), metrics)
                    desiredX = dx
                    val lines = when (key) {
                        KeyEvent.VK_UP -> -steps
                        KeyEvent.VK_DOWN -> steps
                        KeyEvent.VK_PAGE_UP -> 1 - visibleRows
                        else -> visibleRows - 1
                    }
                    val target = page.rows[(i + lines).coerceIn(page.rows.indices)]
                    if (!target.editable) return@atCaret invalidRow()
                    move(target.atColumn(target.columnAt(dx, metrics), file.charset), extend)
                    return@atCaret
                }
            }
            desiredX = null
            move(to, extend)
        }
    }

    private data class Revision(val file: TextFile, val caret: Long, val mark: Long)
    private fun state() = Revision(file, caret, mark)
    private val undoStack = ArrayDeque<Revision>()
    private val redoStack = ArrayDeque<Revision>()

    private fun applyState(revision: Revision) {
        file = revision.file
        caret = revision.caret
        mark = revision.mark
        desiredX = null
        changed(file !== original)
        readCaret(caret)
    }

    fun undo() = enqueue {
        if (undoStack.isNotEmpty()) {
            redoStack.addLast(state())
            applyState(undoStack.removeLast())
        }
    }

    fun redo() = enqueue {
        if (redoStack.isNotEmpty()) {
            undoStack.addLast(state())
            applyState(redoStack.removeLast())
        }
    }

    private fun replace(from: Long, to: Long, value: String) {
        if (from == to && value.isEmpty()) return
        val updated = try {
            file.replace(from, to, value)
        } catch (_: java.nio.charset.CharacterCodingException) {
            report("无法使用当前编码写入这些字符")
            return
        }
        val after = to + (updated.size - file.size)
        if (undoStack.size >= 1000) undoStack.removeFirst()
        undoStack.addLast(state())
        redoStack.clear()
        applyState(Revision(updated, after, after))
    }

    fun insert(value: String) = enqueue { insertNow(value) }

    private fun insertNow(value: String) {
        val normalized = if ('\n' in value || '\r' in value)
            value.replace("\r\n", "\n").replace('\r', '\n').replace("\n", eol) else value
        if (start < end) replace(start, end, normalized)
        else atCaret { _, _ -> replace(caret, caret, normalized) }
    }

    fun erase(backwards: Boolean) = enqueue {
        if (start < end) replace(start, end, "")
        else atCaret { row, i ->
            val other = adjacent(row, i, backwards)
            replace(min(caret, other), max(caret, other), "")
        }
    }

    fun copySelection() = clipboard(false)
    fun cut() = clipboard(true)
    private fun clipboard(cut: Boolean) = enqueue {
        if (start == end) return@enqueue
        if (end - start > 32L * 1024 * 1024) {
            report("所选内容超过 32 MiB，无法放入剪贴板")
            return@enqueue
        }
        val before = state()
        val from = start
        val to = end
        loadingEdit = true
        editingJob = scope.launch {
            try {
                val value = withContext(Dispatchers.IO) { before.file.selectedText(from, to) }
                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(value), null)
                loadingEdit = false
                if (cut && !stopped && state() == before) replace(from, to, "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadingEdit = false
                report(e.message ?: "复制失败")
            }
            drain()
        }
    }

    fun paste() = enqueue {
        try {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            val format = java.awt.datatransfer.DataFlavor.stringFlavor
            if (clipboard.isDataFlavorAvailable(format)) insertNow(clipboard.getData(format) as String)
        } catch (_: Exception) { report("无法读取剪贴板") }
    }

    fun focusSheet() { sheet.requestFocusInWindow() }
    fun zoom(size: Int) {
        sheet.font = editorFont(size)
        lastReported = -1
        refresh()
    }

    private fun refresh() {
        if (stopped || locked || loadingEdit) return
        position = position.coerceIn(0.0, maxPosition)
        if (abs(position - round(position)) < 1e-7) position = round(position)
        val viewportEnd = page.rows[min(top + visibleRows - 1, page.rows.lastIndex)].end
        val ratio = SCALE.toDouble() / max(1, file.size)
        val extent = max(1, ((viewportEnd - offset) * ratio).roundToInt())
        updating = true
        if (!vertical.valueIsAdjusting && !dragging && !waitingForSeek) {
            val bottom = position == maxPosition && page.rows.last().end == file.size
            val value = if (bottom && offset > file.bom) SCALE else (bytePosition() * ratio).roundToInt()
            vertical.setValues(value, extent, 0, SCALE + extent)
        }
        vertical.blockIncrement = extent
        vertical.unitIncrement = max(1, extent / visibleRows)
        val space = max(0, sheet.width - LEFT)
        val contentWidth = page.widthUnits * sheet.getFontMetrics(sheet.font).charWidth('M')
        horizontal.setValues(horizontal.value, space, 0, max(horizontal.value + space, contentWidth))
        updating = false
        val now = System.nanoTime()
        if (offset != lastReported && (!clock.isRunning || now - lastReportTime >= 50_000_000)) {
            lastReported = offset
            lastReportTime = now
            val percent = "%.2f".format(offset * 100.0 / max(1, file.size))
            val selection = if (end > start) "    已选 ${end - start} B" else ""
            val column = if (loaded(caret)) "    列 ${page.rows[page.index(caret)].column(caret, file.charset) + 1}" else ""
            report("位置 $percent%    光标 $caret B$column$selection")
        }
        sheet.repaint()
    }

    private fun bytePosition(): Double {
        val row = page.rows[top]
        return row.offset + (position - top) * (row.end - row.offset)
    }

    private fun animate(duration: Double) {
        timeLeft = duration
        if (!clock.isRunning) {
            lastTick = System.nanoTime()
            clock.start()
        }
    }

    private fun halt() {
        clock.stop()
        distance = 0.0
        dragging = false
        waitingForSeek = false
        pending = null
        generation++
    }

    private fun scroll(lines: Double) {
        if (lines == 0.0 || stopped) return
        if (dragging) {
            val destination = dragTarget
            halt()
            goTo(destination, Kind.SEEK)
        }
        // Reversal cancels the old momentum. Tiny touchpad deltas are retained.
        if (lines * distance < 0) distance = 0.0
        distance += lines
        animate(if (abs(lines) < 1.0) 65.0 else 125.0)
    }

    private fun scrollBarChanged(event: AdjustmentEvent) {
        val dest = (event.value.toDouble() / SCALE * file.size).roundToLong()
        if (!event.valueIsAdjusting && !dragging) {
            val delta = event.value - (bytePosition() * SCALE / max(1, file.size)).roundToInt()
            when (abs(delta)) {
                vertical.unitIncrement -> scroll(delta.sign.toDouble())
                vertical.blockIncrement -> scroll(delta.sign * max(1.0, visibleRows - 1.0))
                else -> seek(dest)
            }
            return
        }
        if (!dragging) {
            halt()
            dragging = true
            dragPosition = bytePosition()
            lastSample = -1
        }
        // Keep the native thumb under the pointer. Only the document is interpolated.
        if ((dest - dragPosition) * (dragTarget - dragPosition) < 0) {
            generation++
            pending = null
        }
        dragTarget = dest
        animate(if (event.valueIsAdjusting) 60.0 else 42.0)
    }

    private fun tick() {
        if (stopped || waitingForSeek) return
        val now = System.nanoTime()
        val dt = ((now - lastTick) / 1e6).coerceIn(0.1, 32.0)
        lastTick = now
        val remaining = max(0.0, timeLeft - dt)
        val t = if (timeLeft > 0) remaining / timeLeft else 0.0
        val step = 1.0 - t * t
        timeLeft = remaining
        if (dragging) {
            dragPosition += (dragTarget - dragPosition) * step
            val sample = if (t == 0.0) dragTarget else dragPosition.roundToLong()
            if (t == 0.0) clock.stop()
            if (t == 0.0 && !vertical.valueIsAdjusting) {
                dragging = false
                generation++
                pending = null
                goTo(sample, Kind.SEEK)
            } else if (sample != lastSample) {
                lastSample = sample
                goTo(sample, Kind.DRAG)
            }
            return
        }

        val direction = distance.sign
        val old = position
        val wanted = distance * step
        position = (old + wanted).coerceIn(0.0, maxPosition)
        distance -= position - old
        val edge = if (direction > 0) position == maxPosition else position == 0.0
        val more = if (direction > 0) page.rows.last().end < file.size else page.rows.first().offset > file.bom
        if ((edge && !more) || abs(distance) < 1e-7) {
            distance = 0.0
            clock.stop()
        } else if (edge) {
            // Preserve unconsumed input while waiting for the neighbouring rows.
            timeLeft = max(timeLeft, 65.0)
        }
        refresh()
        val available = if (direction > 0) maxPosition - position else position
        if (more && available < 96 && job?.isActive != true) {
            request(Request(offset, Kind.PREFETCH, generation))
        }
    }

    fun seek(pos: Long) {
        if (stopped) return
        halt()
        goTo(pos, Kind.SEEK)
    }

    private enum class Kind { PREFETCH, DRAG, SEEK }
    private data class Request(val offset: Long, val kind: Kind, val generation: Long)

    private fun goTo(pos: Long, kind: Kind) {
        val dest = pos.coerceIn(file.bom.toLong(), file.size)
        val index = page.index(dest)
        if (dest >= page.rows.first().offset && (page.rows.last().end == file.size ||
                dest < page.rows.last().end && index + visibleRows + 1 < page.rows.size)) {
            // An in-memory hit supersedes even a read that's already running.
            generation++
            pending = null
            locate(index, dest)
        } else {
            waitingForSeek = kind == Kind.SEEK
            request(Request(dest, kind, generation))
        }
    }

    private fun locate(index: Int, dest: Long) {
        val row = page.rows[index]
        position = index.toDouble()
        if (row.end > row.offset) {
            position += (dest - row.offset).toDouble() / (row.end - row.offset)
        }
        refresh()
    }

    // One in-flight read plus a replaceable target. During a drag, display completed
    // samples even if the pointer has moved on; suppress responses from older gestures.
    private fun request(next: Request) {
        pending = next
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                val read = pending ?: break
                pending = null
                val count = visibleRows
                val snapshot = file
                val layout = lastLayout.takeUnless { read.kind == Kind.PREFETCH || it?.document !== snapshot }
                val buffer = back
                val result = try {
                    withContext(Dispatchers.IO) {
                        val loaded = if (read.kind == Kind.DRAG) snapshot.page(read.offset, max(48, count + 8))
                            else snapshot.page(read.offset)
                        if (layout != null) buffer.render(layout, loaded, count)
                        loaded
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (read.generation == generation) {
                        halt()
                        report(e.message ?: "读取失败")
                    }
                    continue
                }
                if (read.generation != generation || stopped) continue
                if (read.kind == Kind.PREFETCH) {
                    val old = offset
                    val i = result.index(old)
                    if (result.rows[i].offset == old &&
                        (i + visibleRows + 1 < result.rows.size || result.rows.last().end == file.size)) {
                        position = i + (position - top)
                        page = result
                        refresh()
                    }
                } else {
                    if (layout != null && layout == lastLayout) {
                        back = front
                        front = buffer
                    }
                    waitingForSeek = false
                    page = result
                    locate(page.anchor, read.offset)
                }
            }
        }
    }

    fun stop() {
        stopped = true
        halt()
        commands.clear()
        editingJob?.cancel()
        autoScroll.stop()
        blink.stop()
        job?.cancel()
    }
}
