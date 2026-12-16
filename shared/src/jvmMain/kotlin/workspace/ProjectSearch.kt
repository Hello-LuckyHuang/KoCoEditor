package com.helloluckyhuang.mytextediter.workspace

import com.helloluckyhuang.mytextediter.editor.Span
import com.helloluckyhuang.mytextediter.search.*
import com.helloluckyhuang.mytextediter.text.TextFile
import java.nio.file.*
import java.util.regex.Pattern
import kotlin.io.path.name
import kotlinx.coroutines.*

internal data class Query(val text: String, val options: SearchOptions, val include: String, val exclude: String,
                          val ignore: Boolean, val quick: Boolean)
internal data class ResultRow(val path: Path, val snippet: String = "", val range: Span? = null,
                             val highlight: IntRange = IntRange.EMPTY, val score: Int = 0)
internal data class MatchedFile(val file: TextFile, val count: Int, val delimiter: String)
internal data class Results(val rows: List<ResultRow>, val files: List<MatchedFile>, val visited: Int, val skipped: Int,
                            val truncated: Boolean = false)

internal class Rule(val base: Path, source: String) {
    val negated = source.startsWith('!')
    private val folder = source.endsWith('/')
    private val pattern = source.removePrefix("!").trimEnd('/')
    private val simple = '/' !in pattern
    private val matcher = base.fileSystem.getPathMatcher("glob:" + pattern.removePrefix("/").removePrefix("**/"))
    fun matches(path: Path, directory: Boolean): Boolean {
        if (folder && !directory) return false
        if (simple) return matcher.matches(path.fileName)
        val relative = base.relativize(path)
        if (matcher.matches(relative)) return true
        return pattern.startsWith("**/") && (1 until relative.nameCount).any { matcher.matches(relative.subpath(it,relative.nameCount)) }
    }
}

internal fun fuzzy(path: String, term: String): Int? {
    var pos = 0
    var cost = 0
    for (c in term) {
        val next = path.indexOf(c, pos, ignoreCase = true)
        if (next < 0) return null
        cost += (next - pos) * if (pos == 0) 1 else 4
        pos = next + 1
    }
    return cost + path.length
}

internal suspend fun searchProject(root: Path, q: Query, progress: suspend (Int) -> Unit): Results {
    if (q.options.regex && !q.quick) Pattern.compile(q.text)
    val rows = ArrayList<ResultRow>()
    val matches = ArrayList<MatchedFile>()
    var visited = 0
    var skipped = 0
    var truncated = false
    var lastUpdate = System.nanoTime()
    fun rules(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { Rule(root,it) }
    val includes = rules(q.include)
    val excludes = rules(q.exclude)
    val pending = ArrayDeque<Pair<Path,List<Rule>>>()
    pending.add(root to emptyList())
    while (pending.isNotEmpty()) {
        val (dir, inherited) = pending.removeLast()
        currentCoroutineContext().ensureActive()
        if (runCatching { dir.toRealPath() }.getOrNull() != dir) { skipped++; continue }
        val ignore = dir.resolve(".gitignore")
        val local = if (q.ignore && Files.isRegularFile(ignore,LinkOption.NOFOLLOW_LINKS)) runCatching {
            if (Files.size(ignore) > 512 * 1024) emptyList() else Files.readAllLines(ignore).mapNotNull {
                val rule = it.trim()
                if (rule.isEmpty() || rule.startsWith('#')) null else runCatching { Rule(dir, rule) }.getOrNull()
            }
        }.getOrDefault(emptyList()) else emptyList()
        val ignored = inherited + local
        try {
            Files.newDirectoryStream(dir).use { stream ->
                for (path in stream) {
                    currentCoroutineContext().ensureActive()
                    if (path.name == ".git" || Files.isSymbolicLink(path)) continue
                    val folder = Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)
                    if (ignored.lastOrNull { it.matches(path,folder) }?.negated == false || excludes.lastOrNull { it.matches(path,folder) }?.negated == false) continue
                    if (folder) { pending.add(path to ignored); continue }
                    if (includes.isNotEmpty() && includes.none { it.matches(path,false) }) continue
                    visited++
                    if (System.nanoTime() - lastUpdate > 120_000_000L) {
                        progress(visited)
                        lastUpdate = System.nanoTime()
                    }
                    if (q.quick) {
                        val score = fuzzy(root.relativize(path).toString(), q.text) ?: continue
                        rows.add(ResultRow(path, score = score))
                        if (rows.size > 800) {
                            rows.sortBy { it.score }
                            rows.subList(400,rows.size).clear()
                            truncated = true
                        }
                        continue
                    }
                    try {
                        if (Files.size(path) > 8L * 1024 * 1024) { skipped++; continue }
                        val file = TextFile.open(path)
                        if (file.path != path || !path.startsWith(root)) { skipped++; continue }
                        val result = file.scan(q.text, q.options, SearchAction.SelectAll, Span(0,0), false, "", "\n", 200)
                        if (result.count == 0) continue
                        val text = file.selectedText(file.bom.toLong(), file.size)
                        val eol = Regex("\\r\\n?|\\n").find(text)?.value ?: "\r\n"
                        matches.add(MatchedFile(file, result.count, eol))
                        if (result.count > result.spans.size) truncated = true
                        var offset = file.bom.toLong()
                        var index = 0
                        var line = 1
                        var start = 0
                        for (span in result.spans) {
                            // Advance once through the buffer. No per-match disk reads.
                            while (offset < span.start && index < text.length) {
                                val ch = text[index]
                                val n = if (ch.isHighSurrogate()) 2 else 1
                                offset += if (file.bom == 2) 2*n else if (ch.code < 128) 1 else text.substring(index,index+n).toByteArray(file.charset).size
                                index += n
                                if (ch == '\n' || ch == '\r' && text.getOrNull(index) != '\n') { line++; start = index }
                            }
                            val left = maxOf(start,index-54)
                            val right = minOf(text.length,index+110)
                            val preview = text.substring(left,right).takeWhile { it != '\r' && it != '\n' }.replace('\t',' ')
                            val label = "$line  $preview"
                            val a = label.length - preview.length + index - left
                            val size = if (span.end - span.start < 1024) text.substring(index,right).toByteArray(file.charset)
                                .let { String(it,0,minOf(it.size.toLong(),span.end-span.start).toInt(),file.charset).length } else 110
                            rows.add(ResultRow(path,label,span,a until minOf(label.length,a+size)))
                        }
                        if (rows.size >= 3000) return Results(rows,matches,visited,skipped,true)
                    } catch (e: CancellationException) { throw e }
                    catch (_: StackOverflowError) { skipped++ }
                    catch (_: Exception) { skipped++ }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: java.io.IOException) { skipped++ }
    }
    if (q.quick) rows.sortBy { it.score }
    return Results(if (q.quick) rows.take(400) else rows,matches,visited,skipped,truncated || q.quick && rows.size > 400)
}

internal suspend fun replaceProject(files: List<MatchedFile>, q: Query, value: String): Pair<Int,Int> {
    var saved = 0
    for ((file, count, delimiter) in files) {
        currentCoroutineContext().ensureActive()
        try {
            val path = checkNotNull(file.path)
            if (Files.isSymbolicLink(path) || path.toRealPath() != path || !file.unchanged()) continue
            val result = file.scan(q.text, q.options, SearchAction.ReplaceAll, Span(0,0),false,value,delimiter)
            if (result.count != count || result.replacement == null) continue
            val updated = file.replace(file.bom.toLong(), file.size, result.replacement)
            currentCoroutineContext().ensureActive()
            if (file.unchanged()) { updated.save(path); saved++ }
        } catch (e: CancellationException) { throw e }
        catch (_: StackOverflowError) { continue }
        catch (_: Exception) { continue }
    }
    return saved to files.size - saved
}
