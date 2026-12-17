package com.helloluckyhuang.mytextediter.editor

import com.helloluckyhuang.mytextediter.editor.analysis.atBody
import com.helloluckyhuang.mytextediter.editor.analysis.hiding
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.Key
import com.helloluckyhuang.mytextediter.editor.analysis.Block
import com.helloluckyhuang.mytextediter.editor.analysis.FoldKind
import com.helloluckyhuang.mytextediter.editor.analysis.BracketGuides
import com.helloluckyhuang.mytextediter.editor.analysis.CodeStructure
import com.helloluckyhuang.mytextediter.editor.analysis.EditedWord
import com.helloluckyhuang.mytextediter.editor.analysis.prepareEditedWord
import com.helloluckyhuang.mytextediter.editor.analysis.visiblePage
import com.helloluckyhuang.mytextediter.editor.layout.WrapLayout
import com.helloluckyhuang.mytextediter.language.escapedAt
import com.helloluckyhuang.mytextediter.language.languageOf
import com.helloluckyhuang.mytextediter.language.partner
import com.helloluckyhuang.mytextediter.language.quoteEnd
import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.adjacentBoundary
import com.helloluckyhuang.mytextediter.text.atColumn
import com.helloluckyhuang.mytextediter.text.column
import com.helloluckyhuang.mytextediter.text.FULL_ANALYSIS_LIMIT
import com.helloluckyhuang.mytextediter.text.Page
import com.helloluckyhuang.mytextediter.text.Row
import com.helloluckyhuang.mytextediter.text.TAB_SIZE
import com.helloluckyhuang.mytextediter.text.TextFile
import kotlin.math.*
import kotlinx.coroutines.*

internal interface LineMetrics {
    val tableWidth: Int get() = 0
    fun xAt(row: Row, column: Int): Int
    fun columnAt(row: Row, x: Int): Int
}

// All documents have the same byte-based selection, revision history, input queue
// and viewport. No UI widgets or native drawing resources are owned by this model.
internal class DocumentState(
    private val scope: CoroutineScope, private val original: TextFile, initial: Page,
    internal val report: (String) -> Unit, private val changed: (Boolean) -> Unit,
    initialCaret: Long = original.bom.toLong(), savedEol: String? = null
) {
    // The source page keeps file rows intact for syntax, logical columns and reflow.
    // The displayed page can have additional rows sharing the same byte positions.
    var sourcePage by mutableStateOf(initial, referentialEqualityPolicy())
        private set
    private var wrapping: WrapLayout? = null
    private var reflow: Job? = null
    var page by mutableStateOf(initial, referentialEqualityPolicy())
        private set
    var file by mutableStateOf(original)
        private set
    fun isModified(row: Row) = file !== original && file.modified(row)
    val originalEol = savedEol ?: page.rows.firstOrNull { it.delimiter.isNotEmpty() }?.delimiter ?: "\r\n"
    var eol by mutableStateOf(originalEol)
    var outputEncoding by mutableStateOf(original.encoding)
    var readOnly by mutableStateOf(false)
    var indentUnit by mutableStateOf(
        if (initial.rows.firstOrNull { it.text.startsWith('\t') || it.text.startsWith("  ") }
                ?.text?.startsWith('\t') == true) "\t" else " ".repeat(TAB_SIZE)
    )
    var languageOverride by mutableStateOf<String?>(null)
        private set
    private val detectedLanguage = languageOf(original.path)
    val languageId get() = languageOverride ?: detectedLanguage

    fun setLanguage(id: String?) {
        val previous = languageId
        languageOverride = id
        if (previous == languageId) return
        unfold()
        pendingPaint = null
        analyzed = null
        analyze()
    }

    var caret by mutableLongStateOf(initialCaret.coerceIn(original.bom.toLong(), original.size))
        private set
    // A soft break has two visual caret positions but only one byte offset.
    private var upstream by mutableStateOf(false)
    val caretIndex: Int get() {
        val i = page.index(caret)
        return if (upstream && i > 0 && page.rows[i].offset == caret && page.rows[i].continued) i - 1 else i
    }
    private var mark by mutableLongStateOf(caret)
    val start get() = min(caret, mark)
    val end get() = max(caret, mark)
    internal var columnMode = false
    internal var columnClipboard: String? = null
    var secondary by mutableStateOf<List<Span>>(emptyList())
        private set
    val selections get() = listOf(Span(mark, caret)) + secondary
    private var desiredX: Int? = null
    var width by mutableIntStateOf(1)
        private set
    var height by mutableIntStateOf(1)
        private set
    var gutter by mutableIntStateOf(76)
        private set
    var heightOfRow by mutableIntStateOf(24)
        private set
    var horizontal by mutableIntStateOf(0)
        private set
    var maxHorizontal by mutableIntStateOf(0)
        private set
    private var cellWidth = 10
    private var geometry by mutableStateOf<LineMetrics?>(null, referentialEqualityPolicy())
    private val metrics get() = checkNotNull(geometry)
    fun detach(lines: LineMetrics) {
        if (geometry === lines) geometry = null
    }
    fun uses(lines: LineMetrics) = geometry === lines
    var writeClipboard: (String) -> Unit = {}
    var readClipboard: () -> String? = { null }
    private var position by mutableDoubleStateOf(page.anchor.toDouble())
    val top get() = position.toInt().coerceIn(page.rows.indices)
    val offset get() = page.rows[top].offset
    val pixelOffset get() = ((position - top) * heightOfRow).roundToInt()
    private val maxPosition get() = max(0.0, page.rows.size - max(1, height).toDouble() / heightOfRow)
    val visibleRows get() = ((height + heightOfRow - 1) / heightOfRow).coerceAtLeast(1)
    var fraction by mutableDoubleStateOf(0.0)
        private set
    var extent by mutableDoubleStateOf(1.0)
        private set
    var animating by mutableStateOf(false)
        private set
    private var adjusting = false
    var blinkKey by mutableIntStateOf(0)
        private set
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

    val scrolling get() = loadingEdit || animating || waitingForSeek || job?.isActive == true
    private var stopped = false
    var featuresReady by mutableStateOf(false)
        private set
    private var foldIndex by mutableStateOf<CodeStructure?>(null)
    private var foldJob: Job? = null
    private val foldTree get() = foldIndex ?: structure
    private var structure by mutableStateOf<CodeStructure?>(null)
    // Keep all collapsed headers in document order. Only outermost ranges
    // participate in paging, line numbering and hit testing.
    private class FoldState(val all: List<Block>) {
        val visible = buildList<Block> {
            for (block in all) {
                if (isEmpty() || block.header >= last().end) add(block)
            }
        }
        fun without(block: Block) = FoldState(all - block)
    }
    private var foldState by mutableStateOf(FoldState(emptyList()))
    val folds get() = foldState.visible
    // Transient annotations are for painting only. Editing commands wait for
    // verified structure instead of acting on approximate fold boundaries.
    private class Annotations(val guides: BracketGuides?, val arrows: Set<Long>, val headers: List<StickyRow>)
    var editedWord by mutableStateOf<EditedWord?>(null)
        private set
    var lastEdit: TextEdit? = null
        private set
    private var pendingPaint by mutableStateOf<Annotations?>(null)
    private var editingHeaders by mutableStateOf(emptyList<StickyRow>())
    private var analysis: Job? = null
    private var analyzed: TextFile? = null
    fun enableFeatures() {
        if (stopped || featuresReady) return
        featuresReady = true
        analyze()
        if (firstLine == null) resolveLines(sourcePage)
    }

    private fun analyze() {
        if (!featuresReady || stopped) return
        val snapshot = file
        val source = sourcePage
        val language = languageId
        val collapsed = folds
        val entire = snapshot.size <= FULL_ANALYSIS_LIMIT
        if (entire && analyzed === snapshot) return
        if (analyzed !== snapshot) {
            foldJob?.cancel()
            foldIndex = null
            foldJob = null
            // Keep the cheap viewport analysis independent of the cross-page index.
            if (!entire && snapshot.size <= 32L * 1024 * 1024) indexFolds(snapshot, language, source, true)
        }
        analysis?.cancel()
        analyzed = snapshot
        structure = null
        analysis = scope.launch {
            try {
                if (entire && snapshot.size > 131072) delay(150)
                val parsed = withContext(Dispatchers.IO) {
                    CodeStructure.scan(snapshot, source, entire, collapsed, language) { ensureActive() }
                }
                if (snapshot === file && !stopped) structure = parsed
            } catch (e: CancellationException) { throw e }
            catch (_: java.io.IOException) { analyzed = null }
            catch (_: IllegalStateException) { analyzed = null }
            finally {
                if (isActive && snapshot === file) {
                    editingHeaders = emptyList()
                    pendingPaint = null
                }
            }
        }
    }

    fun supplementFolds(snapshot: TextFile, extra: List<Pair<Block, Int>>) {
        if (snapshot !== file || stopped || snapshot.size > FULL_ANALYSIS_LIMIT) return
        val job = analysis ?: return
        foldJob?.cancel()
        foldJob = scope.launch {
            job.join()
            val local = structure ?: return@launch
            val combined = if (extra.isEmpty()) null else withContext(Dispatchers.Default) { local.supplemented(extra) }
            if (file === snapshot && analysis === job && !stopped) foldIndex = combined
        }
    }

    private fun indexFolds(snapshot: TextFile, language: String, source: Page, deferred: Boolean) {
        foldJob = scope.launch {
            if (deferred) delay(650)
            try {
                val tree = withContext(Dispatchers.IO) {
                    CodeStructure.scan(snapshot, source, true, emptyList(), language) { ensureActive() }
                }
                if (file === snapshot && languageId == language && !stopped) foldIndex = tree
            } catch (e: CancellationException) { throw e }
            catch (_: java.io.IOException) { if (!deferred) report("无法读取折叠范围") }
            catch (_: IllegalStateException) { if (!deferred) report("文件已改变，无法读取折叠范围") }
        }
    }

    val bracketGuides get() = structure?.guides ?: pendingPaint?.guides
    fun pendingArrow(header: Long) = pendingPaint?.arrows?.contains(header) == true

    fun paintedMatch(): Pair<Long, Long>? = matchIn(bracketGuides)
    private fun matchIn(guides: BracketGuides?): Pair<Long, Long>? {
        val map = guides?.tokens ?: return null
        val pos = if (caret in map) caret else caret - unitBytes
        return map[pos]?.let { pos to it.mate }
    }
    val unitBytes get() = if (file.bom == 2) 2L else 1L
    fun match() = matchIn(structure?.guides)

    fun jumpPair() = enqueue {
        match()?.let { move(it.second, false) } ?: report("当前位置没有配对括号")
    }

    class FoldView(val page: Page, val source: Page, val folds: List<Block>, val firstLine: Long?, val top: Int, val pixels: Int)
    class FoldMotion(val block: Block, val before: FoldView, val expanding: Boolean) {
        var progress by mutableFloatStateOf(0f)
    }
    var foldMotion by mutableStateOf<FoldMotion?>(null)
        private set
    fun finishFold() { foldMotion = null }

    // A published analysis snapshot is immutable. Search only already indexed scopes.
    val indexedScopes get() = foldTree?.blocks?.values.orEmpty()

    private fun collapsedAt(at: Long) = folds.getOrNull(folds.binarySearchBy(at) { it.header })

    fun blockAt(at: Long) = collapsedAt(at) ?: foldTree?.blocks?.get(at) ?: structure?.blocks?.get(at)
    fun toggleFold(clickedHeader: Long? = null): Unit = enqueue {
        if (clickedHeader == null && file.size > FULL_ANALYSIS_LIMIT && foldIndex == null &&
            foldJob?.isActive != true && structure?.blocks?.get(sourcePage.rows[sourcePage.index(caret)].offset) == null &&
            structure?.enclosing(caret, 1).isNullOrEmpty()) {
            indexFolds(file, languageId, sourcePage, false)
        }
        val job = if (clickedHeader == null && foldIndex == null && foldJob?.isActive == true) foldJob else analysis
        if ((clickedHeader == null || pendingArrow(clickedHeader)) && job?.isActive == true) {
            val snapshot = file
            scope.launch {
                job.join()
                if (file === snapshot && !loadingEdit && (analysis === job || foldJob === job && foldIndex != null))
                    toggleFold(clickedHeader)
            }
            return@enqueue
        }
        val block = if (clickedHeader != null) {
            // A queued click can outlive its row when an ancestor closes.
            if (!loaded(clickedHeader) || sourcePage.rows[sourcePage.index(clickedHeader)].offset != clickedHeader) return@enqueue
            blockAt(clickedHeader) ?: return@enqueue
        } else {
            val header = if (loaded(caret)) sourcePage.rows[sourcePage.index(caret)].offset else caret
            blockAt(header) ?: foldTree?.enclosing(caret, 1)?.lastOrNull()
                ?: return@enqueue report("当前位置没有可折叠的作用域")
        }
        val before = FoldView(page, sourcePage, folds, firstLine, top, pixelOffset)
        val expanding = block in folds
        val next = if (expanding) foldState.without(block)
            else FoldState((foldState.all + block).sortedBy { it.header })
        // Gutter and placeholder clicks should not steal an unrelated selection.
        val keepViewport = clickedHeader != null
        if (!keepViewport || (!expanding && (caret in block.body until block.end || mark in block.body until block.end))) {
            secondary = emptyList()
            caret = block.header
            mark = caret
            upstream = false
            desiredX = null
        }
        readCaret(block.header, next, FoldMotion(block, before, expanding), keepViewport)
    }

    fun foldSelection() = enqueue {
        val from = start
        val until = end
        if (from == until) return@enqueue report("请先选择至少两行文本")
        readForEdit({ snapshot ->
            val context = currentCoroutineContext()
            val check = { context.ensureActive() }
            fun bounds(at: Long): Pair<Long, Long> {
                val page = snapshot.page(at, 3)
                return snapshot.lineBounds(page.rows[page.index(at)], check)
            }
            val (header, body) = bounds(from)
            // A selection ending at column zero excludes that line.
            val (last, stop) = bounds((until - unitBytes).coerceAtLeast(from))
            if (last <= header || stop <= body) null else {
                val count = snapshot.lineAtRow(last, check) - snapshot.lineAtRow(header, check)
                Block(header, body, stop, count.toInt(), "选定范围")
            }
        }) { block ->
            if (block == null) return@readForEdit report("请先选择至少两行文本")
            val keep = foldState.all.filter { old ->
                old.end <= block.header || old.header >= block.end ||
                    old.header > block.header && old.end <= block.end ||
                    old.header < block.header && old.end >= block.end
            }
            secondary = emptyList()
            caret = block.header
            mark = caret
            upstream = false
            desiredX = null
            readCaret(caret, FoldState((keep + block).sortedBy { it.header }))
        }
    }

    fun foldRanges(kind: FoldKind? = null, level: Int = 0, recursive: Boolean = false, expand: Boolean = false) {
        val snapshot = file
        val language = languageId
        if (snapshot.size > FULL_ANALYSIS_LIMIT && foldIndex == null && foldJob?.isActive != true)
            indexFolds(snapshot, language, sourcePage, false)
        val job = if (snapshot.size > FULL_ANALYSIS_LIMIT) foldJob else analysis
        scope.launch {
            job?.join()
            enqueue {
                if (stopped || file !== snapshot || languageId != language) return@enqueue
                val tree = foldTree ?: return@enqueue report("折叠范围尚未就绪")
                val root = if (recursive) {
                    val at = if (loaded(caret)) sourcePage.rows[sourcePage.index(caret)].offset else caret
                    blockAt(at) ?: tree.enclosing(caret, 1).lastOrNull()
                        ?: return@enqueue report("当前位置没有可折叠的作用域")
                } else null
                fun matches(block: Block) = (kind == null || block.kind == kind) &&
                    (level == 0 || tree.level(block) == level) &&
                    (root == null || block.header >= root.header && block.end <= root.end)
                val previous = foldState.all
                readForEdit({
                    val updated = if (expand) previous.filterNot(::matches)
                        else (previous + tree.blocks.values.filter(::matches)).associateBy { it.header }.values.sortedBy { it.header }
                    if (updated == previous) null else FoldState(updated)
                }) { next ->
                    if (next == null) return@readForEdit
                    val covering = next.visible.hiding(caret) ?: next.visible.hiding(mark)
                    if (covering != null) {
                        caret = covering.header
                        mark = caret
                        upstream = false
                        desiredX = null
                    }
                    secondary = emptyList()
                    readCaret(caret, next)
                }
            }
        }
    }

    fun unfold() = enqueue {
        if (folds.isNotEmpty()) {
            readCaret(caret, FoldState(emptyList()))
        }
    }

    class StickyRow(val header: Long, val title: String, val number: Long?, val visibleHeight: Int)

    private class StickyJump(val path: List<StickyRow>) {
        val header = path.last().header
        val parents = path.lastIndex
        var destination = 0.0
    }
    private var jump: StickyJump? = null
    private var pinnedPath by mutableStateOf<List<StickyRow>?>(null)

    fun jumpSticky(path: List<StickyRow>) {
        if (locked || stopped || loadingEdit) return
        halt()
        val target = StickyJump(path)
        jump = target
        if (loaded(target.header) && page.index(target.header) >= target.parents) {
            animateJump(target)
        } else {
            // Fetch only the target window. A new gesture invalidates this read.
            request(Request(target.header, Kind.STICKY, generation))
        }
    }

    private fun animateJump(target: StickyJump) {
        val index = page.index(target.header)
        if (page.rows[index].offset != target.header) {
            halt()
            return
        }
        // Reserve the actual ancestor slots, including adjacent headers.
        // Keep the clicked title pinned until its source row reaches that slot.
        pinnedPath = target.path
        target.destination = (index - target.parents).toDouble().coerceIn(0.0, maxPosition)
        secondary = emptyList()
        caret = target.header
        mark = caret
        upstream = false
        desiredX = null
        horizontal = 0
        // Bound long jumps to the final part of the scroll, even across pages.
        val travel = min(12.0, visibleRows / 2.0)
        position = position.coerceIn(target.destination, min(maxPosition, target.destination + travel))
        animate(135.0 + 7.0 * (position - target.destination))
        refresh()
        resetBlink()
    }

    fun sticky(): List<StickyRow> {
        if (!Appearance.current.sticky || visibleRows < 4) return emptyList()
        pinnedPath?.let { return it }
        if (editingHeaders.isNotEmpty()) return editingHeaders
        val tree = foldTree ?: return emptyList()
        val limit = minOf(3, visibleRows / 4)
        val available = if (loaded(caret) && caretIndex >= top) minOf(limit, caretIndex - top) else limit
        val result = ArrayList<StickyRow>(available)
        var parent: CodeStructure.Scope? = null
        for (slot in 0 until available) {
            val index = top + slot
            val row = page.rows.getOrNull(index) ?: break
            val scope = tree.stickyAt(row.offset, pixelOffset > 0, parent) ?: break
            val block = scope.block
            if (collapsedAt(block.header) != null) break
            // The first row outside the scope pushes this title out of its slot.
            val next = page.rows.getOrNull(index + 1)
            val push = if (next != null && next.offset >= scope.end) pixelOffset else 0
            result.add(StickyRow(block.header, block.title, tree.lineNumber(scope, firstLine), heightOfRow - push))
            if (push > 0) break
            parent = scope
        }
        return result
    }

    private var numbering: Job? = null
    var firstLine by mutableStateOf(initial.firstLine)
        private set

    // Drag samples are intentionally small. The minimap can read a wider window
    // without replacing the interactive page or delaying the next scroll sample.
    suspend fun overviewPage(snapshot: TextFile, at: Long, radius: Int): Page {
        val collapsed = folds
        val source = withContext(Dispatchers.IO) {
            val center = snapshot.visiblePage(at, collapsed)
            val rows = ArrayDeque(center.rows)
            var before = center.index(at)
            while (before < radius && rows.first().offset > snapshot.bom) {
                ensureActive()
                val edge = rows.first().offset
                val previous = snapshot.visiblePage(edge - 1, collapsed).rows
                    .takeWhile { it.end <= edge }.takeLast(radius - before)
                if (previous.isEmpty() || previous.first().offset >= edge) break
                for (row in previous.asReversed()) rows.addFirst(row)
                before += previous.size
            }
            while (rows.size - before < radius && rows.last().end < snapshot.size) {
                ensureActive()
                val edge = rows.last().end
                val next = snapshot.visiblePage(edge, collapsed).rows
                    .dropWhile { it.offset < edge }.take(radius - (rows.size - before))
                if (next.isEmpty() || next.last().end <= edge) break
                rows.addAll(next)
            }
            Page(rows, before)
        }
        return project(source, snapshot)
    }

    private suspend fun project(source: Page, snapshot: TextFile): Page {
        while (true) {
            val layout = wrapping ?: return source
            val projected = withContext(Dispatchers.Default) {
                layout.project(source, snapshot.charset) { ensureActive() }
            }
            if (layout === wrapping) return projected
        }
    }

    private fun rewrap(layout: WrapLayout?) {
        wrapping = layout
        reflow?.cancel()
        horizontal = 0
        desiredX = null
        val source = sourcePage
        val snapshot = file
        reflow = scope.launch {
            val projected = project(source, snapshot)
            if (stopped || sourcePage !== source || file !== snapshot) return@launch
            val oldOffset = offset
            val remainder = position - top
            val keepCaret = loaded(caret) && caretIndex in top until top + visibleRows
            page = projected
            position = projected.index(oldOffset) + remainder
            if (keepCaret) reveal() else refresh()
        }
    }

    private fun showPage(source: Page, next: Page) {
        reflow?.cancel()
        if (editedWord?.matches?.source !== source) editedWord = null
        sourcePage = source
        numbering?.cancel()
        page = next
        analyze()
        firstLine = next.firstLine
        if (featuresReady && firstLine == null) resolveLines(source)
    }

    private fun resolveLines(target: Page) {
        val snapshot = file
        numbering = scope.launch {
            try {
                val number = withContext(Dispatchers.IO) {
                    snapshot.lineAtRow(target.rows.first().offset) { ensureActive() }
                }
                if (!stopped && file === snapshot && sourcePage === target) firstLine = number
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!stopped && file === snapshot && sourcePage === target) report(e.message ?: "行号计算失败")
            }
        }
    }

    fun resize(w: Int, h: Int, left: Int, lineHeight: Int, cell: Int, geometry: LineMetrics, layout: WrapLayout? = null) {
        finishFold()
        if (jump != null) halt()
        pinnedPath = null
        editingHeaders = emptyList()
        width = w
        height = h
        gutter = left
        heightOfRow = lineHeight
        cellWidth = cell
        this.geometry = geometry
        if (layout != wrapping) rewrap(layout)
        refresh()
        drain()
    }

    fun scrollX(to: Int) {
        if (jump != null) halt()
        finishFold()
        horizontal = to.coerceIn(0, maxHorizontal)
    }

    fun autoSelect(up: Boolean, steps: Int) {
        if (!loadingEdit) navigate(if (up) Key.DirectionUp else Key.DirectionDown, true, false, steps)
    }

    fun hitOffset(x: Int, y: Int): Long? {
        if (geometry == null || x < gutter || y !in 0 until height || loadingEdit) return null
        val row = page.rows.getOrNull(top + (y + pixelOffset) / heightOfRow) ?: return null
        if (!row.editable) return null
        return row.atColumn(metrics.columnAt(row, x - gutter + horizontal), file.charset)
    }

    fun dropSelection(target: Long, copy: Boolean) = enqueue {
        val from = start
        val to = end
        if (target in from..to || from == to || secondary.isNotEmpty()) return@enqueue
        if (to - from > 16L * 1024 * 1024) return@enqueue report("拖动选区不能超过 16 MiB")
        val at = if (copy || target < from) target else target - (to - from)
        readForEdit({ original ->
            val text = original.selectedText(from, to)
            val base = if (copy) original else original.replace(from, to, "")
            base.replace(at, at, text)
        }) { updated -> commit(updated, at + (to - from), at, min(target, from), max(target, to)) }
    }

    fun place(x: Int, y: Int, extend: Boolean, clicks: Int) {
        if (locked || stopped || loadingEdit) return
        halt()
        val row = page.rows[(top + (y.coerceIn(0, max(0, height - 1)) + pixelOffset) / heightOfRow)
            .coerceIn(page.rows.indices)]
        if (!row.editable) return invalidRow()
        desiredX = null
        if (clicks >= 2 || x < gutter - 6 && !extend) {
            selectLine(sourcePage.rows[sourcePage.index(row.offset)])
            return
        }
        val column = metrics.columnAt(row, x - gutter + horizontal)
        val at = row.atColumn(column, file.charset)
        move(at, extend, false, column == row.text.length)
    }

    fun selectCurrentLine() = enqueue {
        atCaret { _, _ -> selectLine(sourcePage.rows[sourcePage.index(caret)]) }
    }

    fun clearSelection() = enqueue {
        if (secondary.isNotEmpty()) { secondary = emptyList(); columnMode = false } else if (start != end) move(caret, false)
    }

    internal fun setCursors(values: List<Span>, show: Boolean = true) {
        if (values.isEmpty()) return
        val merged = mergeSpans(values)
        if (merged.size > CURSOR_LIMIT) return report("最多支持 $CURSOR_LIMIT 个光标")
        val primary = merged.first()
        mark = primary.anchor
        desiredX = null
        move(primary.head, true, show)
        secondary = merged.drop(1)
        columnMode = false
    }

    private fun rowAt(y: Int) = (top + (y.coerceIn(0, max(0, height - 1)) + pixelOffset) / heightOfRow)
        .coerceIn(page.rows.indices)

    fun columnDrag(x: Int, y: Int, toX: Int, toY: Int) {
        if (locked || stopped || loadingEdit) return
        val first = rowAt(y)
        val last = rowAt(toY)
        val values = (if (last >= first) first..last else first downTo last).map { i ->
            val row = page.rows[i]
            if (!row.editable) return invalidRow()
            fun at(px: Int) = row.atColumn(metrics.columnAt(row, px - gutter + horizontal), file.charset)
            Span(at(x), at(toX))
        }
        setCursors(values, false)
        columnMode = secondary.isNotEmpty()
    }

    fun toggleCursor(x: Int, y: Int) {
        if (locked || stopped || loadingEdit) return
        val row = page.rows[rowAt(y)]
        if (!row.editable) return invalidRow()
        val at = row.atColumn(metrics.columnAt(row, x - gutter + horizontal), file.charset)
        val old = selections
        val keep = old.filterNot { at in it.start..it.end }
        setCursors(if (old.size == keep.size) old + Span(at, at) else keep, false)
    }

    fun addVertical(direction: Int) = enqueue {
        val old = selections
        val edge = if (direction > 0) old.maxBy { it.head } else old.minBy { it.head }
        if (!loaded(edge.head)) return@enqueue
        val i = page.index(edge.head)
        val row = page.rows[i]
        val target = page.rows.getOrNull(i + direction) ?: return@enqueue
        if (!target.editable) return@enqueue invalidRow()
        val x = metrics.xAt(row, row.column(edge.head, file.charset))
        val at = target.atColumn(metrics.columnAt(target, x), file.charset)
        setCursors(old + Span(at, at), false)
        if (i + direction !in top until top + visibleRows - 1) scroll(direction.toDouble())
    }

    private fun selectLine(row: Row) {
        secondary = emptyList()
        fun selectBounds(from: Long, to: Long) {
            // Keep the active end on the selected row, even at a fold boundary.
            mark = to
            caret = from
            upstream = false
            refresh()
            resetBlink()
        }
        if (!row.continued && (row.delimiter.isNotEmpty() || row.end == file.size)) {
            selectBounds(row.offset, row.end)
            return
        }
        val snapshot = file
        loadingEdit = true
        editingJob = scope.launch {
            try {
                val (from, to) = withContext(Dispatchers.IO) { snapshot.lineBounds(row) { ensureActive() } }
                loadingEdit = false
                if (!stopped && file === snapshot) selectBounds(from, to)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(e.message ?: "读取行失败")
            } finally {
                loadingEdit = false
                if (!stopped) drain()
            }
        }
    }

    private fun invalidRow() = report("当前行包含无效编码或二进制内容，无法在行内编辑")

    private fun resetBlink() { blinkKey++ }

    // Serialize input only while a new caret window is being read. Scroll samples
    // can be superseded. Edits, keyboard commands and save must remain ordered.
    private val commands = ArrayDeque<() -> Unit>()
    val hasPendingCommands get() = commands.isNotEmpty()
    var loadingEdit by mutableStateOf(false)
        private set
    private var editingJob: Job? = null
    var locked by mutableStateOf(false)
        private set
    private var draining = false

    fun lock(value: Boolean) {
        locked = value
        if (value) {
            halt()
        }
    }

    fun enqueue(command: () -> Unit) {
        if (locked || stopped) return
        commands.addLast(command)
        drain()
    }

    private fun drain() {
        if (draining || geometry == null) return
        draining = true
        try {
            while (geometry != null && !loadingEdit && !locked && !stopped && commands.isNotEmpty()) commands.removeFirst()()
        } finally { draining = false }
    }

    fun loaded(at: Long) = at >= page.rows.first().offset &&
        (at < page.rows.last().end || page.rows.last().end == file.size && at <= file.size)

    private fun readCaret(
        at: Long, collapsed: FoldState = foldState, motion: FoldMotion? = null,
        keepViewport: Boolean = false, revision: Revision? = null, edit: TextEdit? = null,
        mirror: Boolean = false, onCommit: (() -> Unit)? = null, resume: (() -> Unit)? = null
    ) {
        val headers = if (edit != null && edit.from >= offset) sticky().takeWhile { it.header < edit.from } else emptyList()
        halt()
        val oldOffset = if (mirror) at else offset
        val fraction = position - top
        val snapshot = revision?.file ?: file
        val oldSource = sourcePage
        loadingEdit = true
        editingJob = scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { snapshot.visiblePage(at, collapsed.visible) }
                val first = loaded.rows.first().offset
                val source = if (loaded.firstLine == null && first == oldSource.rows.first().offset &&
                    (edit == null || first <= edit.from) && firstLine != null) loaded.copy(firstLine = firstLine) else loaded
                val paint = if (edit != null && featuresReady) {
                    val oldGuides = bracketGuides
                    val arrows = foldTree?.blocks?.subMap(oldSource.rows.first().offset, oldSource.rows.last().end)?.keys
                        ?: pendingPaint?.arrows.orEmpty()
                    withContext(Dispatchers.Default) {
                        val shifted = arrows.mapNotNullTo(HashSet<Long>()) { header ->
                            val pos = edit.map(header) ?: header.takeIf { it == edit.from }
                            if (pos == null || pos < source.rows.first().offset || pos >= source.rows.last().end) null
                            else source.rows[source.index(pos)].offset
                        }
                        Annotations(oldGuides?.shifted(oldSource, edit), shifted, headers)
                    }
                } else null
                val word = if (!mirror && revision != null && revision.caret == revision.mark && featuresReady &&
                    Appearance.current.occurrences) withContext(Dispatchers.Default) {
                    prepareEditedWord(source, at, snapshot.charset)
                } else null
                val fresh = project(source, snapshot)
                if (stopped) return@launch
                val i = fresh.index(oldOffset)
                // Publish the file, caret, annotations and rows together, with
                // no suspension between writes. The old frame stays coherent.
                if (revision != null) {
                    onCommit?.invoke()
                    editedWord = word
                    lastEdit = edit
                    file = snapshot
                    upstream = false
                    caret = revision.caret
                    mark = revision.mark
                    secondary = revision.others
                    columnMode = revision.column
                    desiredX = null
                    pendingPaint = paint
                    editingHeaders = paint?.headers.orEmpty()
                }
                foldState = collapsed
                showPage(source, fresh)
                position = if (oldOffset in fresh.rows.first().offset..fresh.rows.last().end) i + fraction
                    else max(0.0, fresh.index(at) - visibleRows / 2.0)
                loadingEdit = false
                if (keepViewport) {
                    refresh()
                    resetBlink()
                } else reveal()
                if (motion != null && motion.block.header >= motion.before.page.rows[motion.before.top].offset &&
                    motion.before.page.index(motion.block.header) - motion.before.top <= visibleRows) {
                    foldMotion = motion
                }
                if (mirror) pendingMirror = null else if (revision != null) changed(file !== original)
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
        if (geometry == null) { commands.addFirst { reveal() }; return }
        val index = caretIndex
        val rows = max(1.0, height.toDouble() / heightOfRow)
        val margin = min((rows - 1) / 2, Appearance.current.scrollMargin.toIntOrNull()?.coerceIn(0, 999)?.toDouble() ?: 0.0)
        position = position.coerceIn(index + 1 - rows + margin, index - margin)
        val row = page.rows[index]
        val x = metrics.xAt(row, row.column(caret, file.charset))
        val width = max(1, this.width - gutter - 12)
        val left = horizontal.coerceIn(max(0, x - width), x)
        horizontal = if (wrapping == null) left else 0
        refresh()
        resetBlink()
    }

    internal fun move(to: Long, extend: Boolean, show: Boolean = true, atEnd: Boolean = false) {
        halt()
        columnMode = false
        secondary = emptyList()
        upstream = atEnd
        caret = to
        if (!extend) mark = to
        if (folds.hiding(to) != null) {
            readCaret(to, FoldState(foldState.all.filterNot { to in it.body until it.end }))
        } else if (!loaded(to)) readCaret(to)
        else if (show) reveal() else {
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

    internal fun atCaret(action: (Row, Int) -> Unit) {
        val index = page.index(caret)
        val row = page.rows[index]
        if (!loaded(caret) || sourcePage.index(caret) != sourcePage.anchor && (index < visibleRows && page.rows.first().offset > file.bom ||
            index + visibleRows >= page.rows.size && page.rows.last().end < file.size)) {
            readCaret(caret) { atCaret(action) }
        } else if (row.editable) action(row, index) else invalidRow()
    }

    private fun adjacent(row: Row, i: Int, backwards: Boolean, word: Boolean = false): Long {
        val logical = sourcePage.rows[sourcePage.index(caret)]
        val col = row.column(caret, file.charset)
        if (backwards && col == 0 && caret == logical.offset) {
            val prev = page.rows.getOrNull(i - 1) ?: return caret
            if (!prev.editable) { invalidRow(); return caret }
            val end = if (!row.continued || prev.text.isEmpty()) prev.text.length
                else prev.text.adjacentBoundary(prev.text.length, true, word)
            return prev.atColumn(end, file.charset)
        }
        if (!backwards && col == row.text.length) return row.end
        val at = logical.column(caret, file.charset)
        return logical.atColumn(logical.text.adjacentBoundary(at, backwards, word), file.charset)
    }

    internal fun navigate(key: Key, extend: Boolean, ctrl: Boolean, steps: Int = 1) = enqueue {
        if (secondary.isNotEmpty() && !(ctrl && (key == Key.MoveHome || key == Key.MoveEnd)))
            return@enqueue navigateMany(key, extend, ctrl, metrics, page, visibleRows)
        if (ctrl && (key == Key.MoveHome || key == Key.MoveEnd)) {
            desiredX = null
            move(if (key == Key.MoveHome) file.bom.toLong() else file.size, extend)
            return@enqueue
        }
        atCaret { current, index ->
            val i = caretIndex
            val row = page.rows[i]
            val to = when (key) {
                Key.MoveHome -> {
                    val indent = row.text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                    val first = row.atColumn(indent, file.charset)
                    if (caret == first) row.offset else first
                }
                Key.MoveEnd -> row.atColumn(row.text.length, file.charset)
                Key.DirectionLeft -> if (!extend && start < end) start else adjacent(current, index, true, ctrl)
                Key.DirectionRight -> if (!extend && start < end) end else {
                    val next = adjacent(current, index, false, ctrl)
                    folds.atBody(next)?.end ?: next
                }
                else -> {
                    val dx = desiredX ?: metrics.xAt(row, row.column(caret, file.charset))
                    desiredX = dx
                    val lines = when (key) {
                        Key.DirectionUp -> -steps
                        Key.DirectionDown -> steps
                        Key.PageUp -> 1 - visibleRows
                        else -> visibleRows - 1
                    }
                    val target = page.rows[(i + lines).coerceIn(page.rows.indices)]
                    if (!target.editable) return@atCaret invalidRow()
                    val column = metrics.columnAt(target, dx)
                    move(target.atColumn(column, file.charset), extend, atEnd = column == target.text.length)
                    return@atCaret
                }
            }
            desiredX = null
            move(to, extend, atEnd = key == Key.MoveEnd)
        }
    }

    private data class Revision(val file: TextFile, val caret: Long, val mark: Long, val collapsed: FoldState, val others: List<Span>, val column: Boolean)
    private fun state() = Revision(file, caret, mark, foldState, secondary, columnMode)
    private class History(val revision: Revision, val edit: TextEdit)
    private var undoStack = ArrayDeque<History>()
    private var redoStack = ArrayDeque<History>()

    // Views share immutable file revisions and history, never geometry or scrolling jobs.
    fun forkView(): DocumentState {
        val view = DocumentState(scope, original, sourcePage, report, changed, caret, originalEol)
        view.file = file
        view.caret = caret
        view.mark = mark
        view.foldState = foldState
        view.undoStack = undoStack
        view.redoStack = redoStack
        view.languageOverride = languageOverride
        view.copyOptions(this)
        view.position = sourcePage.index(offset).toDouble()
        return view
    }

    fun restoreView(old: DocumentState, sameOffsets: Boolean) {
        if (sameOffsets) {
            caret = old.caret
            mark = old.mark
            secondary = old.secondary
            horizontal = old.horizontal
        }
        seek(old.offset.coerceAtMost(file.size))
    }

    fun copyOptions(source: DocumentState) {
        eol = source.eol
        outputEncoding = source.outputEncoding
        indentUnit = source.indentUnit
        readOnly = source.readOnly
        if (languageOverride != source.languageOverride) setLanguage(source.languageOverride)
    }

    private var pendingMirror: Revision? = null
    private var mirrorTop = 0L

    // Coalesce rapid edits without making the input view wait for other pages.
    fun mirror(source: DocumentState) {
        val edit = source.lastEdit ?: return
        val before = pendingMirror ?: state()
        fun mapped(at: Long) = (edit.map(at) ?: edit.from).coerceIn(source.file.bom.toLong(), source.file.size)
        mirrorTop = mapped(if (pendingMirror == null) offset else mirrorTop)
        val folds = before.collapsed.all.mapNotNull {
            when {
                it.end < edit.from -> it
                it.header > edit.to -> it.copy(header = mapped(it.header), body = mapped(it.body), end = mapped(it.end))
                else -> null
            }
        }
        val next = Revision(source.file, mapped(before.caret), mapped(before.mark), FoldState(folds), emptyList(), false)
        pendingMirror = next
        editingJob?.cancel()
        readCaret(mirrorTop, next.collapsed, keepViewport = true, revision = next, mirror = true)
    }

    private fun restore(from: ArrayDeque<History>, to: ArrayDeque<History>) {
        if (readOnly) return report("当前标签为只读，点击状态栏的锁即可解除")
        val entry = from.lastOrNull() ?: return
        val revision = entry.revision
        readCaret(revision.caret, revision.collapsed, revision = revision, edit = entry.edit, onCommit = {
            from.removeLast()
            to.addLast(History(state(), entry.edit.inverse()))
        })
    }

    fun undo() = enqueue { restore(undoStack, redoStack) }
    fun redo() = enqueue { restore(redoStack, undoStack) }

    internal fun replace(from: Long, to: Long, value: String, cursor: Long? = null, anchor: Long? = null) {
        if (from == to && value.isEmpty()) return
        val updated = try {
            file.replace(from, to, value)
        } catch (_: java.nio.charset.CharacterCodingException) {
            report("无法使用当前编码写入这些字符")
            return
        }
        val after = to + (updated.size - file.size)
        commit(updated, cursor ?: after, anchor ?: cursor ?: after, from, to)
    }

    internal fun surround(open: Char, close: Char) {
        val updated = try {
            file.replace(end, end, close.toString()).replace(start, start, open.toString())
        } catch (_: java.nio.charset.CharacterCodingException) {
            return report("无法使用当前编码写入这些字符")
        }
        val shift = open.toString().toByteArray(file.charset).size
        commit(updated, caret + shift, mark + shift, start, end)
    }

    internal fun commit(updated: TextFile, cursor: Long, anchor: Long, from: Long, to: Long, others: List<Span> = emptyList()) {
        if (readOnly) return report("当前标签为只读，点击状态栏的锁即可解除")
        val delta = updated.size - file.size
        val keep = foldState.all.mapNotNull {
            when {
                it.end < from -> it
                it.header > to -> it.copy(header = it.header + delta, body = it.body + delta, end = it.end + delta)
                else -> null
            }
        }
        val revision = Revision(updated, cursor, anchor, FoldState(keep), others, columnMode && others.isNotEmpty())
        val edit = TextEdit(from, to, delta)
        readCaret(cursor, revision.collapsed, revision = revision, edit = edit, onCommit = {
            if (undoStack.size >= 1000) undoStack.removeFirst()
            undoStack.addLast(History(state(), edit.inverse()))
            redoStack.clear()
        })
    }

    fun insert(value: String) = enqueue { insertNow(value) }

    internal fun insertNow(value: String) {
        val normalized = if ('\n' in value || '\r' in value)
            value.replace("\r\n", "\n").replace('\r', '\n').replace("\n", eol) else value
        if (secondary.isNotEmpty()) return editMany(normalized)
        if (start < end) replace(start, end, normalized)
        else atCaret { _, _ -> replace(caret, caret, normalized) }
    }

    fun erase(backwards: Boolean, word: Boolean = false) = enqueue {
        if (secondary.isNotEmpty()) return@enqueue editMany("", backwards = backwards, word = word)
        if (start < end) replace(start, end, "")
        else atCaret { row, i ->
            val col = row.column(caret, file.charset)
            val boundary = when {
                backwards && i > 0 && caret == row.offset -> folds.getOrNull(folds.binarySearchBy(caret) { it.end })
                !backwards && col == row.text.length -> folds.atBody(row.end)
                else -> null
            }
            if (boundary != null) {
                readCaret(caret, foldState.without(boundary))
                return@atCaret
            }
            if (!word && backwards) {
                val original = sourcePage.rows[sourcePage.index(caret)]
                val at = original.column(caret, file.charset)
                val before = original.text.getOrNull(at - 1)
                val after = original.text.getOrNull(at)
                if (before != null && after != null && pairEnabled(before) && (before.pairedEnd() == after ||
                        before.quoteEnd() == after && !original.text.escapedAt(at - 1))) {
                    replace(original.atColumn(at - 1, file.charset), original.atColumn(at + 1, file.charset), "")
                    return@atCaret
                }
            }
            val other = adjacent(row, i, backwards, word)
            replace(min(caret, other), max(caret, other), "")
        }
    }

    fun copySelection() = clipboard(false)
    fun cut() = clipboard(true)
    internal fun <T> readForEdit(read: suspend (TextFile) -> T, apply: (T) -> Unit) {
        val before = state()
        loadingEdit = true
        editingJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { read(before.file) }
                loadingEdit = false
                if (!stopped && state() == before) apply(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadingEdit = false
                report(e.message ?: "编辑失败")
            }
            drain()
        }
    }

    private var copiedLine: String? = null

    private fun clipboard(cut: Boolean) = enqueue {
        if (secondary.isNotEmpty()) {
            columnClipboard = null
            copiedLine = null
            return@enqueue copyMany(cut)
        }
        val whole = start == end
        val a = start
        val b = end
        readForEdit({ snapshot ->
            val (from, to) = if (whole) snapshot.boundsAt(a) else a to b
            require(to - from <= 32L * 1024 * 1024) { "所选内容超过 32 MiB，无法放入剪贴板" }
            val value = snapshot.selectedText(from, to)
            val final = whole && !value.endsWith('\n') && !value.endsWith('\r')
            val left = if (cut && final) snapshot.beforeDelimiter(from) else from
            Triple(left, to, if (final) value + eol else value)
        }) { (from, to, value) ->
            writeClipboard(value)
            columnClipboard = null
            copiedLine = if (whole) value else null
            if (cut) replace(from, to, "")
        }
    }

    fun paste() = enqueue {
        try {
            val value = readClipboard() ?: return@enqueue
            if (file.path == null && file.size == 0L && Appearance.current.detectPaste && languageId == "plaintext") {
                val sample = value.take(4096).trimStart()
                val language = when {
                    sample.startsWith("<!DOCTYPE html", true) || sample.startsWith("<html") -> "html"
                    sample.startsWith("<?xml") -> "xml"
                    sample.startsWith("{\"") || sample.startsWith("{\n") || sample.startsWith("[{") -> "json"
                    sample.startsWith("def ") || sample.startsWith("#!/usr/bin/env python") -> "python"
                    sample.startsWith("fun ") || sample.startsWith("val ") -> "kotlin"
                    sample.startsWith("public class ") -> "java"
                    sample.startsWith("#include") -> "cpp"
                    sample.startsWith("# ") -> "markdown"
                    sample.startsWith("const ") || sample.startsWith("function ") -> "javascript"
                    else -> null
                }
                if (language != null) setLanguage(language)
            }
            if (secondary.isNotEmpty()) return@enqueue editMany(value, paste = true)
            if (columnClipboard == value && loaded(start) && loaded(end) && sourcePage.index(start) == sourcePage.index(end))
                return@enqueue pasteColumn(value, metrics)
            if (start == end && copiedLine == value) {
                val at = caret
                readForEdit({ it.boundsAt(at).first }) { from ->
                    replace(from, from, value, at + value.toByteArray(file.charset).size)
                }
            } else insertNow(value)
        } catch (_: Exception) { report("无法读取剪贴板") }
    }

    fun replaceRange(from: Long, to: Long, value: String) = enqueue { replace(from, to, value) }

    private fun refresh() {
        if (stopped || locked || loadingEdit) return
        position = position.coerceIn(0.0, maxPosition)
        if (abs(position - round(position)) < 1e-7) position = round(position)
        val viewportEnd = page.rows[min(top + visibleRows - 1, page.rows.lastIndex)].end
        if (!adjusting && !dragging && !waitingForSeek) {
            val bottom = position == maxPosition && page.rows.last().end == file.size
            fraction = when {
                maxPosition == 0.0 && page.rows.first().offset == file.bom.toLong() -> 0.0
                bottom -> 1.0
                else -> ((bytePosition() - file.bom) / max(1.0, scrollSpan)).coerceIn(0.0, 1.0)
            }
            extent = if (maxPosition == 0.0 && page.rows.last().end == file.size && page.rows.first().offset == file.bom.toLong())
                1.0 else ((viewportEnd - offset).toDouble() / max(1L, file.size - file.bom)).coerceIn(0.0, 0.99)
        }
        maxHorizontal = if (wrapping != null) 0 else max(horizontal, max(page.widthUnits, geometry?.tableWidth ?: 0) * cellWidth + gutter + 18 - width)
    }

    private fun bytePosition(at: Double = position): Double {
        val index = at.toInt().coerceIn(page.rows.indices)
        val row = page.rows[index]
        return row.offset + (at - index) * (row.end - row.offset)
    }

    // When both endpoints are known, the thumb travels only as far as the
    // last viewport's top edge. Otherwise seek by bytes without scanning to EOF.
    private val scrollSpan get() = if (page.rows.first().offset == file.bom.toLong() &&
        page.rows.last().end == file.size) bytePosition(maxPosition) - file.bom
        else (file.size - file.bom).toDouble()

    private fun animate(duration: Double) {
        timeLeft = duration
        animating = true
    }

    private fun halt() {
        jump = null
        pinnedPath = null
        finishFold()
        adjusting = false
        animating = false
        distance = 0.0
        dragging = false
        waitingForSeek = false
        pending = null
        generation++
    }

    fun scroll(lines: Double) {
        finishFold()
        if (lines == 0.0 || stopped) return
        if (jump != null) halt()
        pinnedPath = null
        editingHeaders = emptyList()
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

    // A fully loaded short document can use visual rows directly, including
    // the fraction of a row at the bottom of a non-integral viewport.
    fun dragOverviewRows(to: Double) {
        if (stopped || locked || loadingEdit) return
        halt()
        editingHeaders = emptyList()
        position = maxPosition * to.coerceIn(0.0, 1.0)
        refresh()
    }

    private var dragSpan = 0.0

    fun drag(to: Double, held: Boolean) {
        if (stopped || locked || loadingEdit) return
        adjusting = held
        fraction = to.coerceIn(0.0, 1.0)
        // Keep the same byte range even if a transient page includes both ends.
        if (!dragging) dragSpan = scrollSpan
        val dest = file.bom + (fraction * dragSpan).roundToLong()
        if (!dragging) {
            editingHeaders = emptyList()
            halt()
            adjusting = held
            dragging = true
            dragPosition = bytePosition()
            lastSample = -1
        }
        if ((dest - dragPosition) * (dragTarget - dragPosition) < 0) {
            generation++
            pending = null
        }
        dragTarget = dest
        animate(if (adjusting) 60.0 else 42.0)
    }

    fun tick(frameMillis: Double) {
        if (stopped || waitingForSeek || !animating) return
        val dt = frameMillis.coerceIn(0.1, 32.0)
        val remaining = max(0.0, timeLeft - dt)
        val t = if (timeLeft > 0) remaining / timeLeft else 0.0
        val step = 1.0 - t * t
        timeLeft = remaining
        jump?.let { target ->
            if (t == 0.0) {
                position = target.destination
                pinnedPath = target.path.take(min(target.parents, caretIndex - top))
                jump = null
                animating = false
            } else {
                position += (target.destination - position) * step
            }
            refresh()
            return
        }
        if (dragging) {
            dragPosition += (dragTarget - dragPosition) * step
            val sample = if (t == 0.0) dragTarget else dragPosition.roundToLong()
            if (t == 0.0) animating = false
            if (t == 0.0 && !adjusting) {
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
            animating = false
        } else if (edge) {
            // Preserve unconsumed input while waiting for the neighbouring rows.
            timeLeft = max(timeLeft, 65.0)
        }
        refresh()
        val available = if (direction > 0) maxPosition - position else position
        if (more && available < (maxPosition / 3).coerceIn(1.0, 96.0) && job?.isActive != true) {
            request(Request(offset, Kind.PREFETCH, generation))
        }
    }

    fun seek(pos: Long) {
        if (stopped) return
        halt()
        editingHeaders = emptyList()
        goTo(pos, Kind.SEEK)
    }

    private enum class Kind { PREFETCH, DRAG, SEEK, STICKY }
    private data class Request(val offset: Long, val kind: Kind, val generation: Long)

    private fun goTo(pos: Long, kind: Kind) {
        val dest = folds.hiding(pos)?.header ?: pos.coerceIn(file.bom.toLong(), file.size)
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
                val collapsed = folds
                val source = try {
                    withContext(Dispatchers.IO) {
                        val dragRows = if (read.kind == Kind.DRAG) max(48, count + 8) else null
                        snapshot.visiblePage(read.offset, collapsed, dragRows)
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
                val result = project(source, snapshot)
                if (read.generation != generation || stopped) continue
                if (read.kind == Kind.STICKY) {
                    val target = jump ?: continue
                    val previous = offset
                    val fraction = position - top
                    showPage(source, result)
                    val anchor = result.index(previous)
                    position = if (result.rows[anchor].offset == previous) anchor + fraction else maxPosition
                    animateJump(target)
                } else if (read.kind == Kind.PREFETCH) {
                    val old = offset
                    val i = result.index(old)
                    if (result.rows[i].offset == old &&
                        (i + visibleRows + 1 < result.rows.size || result.rows.last().end == file.size)) {
                        position = i + (position - top)
                        showPage(source, result)
                        refresh()
                    }
                } else {
                    waitingForSeek = false
                    showPage(source, result)
                    locate(page.index(read.offset), read.offset)
                }
            }
        }
    }

    fun stop() {
        stopped = true
        halt()
        commands.clear()
        numbering?.cancel()
        reflow?.cancel()
        analysis?.cancel()
        foldJob?.cancel()
        editingJob?.cancel()
        job?.cancel()
    }
}
