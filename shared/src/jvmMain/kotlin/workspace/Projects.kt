package com.helloluckyhuang.mytextediter.workspace

import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.atomicWrite
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.*
import java.util.Properties
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// No disk lookup on cold start. Merge updates from independent Explorer launches.
internal val ProjectHistory = History("recent-projects")
internal val FileHistory = History("recent-files")

internal class History(private val name: String) {
    private val mutex = Mutex()
    private val file = sessionFile.resolveSibling("$name.txt")

    private fun read(): List<Path> {
        if (Files.exists(file)) return Files.readAllLines(file).mapNotNull { line ->
            runCatching { Path.of(line).takeIf { it.isAbsolute } }.getOrNull()
        }.distinct().take(30)
        if (name != "recent-projects" || !Files.exists(sessionFile)) return emptyList()
        val session = Properties()
        Files.newInputStream(sessionFile).use { session.load(it) }
        return listOfNotNull(session.getProperty("root")?.takeIf { it.isNotBlank() }?.let { Path.of(it) })
    }

    suspend fun recent() = mutex.withLock { withContext(Dispatchers.IO) { read() } }

    suspend fun record(path: Path, remove: Boolean = false): List<Path> = mutex.withLock {
        withContext(Dispatchers.IO) {
            Files.createDirectories(file.parent)
            FileChannel.open(file.resolveSibling("$name.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    val paths = read().filterNot { it == path }
                    val next = if (remove) paths else (listOf(path) + paths).take(30)
                    atomicWrite(file) { output ->
                        val bytes = ByteBuffer.wrap(next.joinToString("\n").toByteArray())
                        while (bytes.hasRemaining()) output.write(bytes)
                    }
                    next
                }
            }
        }
    }
}

internal suspend fun createProject(parent: String, name: String, repository: String?): Path = withContext(Dispatchers.IO) {
    val base = Path.of(parent)
    require(base.isAbsolute && Files.isDirectory(base)) { "请选择有效的父目录" }
    require(name.isNotBlank() && name != "." && name != ".." && name.none { it in "/\\:" }) { "请输入有效的项目名称" }
    val target = base.resolve(name).normalize()
    require(Files.notExists(target)) { "目标已存在或不可访问，请换一个名称" }
    if (repository == null) {
        Files.createDirectory(target)
    } else {
        val uri = runCatching { URI(repository) }.getOrNull()
        require(uri?.scheme == "https" && uri.host != null && uri.userInfo == null) {
            "请输入不包含用户名和密码的 HTTPS 仓库地址"
        }
        val git = System.getenv("PATH").orEmpty().split(';').asSequence()
            .mapNotNull { runCatching { Path.of(it.trim('"')).resolve("git.exe") }.getOrNull() }
            .firstOrNull { it.isAbsolute && Files.isRegularFile(it) } ?: error("未找到 Git，请安装 Git 并加入 PATH")
        val builder = ProcessBuilder(git.toString(), "clone", "--", repository, target.toString())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
        builder.environment()["GIT_TERMINAL_PROMPT"] = "0"
        if (Appearance.current.proxy == "直连") builder.command().addAll(1, listOf("-c", "http.proxy="))
        val process = builder.start()
        try {
            process.outputStream.close()
            val exit = runInterruptible { process.waitFor() }
            check(exit == 0) { "克隆失败，请检查仓库地址、网络和 Git 凭据（退出码 $exit）" }
        } finally {
            if (process.isAlive) {
                process.descendants().use { children -> children.forEach { it.destroyForcibly() } }
                process.destroyForcibly()
            }
        }
    }
    target.toRealPath()
}
