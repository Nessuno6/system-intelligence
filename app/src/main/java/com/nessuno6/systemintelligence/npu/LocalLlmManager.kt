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
    val selectedModelId: String = "qwen-3.5-4b-int4",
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

    val CATALOG: List<LocalLlmSpec> = listOf(
        LocalLlmSpec(
            id = "qwen-3.5-4b-int4",
            name = "Qwen 3.5 4B",
            fileName = "Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm",
            repo = "litert-community/Qwen3.5-4B",
            approxSizeLabel = "2.7 GB",
            minBytes = 2_000_000_000L,
        ),
        LocalLlmSpec(
            id = "qwen-3.5-9b-int4",
            name = "Qwen 3.5 9B",
            fileName = "Qwen3.5-9B_mixed_int4_gpu_composite_v0200.litertlm",
            repo = "litert-community/Qwen3.5-9B",
            approxSizeLabel = "5.6 GB",
            minBytes = 4_800_000_000L,
        ),
        LocalLlmSpec(
            id = "qwen-4-35b-a3b-q2",
            name = "Qwen 4 35B-A3B",
            fileName = "qwen4-35b-a3b-q2.litertlm",
            repo = "litert-community/Qwen4-35B-A3B",
            approxSizeLabel = "20.5 GB",
            minBytes = 18_000_000_000L,
        ),
        LocalLlmSpec(
            id = "gemma-4-e2b",
            name = "Gemma 4 E2B",
            fileName = "gemma-4-E2B-it.litertlm",
            repo = "litert-community/gemma-4-E2B-it-litert-lm",
            approxSizeLabel = "2.6 GB",
            minBytes = 1_500_000_000L,
        ),
    )

    private val engineExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "si-litert-lm").apply { isDaemon = true }
    }
    private val engineDispatcher = engineExecutor.asCoroutineDispatcher()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var loadedPath: String? = null
    private var loadedModelId: String? = null
    private var downloadJob: Job? = null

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
        if (downloadJob?.isActive == true) return
        val appCtx = context.applicationContext
        _state.update {
            it.copy(
                downloadingModelId = spec.id,
                downloadProgress = 0f,
                statusMessage = "Downloading ${spec.name}…",
            )
        }
        downloadJob = downloadScope.launch {
            val finalFile = modelFile(appCtx, spec)
            val tmpFile = File(finalFile.parentFile, "${spec.fileName}.part")
            try {
                val conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "SystemIntelligence/2.13.0")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Download failed (HTTP $code)")
                }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            copied += read
                            if (total > 0L) {
                                _state.update { s ->
                                    s.copy(downloadProgress = (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }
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
            } catch (ce: CancellationException) {
                tmpFile.delete()
                _state.update { it.copy(downloadingModelId = null, downloadProgress = 0f, statusMessage = "Cancelled") }
                throw ce
            } catch (t: Throwable) {
                tmpFile.delete()
                _state.update {
                    it.copy(
                        downloadingModelId = null,
                        downloadProgress = 0f,
                        statusMessage = t.message ?: "Download failed",
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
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
        withContext(engineDispatcher) {
            mutex.withLock {
                closeEngineLocked()
            }
        }
    }

    /**
     * Runs a single structured prompt against the active downloaded `.litertlm` model on the
     * dedicated single-thread LiteRT-LM executor. Falls back from GPU to CPU automatically.
     */
    suspend fun runPrompt(
        context: Context,
        systemInstruction: String,
        prompt: String,
    ): Result<String> = withContext(engineDispatcher) {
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
