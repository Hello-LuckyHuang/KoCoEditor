package com.helloluckyhuang.mytextediter.editor

import com.helloluckyhuang.mytextediter.editor.analysis.*
import com.helloluckyhuang.mytextediter.text.*
import kotlin.test.*
import java.nio.file.Files
import com.helloluckyhuang.mytextediter.language.lsp.LanguageSnapshot
import org.eclipse.lsp4j.FoldingRange
import kotlinx.coroutines.*

class FoldingTest {
    private fun file(text: String) = TextFile.empty().replace(0, 0, text)
    private fun scan(data: TextFile, lang: String) =
        CodeStructure.scan(data, data.editorPage(data.bom.toLong()), true, emptyList(), lang) {}
    private fun ranges(lang: String, text: String): List<Block> = scan(file(text), lang).blocks.values.toList()

    @Test fun nestedJsonAndEscapedStrings() {
        val data = file("{\r\n  \"中文\": [\r\n    {\r\n      \"x\": \"]\\\"[\"\r\n    }\r\n  ]\r\n}")
        val tree = scan(data, "json")
        val blocks = tree.blocks.values.toList()
        assertEquals(listOf(5, 3, 1), blocks.map { it.hidden })
        assertEquals(listOf(1, 2, 3), blocks.map(tree::level))
        assertEquals(listOf("{", "  \"中文\": [", "  ]", "}"), data.visiblePage(0, listOf(blocks[1])).rows.map { it.text })
        assertEquals(listOf("{", "}"), data.visiblePage(blocks[2].body, listOf(blocks[0])).rows.map { it.text })
    }

    @Test fun bracketKindsAndFalsePositives() {
        assertEquals(listOf(3, 1), ranges("kotlin", "call(\n  listOf(\n    1\n  )\n)").map { it.hidden })
        assertEquals(1, ranges("java", "Map<\n String, Integer\n> data;").size)
        assertTrue(ranges("java", "if (a < b)\n    c++;\nif (d > e) return;").isEmpty())
        assertTrue(ranges("javascript", "const a = '[';\n// [\nlet x = 0;\n// ]\n']'").isEmpty())
        assertTrue(ranges("json", "[\n]").isEmpty())
    }

    @Test fun nestedHtmlAndEmbeddedScript() {
        val html = "<DIV>\n<img src='a>b'>\n<div>\n<br>\n</DIV>\n<script>\nconst xs = [\n1 < 2,\n];\n</script>\n</div>"
        assertEquals(listOf(9,1,3,1), ranges("html", html).map { it.hidden })
        assertEquals(listOf(1), ranges("html", "<div>\n<p>don't</p>\n</div>").map { it.hidden })
        assertEquals(listOf(3,1), ranges("html", "<ul>\n<li>1\n<li>2\n<hr>\n</ul>").map { it.hidden })
    }

    @Test fun markupCommentsAttributesAndXml() {
        val xml = "<a:b>\n<!--\n</a:b>\n-->\n<foo\n name=\"a > b\"\n/>\n<![CDATA[\n</a:b>\n]]>\n</a:b>"
        val blocks = ranges("xml", xml)
        assertEquals(listOf(9,2,1,2), blocks.map { it.hidden })
        assertEquals(FoldKind.Comment, blocks[1].kind)
        assertTrue(ranges("xml", "<Tag>\ntext\n</tag>").isEmpty())
        assertEquals(1, ranges("javascriptreact", "<>\n  <Icon />\n</>").size)
        assertEquals(1, ranges("typescriptreact", "<Widget>\n  <Icon />\n</Widget>").size)
    }

    @Test fun regionsCommentsImportsAndStrings() {
        val text = "import a\nimport b\n// #region test\n/* x\n [\n */\n// a\n// b\n// #endregion"
        assertEquals(listOf(FoldKind.Imports, FoldKind.Region, FoldKind.Comment, FoldKind.Comment),
            ranges("kotlin", text).map { it.kind })
        assertEquals(listOf(FoldKind.StringLiteral), ranges("python", "x = '''\n[\n'''").map { it.kind })
    }

    @Test fun indentationAndSections() {
        assertEquals(listOf(2,1), ranges("python", "def test():\n    if ok:\n        pass\n\nnext()").map { it.hidden })
        assertEquals(listOf(2,1), ranges("yaml", "root:\n  values:\n    - hi\nend: 0").map { it.hidden })
        assertEquals(listOf(5,1,1,1), ranges("markdown", "# A\n~~~\n# ignored\n~~~\n## B\ntext\n# C\nend").map { it.hidden })
        assertEquals(listOf(1,1), ranges("toml", "[a]\nx=1\n[b]\nx=2").map { it.hidden })
        assertEquals(1, ranges("sql", "BEGIN\nselect 1;\nEND;").size)
        assertEquals(1, ranges("lua", "function f()\n return 1\nend").size)
        assertEquals(1, ranges("shellscript", "if true; then\necho ok\nfi").size)
    }

    @Test fun utf16AndCrLfAtChunkBoundary() {
        val path = Files.createTempFile("fold", ".xml")
        try {
            val text = "<root>\r\n  中文\r\n</root>"
            Files.write(path, byteArrayOf(-1, -2) + text.toByteArray(Charsets.UTF_16LE))
            val data = TextFile.open(path)
            val fold = scan(data, "xml").blocks.values.single()
            assertEquals(2L, fold.header)
            assertEquals("  中文\r\n", data.selectedText(fold.body, fold.end))
        } finally { Files.deleteIfExists(path) }
        val data = file("x".repeat(131071) + "\r\n[\r\n1\r\n]")
        assertEquals(131073L, scan(data, "json").blocks.firstKey())
    }

    @Test fun crossPageAndDenseRanges() {
        val data = file("[\n" + "  1,\n".repeat(2000) + "]")
        val outer = scan(data, "json").blocks.values.single()
        assertEquals(2000, outer.hidden)
        assertEquals(listOf("[", "]"), data.visiblePage(0, listOf(outer)).rows.map { it.text })
        val dense = file("[\n1\n]\n".repeat(1200))
        val folds = scan(dense, "json").blocks.values.toList()
        val page = dense.visiblePage(folds[700].header, folds)
        assertEquals(folds[700].header, page.rows[page.anchor].offset)
        assertFalse(page.rows.any { it.text == "1" })
    }

    @Test fun serverRangesSupplementLocalFolds() {
        val data = file("函数\r\n  body\r\nend\r\n[\r\n  1\r\n]\r\n")
        val snap = LanguageSnapshot(data)
        val local = scan(data, "javascript")
        val merged = local.supplemented(listOf(FoldingRange(0, 1), FoldingRange(3, 5)).mapNotNull(snap::fold))
        assertEquals(1, local.blocks.size)
        assertEquals(2, merged.blocks.size)
        val first = merged.blocks.firstEntry().value
        assertEquals("  body\r\n", data.selectedText(first.body, first.end))
        assertEquals(1, merged.blocks.lastEntry().value.hidden)
        assertNull(snap.fold(FoldingRange(0, 50)))
        assertNull(snap.fold(FoldingRange(2, 1)))
    }

    @Test fun nestedCommandsPreserveChildState() = runBlocking {
        val data = file("[\n  {\n    \"k\": 1\n  }\n]")
        val doc = DocumentState(this, data, data.page(0), { fail(it) }, {})
        suspend fun waitFor(ready: () -> Boolean) = withTimeout(5000) {
            while (doc.loadingEdit || !ready()) delay(5)
        }
        try {
            doc.resize(800, 400, 32, 16, 8, object : LineMetrics {
                override fun xAt(row: Row, column: Int) = column * 8
                override fun columnAt(row: Row, x: Int) = x / 8
            })
            doc.setLanguage("json")
            doc.enableFeatures()
            waitFor { doc.indexedScopes.size == 2 }
            doc.foldRanges(level = 2)
            waitFor { doc.folds.singleOrNull()?.header == 2L }
            doc.toggleFold(0L)
            waitFor { doc.folds.singleOrNull()?.header == 0L }
            doc.toggleFold(0L)
            waitFor { doc.folds.singleOrNull()?.header == 2L }
            doc.foldRanges()
            waitFor { doc.folds.singleOrNull()?.header == 0L }
            doc.foldRanges(recursive = true, expand = true)
            waitFor { doc.folds.isEmpty() }
            assertEquals(5, doc.page.rows.size)
            val stop = doc.page.rows[3].offset
            doc.select(0, stop)
            doc.foldSelection()
            waitFor { doc.folds.isNotEmpty() }
            assertEquals(stop, doc.folds.single().end)
            assertEquals(2, doc.folds.single().hidden)
            doc.unfold()
            waitFor { doc.folds.isEmpty() }
            assertEquals(5, doc.page.rows.size)
        } finally { doc.stop() }
    }

    @Test fun largeFileKeepsOuterBlockAfterTokenBudget() {
        val data = file("[\n" + "  [1,2],\n".repeat(240000) + "]")
        assertTrue(data.size > FULL_ANALYSIS_LIMIT)
        val tree = scan(data, "json")
        assertTrue(tree.guides.tokens.isEmpty())
        val block = tree.blocks.values.single()
        assertEquals(240000, block.hidden)
        assertEquals(listOf("[", "]"), data.visiblePage(data.size / 2, listOf(block)).rows.map { it.text })
    }

    @Test fun multilineTokensDoNotCreateFakeFolds() {
        assertEquals(listOf(FoldKind.StringLiteral), ranges("javascript", "const s = `\n[\ntext\n]\n`;").map { it.kind })
        assertEquals(listOf(FoldKind.Comment), ranges("powershell", "<#\n[\ntext\n]\n#>").map { it.kind })
        assertEquals(listOf(FoldKind.Comment), ranges("lua", "--[[\n[\ntext\n]\n]]").map { it.kind })
        assertEquals(listOf(3, 2), ranges("python", "if x == '#': # comment\n    '''\n    text\n    '''\nnext()").map { it.hidden })
    }
}
