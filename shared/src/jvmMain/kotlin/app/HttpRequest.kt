package com.helloluckyhuang.mytextediter.app

import com.helloluckyhuang.mytextediter.settings.Appearance
import com.helloluckyhuang.mytextediter.text.*
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import kotlinx.coroutines.*

internal fun Editor.sendRequest() {
    if (request?.isActive == true) return
    val file = doc.file
    val cursor = doc.caret
    if (file.size > FULL_ANALYSIS_LIMIT) return workspace.message("HTTP 请求文件不能超过 2 MiB")
    status = "正在发送 HTTP 请求…"
    request = workspace.scope.launch {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val prefix = file.selectedText(file.bom.toLong(), cursor)
                val text = file.selectedText(file.bom.toLong(), file.size)
                val separator = Regex("(?m)^###.*$")
                val start = separator.findAll(prefix).lastOrNull()?.range?.last?.plus(1) ?: 0
                val end = separator.find(text, start)?.range?.first ?: text.length
                val lines = text.substring(start, end).lines().dropWhile { it.isBlank() || it.startsWith('#') || it.startsWith("//") }
                val parts = lines.first().trim().split(Regex("\\s+"))
                require(parts.size >= 2) { "请填写请求方法和网址" }
                val uri = URI(parts[1])
                require(uri.scheme in listOf("https", "http") && uri.host != null) { "仅支持 HTTP 和 HTTPS" }
                val url = uri.toURL()
                val connection = (if (Appearance.current.proxy == "直连") url.openConnection(Proxy.NO_PROXY)
                    else url.openConnection()) as HttpURLConnection
                val response = try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 10000
                    connection.readTimeout = 15000
                    connection.requestMethod = parts.first().uppercase()
                    val headers = lines.drop(1).takeWhile { it.isNotBlank() }
                    for (line in headers) {
                        require(':' in line) { "请求头需要冒号" }
                        connection.setRequestProperty(line.substringBefore(':').trim(), line.substringAfter(':').trim())
                    }
                    val body = lines.drop(headers.size + 2).joinToString("\n")
                    if (body.isNotEmpty()) {
                        require(connection.requestMethod in listOf("POST", "PUT", "DELETE")) { "此请求方法不支持正文" }
                        connection.doOutput = true
                        connection.outputStream.use { it.write(body.toByteArray()) }
                    }
                    val code = connection.responseCode
                    val input = if (code >= 400) connection.errorStream else connection.inputStream
                    val bytes = input?.use { it.readNBytes(2_097_153) } ?: byteArrayOf()
                    buildString {
                        appendLine("HTTP $code " + connection.responseMessage)
                        connection.headerFields.forEach { (key, values) -> if (key != null) appendLine("$key: " + values.joinToString()) }
                        appendLine()
                        append(bytes.decodeToString(endIndex = minOf(bytes.size, 2_097_152)))
                        if (bytes.size > 2_097_152) appendLine("\n…响应只显示前 2 MiB")
                    }
                } finally { connection.disconnect() }
                val result = TextFile.empty().replace(0, 0, response)
                Loaded(result, result.editorPage(0), 0)
            }
            if (this@sendRequest !in workspace.tabs) return@launch
            val tab = Editor(workspace.scope, loaded, workspace)
            tab.doc.readOnly = true
            tab.virtualName = "HTTP 响应"
            responseEditor?.dispose()
            responseEditor = null
            if (Appearance.current.httpSide) responseEditor = tab
            else { workspace.tabs.add(tab); workspace.activate(tab) }
            status = "已收到 HTTP 响应"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = "请求失败：" + e.message.orEmpty() }
    }
}
