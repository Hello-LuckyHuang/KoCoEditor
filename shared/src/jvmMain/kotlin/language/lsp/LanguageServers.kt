package com.helloluckyhuang.mytextediter.language.lsp

import com.google.gson.JsonParser
import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.text.atomicWrite
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

internal object LanguageServers {
    val config: Path = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), NAME, "lsp.json")

    // Only the user's own configuration can specify commands. Never consult the
    // directory of the opened file for executables, scripts or editor settings.
    fun parse(value: String): Map<String, List<String>> {
        val json = JsonParser.parseString(value)
        require(json.isJsonObject) { "配置应为 JSON 对象" }
        val projects = json.asJsonObject.get("projects")
        if (projects != null) for ((path, map) in projects.asJsonObject.entrySet()) {
            require(Path.of(path).isAbsolute && map.isJsonObject && map.asJsonObject.entrySet().all {
                it.value.isJsonPrimitive && it.value.asJsonPrimitive.isString
            }) { "projects 仅允许项目绝对路径和语言到服务器名称的映射" }
        }
        return json.asJsonObject.entrySet().filter { it.key != "projects" }.associate { (language, value) ->
            val args = if (value.isJsonObject) {
                val env = value.asJsonObject.get("env")
                require(env == null || env.isJsonObject && env.asJsonObject.entrySet().all {
                    it.value.isJsonPrimitive && it.value.asJsonPrimitive.isString
                }) { "env 应为字符串键值对" }
                value.asJsonObject.get("command") ?: error("缺少 command")
            } else value
            require(args.isJsonArray && args.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }) {
                "$language 需要使用字符串数组"
            }
            val command = args.asJsonArray.map { it.asString }
            if (command.isNotEmpty()) require(Path.of(command.first()).isAbsolute) {
                "$language 的程序需要使用绝对路径"
            }
            language to command
        }
    }

    fun save(value: String) {
        parse(value)
        Files.createDirectories(config.parent)
        atomicWrite(config) { channel ->
            val data = java.nio.ByteBuffer.wrap(value.toByteArray())
            while (data.hasRemaining()) channel.write(data)
        }
    }

    fun options(path: Path, language: String): Pair<String, com.google.gson.JsonObject> {
        val empty = com.google.gson.JsonObject()
        if (!Files.isRegularFile(config)) return language to empty
        val root = JsonParser.parseString(Files.readString(config).removePrefix("\uFEFF")).asJsonObject
        val projects = root.getAsJsonObject("projects")
        val id = projects?.entrySet()?.filter { path.startsWith(Path.of(it.key)) && it.value.asJsonObject.has(language) }
            ?.maxByOrNull { Path.of(it.key).nameCount }?.value?.asJsonObject?.get(language)?.asString ?: language
        return id to (root.get(id)?.takeIf { it.isJsonObject }?.asJsonObject ?: empty)
    }

    fun command(language: String): List<String>? {
        if (Files.exists(config)) {
            val configured = parse(Files.readString(config).removePrefix("\uFEFF"))[language]
            if (configured != null) return configured.ifEmpty { null }
        }
        val dirs = System.getenv("PATH").orEmpty().split(';').mapNotNull {
            runCatching { Path.of(it.trim().trim('"')) }.getOrNull()?.takeIf(Path::isAbsolute)
        }
        fun executable(name: String, vararg args: String): List<String>? =
            dirs.asSequence().map { it.resolve("$name.exe") }.firstOrNull { it.isRegularFile() }
                ?.let { listOf(it.toString()) + args }

        fun node(module: String, script: String): List<String>? {
            val runtime = executable("node") ?: return null
            val entry = dirs.asSequence().map { it.resolve("node_modules/$module/$script") }
                .firstOrNull { it.isRegularFile() } ?: return null
            return runtime + listOf(entry.toString(), "--stdio")
        }

        return when (language) {
            "python" -> executable("pylsp")?.let { cli ->
                // Use the owning interpreter directly for a Windows Python installation.
                // This also avoids leaving a launcher between the editor and the server.
                val home = Path.of(cli.first()).parent.parent
                if (home != null && home.resolve("python.exe").isRegularFile() &&
                    home.resolve("Lib/site-packages/pylsp/__main__.py").isRegularFile())
                    listOf(home.resolve("python.exe").toString(), "-I", "-m", "pylsp")
                else cli
            } ?: node("pyright", "langserver.index.js")
            "c", "cpp" -> executable("clangd")
            "go" -> executable("gopls")
            "rust" -> executable("rust-analyzer")
            "kotlin" -> executable("kotlin-lsp", "--stdio") ?: executable("kotlin-language-server")
            "javascript", "typescript", "javascriptreact", "typescriptreact" ->
                node("typescript-language-server", "lib/cli.mjs")
            "html", "css", "json" -> node("vscode-langservers-extracted", "bin/vscode-$language-language-server")
            "lua" -> executable("lua-language-server")
            else -> null
        }
    }
}
