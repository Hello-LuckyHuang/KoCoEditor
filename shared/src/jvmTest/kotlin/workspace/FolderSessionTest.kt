package com.helloluckyhuang.mytextediter.workspace

import java.nio.file.Files
import java.util.Properties
import kotlin.test.*

class FolderSessionTest {
    @Test fun unrelatedWindowKeepsFolderButExplicitCloseClearsIt() {
        val root = Files.createTempDirectory("项目 目录").toRealPath()
        val file = root.resolve("workspace.properties")
        fun read() = Properties().apply { Files.newInputStream(file).use { load(it) } }
        try {
            writeSession(file, Properties().apply {
                setProperty("root", root.toString())
                setProperty("width", "310")
                setProperty("dir0", root.resolve("src").toString())
            }, preserveFolder = false)
            assertEquals(root, read().savedFolder())
            writeSession(file, Properties().apply {
                setProperty("root", "")
                setProperty("count", "1")
                setProperty("file0", "README.md")
            }, preserveFolder = true)
            val saved = read()
            assertEquals(root, saved.savedFolder())
            assertEquals("310", saved.getProperty("width"))
            assertEquals(root.resolve("src").toString(), saved.getProperty("dir0"))
            assertEquals("README.md", saved.getProperty("file0"))
            writeSession(file, Properties().apply { setProperty("root", "") }, preserveFolder = false)
            assertNull(read().savedFolder())
            assertNull(read().getProperty("dir0"))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(root)
        }
    }
}
