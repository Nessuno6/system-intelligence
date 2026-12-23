package com.nessuno6.systemintelligence.npu

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.nessuno6.systemintelligence.data.IndexPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class LocalLlmSpec(
    val id: String,
    val name: String,
    val fileName: String,
    val repo: String,
    val approxSizeLabel: String,
    val minBytes: Long,
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repo/resolve/main/$fileName"
}

data class LocalLlmUiState(
    val selectedModelId: String = "qwen-3.5-9b-int4",
    val useGpu: Boolean = true,
    val downloadedIds: Set<String> = emptySet(),
    val downloadingModelId: String? = null,
    val downloadProgress: Float = 0f,
    val statusMessage: String = "",
    val loadedModelId: String? = null,
)

/**
 * Application-scoped LiteRT-LM runtime for System Intelligence.
 * Owns a single background thread executor for Engine + Conversation lifecycle,
 * handles in-app `.litertlm` downloads into `filesDir/llm/`, and serves cross-app
 * inference requests from authorized clients such as My Collection.
 */
object LocalLlmManager {

    val OVERNIGHT_MODEL = LocalLlmSpec(
        id = "qwen-3.5-9b-int4",
        name = "Qwen 3.5 9B",
        fileName = "Qwen3.5-9B_mixed_int4_gpu_composite_v0200.litertlm",
        repo = "litert-community/Qwen3.5-9B",
        approxSizeLabel = "5.6 GB",
        minBytes = 4_800_000_000L,
    )

    val CATALOG: List<LocalLlmSpec> = listOf(OVERNIGHT_MODEL)

    private val engineExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "si-litert-lm").apply { isDaemon = true }
    }
    private val engineDispatcher = engineExecutor.asCoroutineDispatcher()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var loadedPath: String? = null
    private var loadedModelId: String? = null
    private var idleUnloadJob: Job? = null
    @Volatile
    private var activeInferenceCount: Int = 0
    @Volatile
    private var cancelRequested: Boolean = false

    private const val IDLE_UNLOAD_MS = 20_000L
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    sealed interface DownloadOutcome {
        data object Success : DownloadOutcome
        data object Cancelled : DownloadOutcome
        data class Failed(val reason: String) : DownloadOutcome
    }

    private val _state = MutableStateFlow(LocalLlmUiState())
    val state: StateFlow<LocalLlmUiState> = _state.asStateFlow()

    fun modelFile(context: Context, spec: LocalLlmSpec): File {
        val dir = File(context.applicationContext.filesDir, "llm").apply { mkdirs() }
        return File(dir, spec.fileName)
    }

    fun isModelDownloaded(context: Context, spec: LocalLlmSpec): Boolean {
        val f = modelFile(context, spec)
        return f.exists() && f.length() >= spec.minBytes
    }

    fun refreshState(context: Context) {
        val prefs = IndexPreferences(context)
        val downloaded = CATALOG.filter { isModelDownloaded(context, it) }.map { it.id }.toSet()
        _state.update {
            it.copy(
                selectedModelId = prefs.selectedLocalLlmId,
                useGpu = prefs.localLlmUseGpu,
                downloadedIds = downloaded,
                loadedModelId = loadedModelId,
            )
        }
    }

    fun activeDownloadedSpec(context: Context): LocalLlmSpec? {
        val prefs = IndexPreferences(context)
        val preferred = CATALOG.firstOrNull { it.id == prefs.selectedLocalLlmId }
        if (preferred != null && isModelDownloaded(context, preferred)) return preferred
        return CATALOG.firstOrNull { isModelDownloaded(context, it) }
    }

    fun selectModel(context: Context, modelId: String) {
        IndexPreferences(context).selectedLocalLlmId = modelId
        refreshState(context)
    }

    fun setUseGpu(context: Context, useGpu: Boolean) {
        IndexPreferences(context).localLlmUseGpu = useGpu
        refreshState(context)
    }

    fun startDownload(context: Context, spec: LocalLlmSpec) {
        if (_state.value.downloadingModelId != null) return
        cancelRequested = false
        _state.update {
            it.copy(
                downloadingModelId = spec.id,
                downloadProgress = 0f,
                statusMessage = "Downloading ${spec.name}…",
            )
        }
        ModelDownloadService.start(context, spec.id)
    }

    fun cancelDownload(context: Context? = null) {
        cancelDownloadInternal()
        if (context != null) {
            ModelDownloadService.cancel(context)
        }
    }

    internal fun cancelDownloadInternal() {
        cancelRequested = true
        runCatching { activeConnection?.disconnect() }
        activeConnection = null
    }

    internal suspend fun downloadModelBlocking(
        context: Context,
        spec: LocalLlmSpec,
        onBytes: (copied: Long, total: Long) -> Unit = { _, _ -> },
    ): DownloadOutcome {
        val appCtx = context.applicationContext
        cancelRequested = false
        _state.update {
            it.copy(
                downloadingModelId = spec.id,
                downloadProgress = 0f,
                statusMessage = "Downloading ${spec.name}…",
            )
        }
        val finalFile = modelFile(appCtx, spec)
        val tmpFile = File(finalFile.parentFile, "${spec.fileName}.part")
        return try {
            val conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "SystemIntelligence/2.17.0")
            }
            activeConnection = conn
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed (HTTP $code)")
            }
            val total = conn.contentLengthLong
            var lastUiMs = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var copied = 0L
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        if (cancelRequested) throw CancellationException("Cancelled")
                        output.write(buf, 0, read)
                        copied += read
                        onBytes(copied, total)
                        val now = System.currentTimeMillis()
                        if (total > 0L && (now - lastUiMs >= 150L || copied >= total)) {
                            lastUiMs = now
                            _state.update { s ->
                                s.copy(downloadProgress = (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            if (cancelRequested) throw CancellationException("Cancelled")
            if (tmpFile.length() < spec.minBytes) {
                tmpFile.delete()
                throw IllegalStateException("Incomplete model file")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                throw IllegalStateException("Unable to save model file")
            }
            IndexPreferences(appCtx).selectedLocalLlmId = spec.id
            _state.update {
                it.copy(
                    downloadingModelId = null,
                    downloadProgress = 1f,
                    statusMessage = "${spec.name} ready",
                )
            }
            refreshState(appCtx)
            DownloadOutcome.Success
        } catch (ce: CancellationException) {
            tmpFile.delete()
            _state.update { it.copy(downloadingModelId = null, downloadProgress = 0f, statusMessage = "Cancelled") }
            DownloadOutcome.Cancelled
        } catch (t: Throwable) {
            tmpFile.delete()
            if (cancelRequested) {
                _state.update { it.copy(downloadingModelId = null, downloadProgress = 0f, statusMessage = "Cancelled") }
                DownloadOutcome.Cancelled
            } else {
                val reason = t.message ?: "Download failed"
                _state.update {
                    it.copy(
                        downloadingModelId = null,
                        downloadProgress = 0f,
                        statusMessage = reason,
                    )
                }
                DownloadOutcome.Failed(reason)
            }
        } finally {
            activeConnection = null
        }
    }

    suspend fun deleteModel(context: Context, spec: LocalLlmSpec) {
        withContext(engineDispatcher) {
            mutex.withLock {
                if (loadedModelId == spec.id) {
                    closeEngineLocked()
                }
                val file = modelFile(context, spec)
                if (file.exists()) file.delete()
            }
        }
        refreshState(context)
    }

    suspend fun unload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        withContext(engineDispatcher) {
            mutex.withLock {
                closeEngineLocked()
            }
        }
    }

    /** Non-blocking unload safe to call from Application.onTrimMemory / onLowMemory. */
    fun unloadIfIdleAsync() {
        if (activeInferenceCount > 0) return
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        lifecycleScope.launch {
            withContext(engineDispatcher) {
                mutex.withLock {
                    if (activeInferenceCount == 0) {
                        closeEngineLocked()
                    }
                }
            }
        }
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = lifecycleScope.launch {
            delay(IDLE_UNLOAD_MS)
            if (activeInferenceCount == 0) {
                withContext(engineDispatcher) {
                    mutex.withLock {
                        if (activeInferenceCount == 0) {
                            closeEngineLocked()
                        }
                    }
                }
            }
        }
    }

    /**
     * Runs a single structured prompt against the active downloaded `.litertlm` model on the
     * dedicated single-thread LiteRT-LM executor. Falls back from GPU to CPU automatically,
     * and auto-unloads the model from RAM after [IDLE_UNLOAD_MS] of inactivity so memory is never held idle.
     */
    suspend fun runPrompt(
        context: Context,
        systemInstruction: String,
        prompt: String,
    ): Result<String> {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        activeInferenceCount++
        return try {
            withContext(engineDispatcher) {
                mutex.withLock {
                    val appCtx = context.applicationContext
                    val spec = activeDownloadedSpec(appCtx)
                        ?: return@withContext Result.failure(IllegalStateException("No on-device model downloaded in System Intelligence"))
                    val file = modelFile(appCtx, spec)
                    val prefs = IndexPreferences(appCtx)

                    val readyEngine = ensureEngineLocked(appCtx, spec, file.absolutePath, prefs.localLlmUseGpu)
                        ?: return@withContext Result.failure(IllegalStateException("Failed to initialize ${spec.name}"))

                    var conv: Conversation? = null
                    try {
                        conv = readyEngine.createConversation(
                            ConversationConfig(
                                systemInstruction = Contents.of(systemInstruction.ifBlank { "You are a helpful on-device assistant." }),
                            ),
                        )
                        val sb = StringBuilder()
                        conv.sendMessageAsync(prompt).collect { chunk ->
                            sb.append(chunk.toString())
                        }
                        Result.success(sb.toString().trim())
                    } catch (ce: CancellationException) {
                        conv?.cancelProcess()
                        throw ce
                    } catch (t: Throwable) {
                        Result.failure(t)
                    } finally {
                        runCatching { conv?.close() }
                    }
                }
            }
        } finally {
            activeInferenceCount = (activeInferenceCount - 1).coerceAtLeast(0)
            if (activeInferenceCount == 0) {
                scheduleIdleUnload()
            }
        }
    }

    private fun ensureEngineLocked(
        context: Context,
        spec: LocalLlmSpec,
        modelPath: String,
        preferGpu: Boolean,
    ): Engine? {
        if (engine != null && loadedPath == modelPath) return engine
        closeEngineLocked()

        val backends = if (preferGpu) listOf(Backend.GPU(), Backend.CPU()) else listOf(Backend.CPU())
        for (backend in backends) {
            val candidate = runCatching {
                val cfg = EngineConfig(
                    modelPath = modelPath,
                    backend = backend,
                    cacheDir = context.cacheDir.path,
                )
                Engine(cfg).also { it.initialize() }
            }.getOrNull()
            if (candidate != null) {
                engine = candidate
                loadedPath = modelPath
                loadedModelId = spec.id
                _state.update { it.copy(loadedModelId = spec.id) }
                return candidate
            }
        }
        return null
    }

    private fun closeEngineLocked() {
        val current = engine
        engine = null
        loadedPath = null
        loadedModelId = null
        if (current != null) {
            runCatching { current.close() }
        }
        _state.update { it.copy(loadedModelId = null) }
    }
}
