package com.helloluckyhuang.mytextediter.language.lsp

import com.helloluckyhuang.mytextediter.app.NAME
import com.helloluckyhuang.mytextediter.settings.Appearance
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer

internal enum class Feature { COMPLETE, HOVER, DEFINITION }

internal interface LspEvents {
    fun folds(version: Int, ranges: List<FoldingRange>) {}
    fun hints(version: Int, hints: List<InlayHint>) {}
    fun connected()
    fun error(reason: String, fatal: Boolean)
    fun diagnostics(version: Int, items: List<Diagnostic>)
}

internal fun sameDocument(uri: String, path: Path) =
    runCatching { Path.of(URI(uri)).normalize() == path.normalize() }.getOrDefault(false)

internal fun String.positionAt(offset: Int): Position {
    var line = 0
    var start = 0
    for (i in 0 until offset) if (this[i] == '\n') {
        line++
        start = i + 1
    }
    return Position(line, offset - start)
}

// A single contiguous replacement suffices even if several keystrokes were
// debounced. UTF-16 indices match the default LSP position encoding.
internal fun incrementalChange(old: String, value: String): TextDocumentContentChangeEvent {
    val prefix = old.commonPrefixWith(value).length
    val suffix = minOf(old.commonSuffixWith(value).length, minOf(old.length, value.length) - prefix)
    return TextDocumentContentChangeEvent(
        Range(old.positionAt(prefix), old.positionAt(old.length - suffix)),
        value.substring(prefix, value.length - suffix)
    )
}

internal sealed interface Answer {
    data class Choices(val items: List<CompletionItem>) : Answer
    data class Help(val text: String) : Answer
    data class Target(val uri: String, val start: Position) : Answer
    data object Empty : Answer
}

// LSP4J owns JSON-RPC framing. Only this executor writes document notifications
// and requests, in order. The UI never waits for process startup or a reply.
internal class LspSession(
    private val path: Path, private val language: String, private val events: LspEvents,
    private val resolve: (String) -> List<String>? = LanguageServers::command
) : LanguageClient, AutoCloseable {
    private val uri = path.toUri().toASCIIString()
    private val id = TextDocumentIdentifier(uri)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "lsp-send").apply { isDaemon = true } }
    private val rpc = Executors.newCachedThreadPool { Thread(it, "lsp-rpc").apply { isDaemon = true } }
    private val closing = AtomicBoolean()
    private var server: LanguageServer? = null
    private var sync = TextDocumentSyncKind.Full
    private var supportsFolds = false
    private var supportsHints = false
    private var supportsHighlights = false
    private var notifySave = false
    private var saveWithText = false
    private var previous = ""
    @Volatile private var version = 0
    @Volatile private var process: Process? = null
    private val hook = Thread({
        close()
        worker.awaitTermination(1200, TimeUnit.MILLISECONDS)
        stopProcess()
    }, "lsp-cleanup")

    fun start(text: String, revision: Int) {
        Runtime.getRuntime().addShutdownHook(hook)
        worker.execute {
            try {
                val (name, advanced) = LanguageServers.options(path, language)
                val command = resolve(name) ?: error("未找到 $language 语言服务器，请在“代码”菜单配置")
                if (closing.get()) return@execute
                val child = ProcessBuilder(command).apply {
                    advanced.getAsJsonObject("env")?.entrySet()?.forEach { (key, value) -> environment()[key] = value.asString }
                }
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                process = child
                if (closing.get()) return@execute stopProcess()
                child.onExit().thenRun { if (!closing.get()) fail("语言服务器已退出") }
                val launcher = LSPLauncher.createClientLauncher(this, child.inputStream, child.outputStream, rpc) { it }
                launcher.startListening()
                val remote = launcher.remoteProxy
                val root = path.parent
                val params = InitializeParams().apply {
                    initializationOptions = advanced.get("initializationOptions")
                    processId = ProcessHandle.current().pid().toInt()
                    clientInfo = ClientInfo(NAME)
                    @Suppress("DEPRECATION")
                    rootUri = root.toUri().toASCIIString()
                    workspaceFolders = listOf(WorkspaceFolder(root.toUri().toASCIIString(), root.fileName?.toString() ?: root.toString()))
                    capabilities = ClientCapabilities().apply {
                        textDocument = TextDocumentClientCapabilities().apply {
                            completion = CompletionCapabilities().apply {
                                completionItem = CompletionItemCapabilities().apply { snippetSupport = false }
                            }
                            foldingRange = FoldingRangeCapabilities().apply {
                                lineFoldingOnly = true
                                rangeLimit = 10000
                            }
                            inlayHint = InlayHintCapabilities()
                            hover = HoverCapabilities().apply { contentFormat = listOf("plaintext", "markdown") }
                            definition = DefinitionCapabilities()
                            documentHighlight = DocumentHighlightCapabilities()
                            publishDiagnostics = PublishDiagnosticsCapabilities().apply { versionSupport = true }
                            synchronization = SynchronizationCapabilities().apply { didSave = true }
                        }
                    }
                }
                val caps = remote.initialize(params).get(90, TimeUnit.SECONDS).capabilities
                if (closing.get()) return@execute
                supportsFolds = caps.foldingRangeProvider?.let { it.left == true || it.right != null } == true
                supportsHints = caps.inlayHintProvider?.let { it.left == true || it.right != null } == true
                supportsHighlights = caps.documentHighlightProvider?.let { it.left == true || it.right != null } == true
                val options = caps.textDocumentSync
                sync = options?.left ?: options?.right?.change ?: TextDocumentSyncKind.Full
                val save = options?.right?.save
                notifySave = save?.left == true || save?.right != null
                saveWithText = save?.right?.includeText == true
                remote.initialized(InitializedParams())
                advanced.get("settings")?.let { remote.workspaceService.didChangeConfiguration(DidChangeConfigurationParams(it)) }
                previous = text
                version = revision
                server = remote
                remote.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, language, revision, text)))
                events.connected()
                annotations(remote, revision)
            } catch (e: Exception) {
                fail(e.cause?.message ?: e.message ?: "语言服务启动超时")
            }
        }
    }

    fun sync(text: String, revision: Int, saved: Boolean = false) = submit { remote ->
        if (version < revision) {
            val change = if (sync == TextDocumentSyncKind.Incremental) incrementalChange(previous, text)
                else TextDocumentContentChangeEvent(text)
            version = revision
            previous = text
            if (sync != TextDocumentSyncKind.None) remote.textDocumentService.didChange(
                DidChangeTextDocumentParams(VersionedTextDocumentIdentifier(uri, revision), listOf(change))
            )
        }
        annotations(remote, revision)
        if (saved && notifySave) remote.textDocumentService.didSave(
            DidSaveTextDocumentParams(id, if (saveWithText) text else null)
        )
    }

    private fun annotations(remote: LanguageServer, revision: Int) {
        if (supportsFolds && (revision == 1 || sync != TextDocumentSyncKind.None)) {
            remote.textDocumentService.foldingRange(FoldingRangeRequestParams(id)).thenAccept {
                if (version == revision && !closing.get()) events.folds(revision, it.orEmpty().take(10000))
            }
        }
        if (!supportsHints || !Appearance.current.hints) return
        val range = Range(Position(0, 0), previous.positionAt(previous.length))
        remote.textDocumentService.inlayHint(InlayHintParams(id, range)).thenAccept {
            if (version == revision && !closing.get()) events.hints(revision, it.orEmpty().take(5000))
        }
    }

    // Automatic highlighting never interferes with explicit completion/hover requests.
    fun highlights(pos: Position, revision: Int): CompletableFuture<List<DocumentHighlight>> {
        val result = CompletableFuture<List<DocumentHighlight>>()
        submit { remote ->
            if (result.isDone || !supportsHighlights || revision != version || sync == TextDocumentSyncKind.None) {
                result.complete(emptyList())
            } else {
                val request = remote.textDocumentService.documentHighlight(DocumentHighlightParams(id, pos))
                result.whenComplete { _, _ -> if (!request.isDone) request.cancel(true) }
                request.whenComplete { items, _ -> result.complete(items.orEmpty()) }
            }
        }
        return result.completeOnTimeout(emptyList(), 3, TimeUnit.SECONDS)
    }

    fun request(feature: Feature, pos: Position, respond: (Answer) -> Unit) = submit { remote ->
        val doc = remote.textDocumentService
        val result: CompletableFuture<out Answer> = when (feature) {
            Feature.COMPLETE -> doc.completion(CompletionParams(id, pos)).thenApply { items ->
                Answer.Choices(items?.left ?: items?.right?.items ?: emptyList())
            }
            Feature.HOVER -> doc.hover(HoverParams(id, pos)).thenApply { hover ->
                val contents = hover?.contents
                Answer.Help(contents?.right?.value ?: contents?.left?.joinToString("\n") {
                    it.left ?: it.right?.value.orEmpty()
                }.orEmpty())
            }
            Feature.DEFINITION -> doc.definition(DefinitionParams(id, pos)).thenApply { result ->
                val loc = result?.left?.firstOrNull()
                val link = result?.right?.firstOrNull()
                when {
                    loc != null -> Answer.Target(loc.uri, loc.range.start)
                    link != null -> Answer.Target(link.targetUri, link.targetSelectionRange.start)
                    else -> Answer.Empty
                }
            }
        }
        result.orTimeout(15, TimeUnit.SECONDS).whenComplete { answer, error ->
            if (!closing.get()) {
                if (error == null) respond(answer)
                else events.error(error.cause?.message ?: error.message ?: "语言服务请求超时", false)
            }
        }
    }

    private fun submit(action: (LanguageServer) -> Unit) {
        if (closing.get()) return
        try {
            worker.execute {
                if (!closing.get()) try {
                    server?.let(action)
                } catch (e: Exception) { fail(e.message ?: "语言服务器连接中断") }
            }
        } catch (_: RejectedExecutionException) { /* concurrently closed */ }
    }

    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
        if (!closing.get() && sameDocument(params.uri, path)) {
            events.diagnostics(params.version ?: version, params.diagnostics.take(300))
        }
    }

    override fun telemetryEvent(value: Any?) {}
    override fun logMessage(params: MessageParams) {}
    override fun showMessage(params: MessageParams) {
        if (params.type == MessageType.Error) events.error(params.message, false)
    }
    override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> =
        CompletableFuture.completedFuture(null)

    private fun fail(reason: String) {
        if (closing.get()) return
        events.error(reason, true)
        close()
    }

    private fun stopProcess() {
        process?.let { child ->
            if (child.isAlive) {
                child.descendants().use { stream -> stream.forEach { it.destroyForcibly() } }
                child.destroyForcibly()
            }
        }
    }

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        worker.execute {
            try {
                server?.let {
                    it.textDocumentService.didClose(DidCloseTextDocumentParams(id))
                    it.shutdown().get(800, TimeUnit.MILLISECONDS)
                    it.exit()
                    process?.waitFor(300, TimeUnit.MILLISECONDS)
                }
            } catch (_: Exception) {
                // A crashed server cannot acknowledge shutdown.
            } finally {
                stopProcess()
                rpc.shutdownNow()
                try { Runtime.getRuntime().removeShutdownHook(hook) } catch (_: IllegalStateException) { /* JVM exiting */ }
            }
        }
        worker.shutdown()
        CompletableFuture.delayedExecutor(1500, TimeUnit.MILLISECONDS).execute { stopProcess() }
    }
}
