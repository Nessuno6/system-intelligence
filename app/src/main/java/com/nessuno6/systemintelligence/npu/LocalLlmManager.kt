package com.nessuno6.systemintelligence.npu

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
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
    val supportsVision: Boolean = false,
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repo/resolve/main/$fileName"
}

data class LocalLlmUiState(
    val selectedModelId: String = "gemma-4-e4b-it",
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
 * multimodal (Vision + Text) and text-only inference requests from authorized clients such as My Collection.
 */
object LocalLlmManager {

    val OVERNIGHT_MODEL = LocalLlmSpec(
        id = "gemma-4-e4b-it",
        name = "Gemma 4 E4B (Vision + Text)",
        fileName = "gemma-4-E4B-it.litertlm",
        repo = "litert-community/gemma-4-E4B-it-litert-lm",
        approxSizeLabel = "3.5 GB",
        minBytes = 3_300_000_000L,
        supportsVision = true,
    )

    val CATALOG: List<LocalLlmSpec> = listOf(OVERNIGHT_MODEL)

    private val LEGACY_OVERSIZED_FILES = listOf(
        "Qwen3.5-9B_mixed_int4_gpu_composite_v0200.litertlm",
        "Qwen3.5-9B_mixed_int4_gpu_composite_v0200.litertlm.part",
        "Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm",
        "Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm.part",
    )

    private val engineExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "si-litert-lm").apply { isDaemon = true }
    }
    private val engineDispatcher = engineExecutor.asCoroutineDispatcher()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var loadedPath: String? = null
    private var loadedModelId: String? = null
    private var loadedWithVision: Boolean = false
    private var idleUnloadJob: Job? = null
    @Volatile
    private var activeInferenceCount: Int = 0
    @Volatile
    private var lastInferenceFinishedElapsedMs: Long = 0L
    @Volatile
    private var cancelRequested: Boolean = false

    private const val TAG = "LocalLlmManager"
    private const val IDLE_UNLOAD_MS = 45_000L
    private const val CHARGING_IDLE_UNLOAD_MS = 120_000L
    private const val TRIM_GRACE_MS = 15_000L
    private const val MAX_NUM_TOKENS = 4096
    private const val MAX_CACHE_FILE_BYTES = 1_500_000_000L
    private const val MIN_FREE_RAM_MB = 2_000L
    private const val LARGE_MODEL_BYTES = 4_000_000_000L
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

    /** Removes any legacy/non-catalog `.litertlm` files and stale compiled caches to reclaim storage. */
    fun cleanupLegacyOversizedModels(context: Context) {
        runCatching {
            val appCtx = context.applicationContext
            val allowedNames = CATALOG.map { it.fileName }.toSet()
            val dir = File(appCtx.filesDir, "llm")
            if (dir.exists()) {
                dir.listFiles()?.forEach { f ->
                    val keep = f.name in allowedNames ||
                        (_state.value.downloadingModelId != null && f.name.endsWith(".part"))
                    if (!keep) {
                        Log.i(TAG, "Deleting legacy model file ${f.name} (${f.length() / (1024 * 1024)} MB)")
                        f.deleteRecursively()
                    }
                }
            }
            // Also clean stale LiteRT-LM compiled weight / OpenCL shader caches from removed models
            val hasCurrentModel = CATALOG.any { isModelDownloaded(appCtx, it) }
            val cacheDir = appCtx.cacheDir
            if (cacheDir != null && cacheDir.exists()) {
                cacheDir.listFiles()?.forEach { f ->
                    val name = f.name
                    val isRetiredModelCache = name.contains("qwen", ignoreCase = true) ||
                        name.contains("9b", ignoreCase = true) ||
                        name.contains("4b_mixed", ignoreCase = true) ||
                        name.contains("gemma3", ignoreCase = true) ||
                        name.contains("gemma-3", ignoreCase = true) ||
                        name.contains("gemma2", ignoreCase = true)
                    val isOrphanedLlmCache = !hasCurrentModel && (
                        name.contains("litert", ignoreCase = true) ||
                            name.contains("xnnpack", ignoreCase = true) ||
                            name.contains("opencl", ignoreCase = true) ||
                            name.contains("gemma", ignoreCase = true) ||
                            f.length() > 50_000_000L
                        )
                    if (isRetiredModelCache || isOrphanedLlmCache) {
                        val sizeMb = f.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024 * 1024)
                        Log.i(TAG, "Deleting stale LiteRT-LM cache ${f.name} (${sizeMb} MB)")
                        f.deleteRecursively()
                    }
                }
            }
            val prefs = IndexPreferences(appCtx)
            if (prefs.selectedLocalLlmId !in CATALOG.map { it.id }) {
                prefs.selectedLocalLlmId = OVERNIGHT_MODEL.id
            }
        }
    }

    fun refreshState(context: Context) {
        cleanupLegacyOversizedModels(context)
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
    fun unloadIfIdleAsync(respectGracePeriod: Boolean = true) {
        if (activeInferenceCount > 0) return
        if (respectGracePeriod && lastInferenceFinishedElapsedMs > 0L) {
            val sinceLast = SystemClock.elapsedRealtime() - lastInferenceFinishedElapsedMs
            if (sinceLast < TRIM_GRACE_MS) {
                Log.d(TAG, "Skipping trim unload during ${TRIM_GRACE_MS}ms grace window (${sinceLast}ms elapsed)")
                return
            }
        }
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        lifecycleScope.launch {
            withContext(engineDispatcher) {
                mutex.withLock {
                    if (activeInferenceCount == 0) {
                        val sinceLast = SystemClock.elapsedRealtime() - lastInferenceFinishedElapsedMs
                        if (!respectGracePeriod || lastInferenceFinishedElapsedMs == 0L || sinceLast >= TRIM_GRACE_MS) {
                            closeEngineLocked()
                        }
                    }
                }
            }
        }
    }

    private fun scheduleIdleUnload(isCharging: Boolean = false) {
        idleUnloadJob?.cancel()
        val waitMs = if (isCharging) CHARGING_IDLE_UNLOAD_MS else IDLE_UNLOAD_MS
        idleUnloadJob = lifecycleScope.launch {
            delay(waitMs)
            if (activeInferenceCount == 0) {
                withContext(engineDispatcher) {
                    mutex.withLock {
                        if (activeInferenceCount == 0) {
                            Log.i(TAG, "Auto-unloading idle model $loadedModelId after ${waitMs}ms")
                            closeEngineLocked()
                        }
                    }
                }
            }
        }
    }

    /**
     * Runs a single structured prompt against the active downloaded `.litertlm` model on the
     * dedicated single-thread LiteRT-LM executor, and auto-unloads the model from RAM after
     * [IDLE_UNLOAD_MS] of inactivity so memory is never held idle.
     */
    suspend fun runPrompt(
        context: Context,
        systemInstruction: String,
        prompt: String,
    ): Result<String> = runPromptWithImage(
        context = context,
        systemInstruction = systemInstruction,
        prompt = prompt,
        imageJpegBytes = null,
    )

    /**
     * Runs a structured prompt (optionally with an attached JPEG image for native Vision models
     * like Gemma 4 E4B) against the active downloaded `.litertlm` model on the dedicated
     * single-thread LiteRT-LM executor, and auto-unloads the model from RAM after inactivity.
     */
    suspend fun runPromptWithImage(
        context: Context,
        systemInstruction: String,
        prompt: String,
        imageJpegBytes: ByteArray? = null,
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

                    val wantVision = imageJpegBytes != null && imageJpegBytes.isNotEmpty() && spec.supportsVision
                    val readyEngine = ensureEngineLocked(appCtx, spec, file.absolutePath, prefs.localLlmUseGpu, wantVision)
                        ?: return@withContext Result.failure(IllegalStateException("Failed to initialize ${spec.name}"))

                    var conv: Conversation? = null
                    try {
                        val startMs = SystemClock.elapsedRealtime()
                        conv = readyEngine.createConversation(
                            ConversationConfig(
                                systemInstruction = Contents.of(systemInstruction.ifBlank { "You are a helpful on-device assistant." }),
                            ),
                        )
                        val sb = StringBuilder()
                        val flow = if (wantVision && loadedWithVision && imageJpegBytes != null) {
                            conv.sendMessageAsync(
                                Contents.of(
                                    Content.ImageBytes(imageJpegBytes),
                                    Content.Text(prompt),
                                ),
                            )
                        } else {
                            conv.sendMessageAsync(prompt)
                        }
                        flow.collect { chunk ->
                            sb.append(chunk.toString())
                        }
                        val elapsed = SystemClock.elapsedRealtime() - startMs
                        Log.i(TAG, "${spec.name} (vision=${wantVision && loadedWithVision}) inference finished in ${elapsed}ms (${sb.length} chars)")
                        Result.success(sb.toString().trim())
                    } catch (ce: CancellationException) {
                        conv?.cancelProcess()
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "${spec.name} inference failed: ${t.message}", t)
                        Result.failure(t)
                    } finally {
                        runCatching { conv?.close() }
                    }
                }
            }
        } finally {
            lastInferenceFinishedElapsedMs = SystemClock.elapsedRealtime()
            activeInferenceCount = (activeInferenceCount - 1).coerceAtLeast(0)
            if (activeInferenceCount == 0) {
                val charging = com.nessuno6.systemintelligence.worker.NighttimeScheduler.isCharging(context.applicationContext)
                scheduleIdleUnload(isCharging = charging)
            }
        }
    }

    private fun memoryInfo(context: Context): ActivityManager.MemoryInfo? {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    }

    private fun availableRamMb(context: Context): Long {
        val mi = memoryInfo(context) ?: return -1L
        return mi.availMem / (1024L * 1024L)
    }

    private fun pruneBloatedCache(context: Context) {
        runCatching {
            val cacheDir = context.cacheDir ?: return
            cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && f.length() > MAX_CACHE_FILE_BYTES) {
                    Log.w(TAG, "Deleting bloated LiteRT-LM cache file ${f.name} (${f.length() / (1024 * 1024)} MB)")
                    f.delete()
                }
            }
        }
    }

    private fun ensureEngineLocked(
        context: Context,
        spec: LocalLlmSpec,
        modelPath: String,
        preferGpu: Boolean,
        needVision: Boolean = false,
    ): Engine? {
        if (engine != null && loadedPath == modelPath && (!needVision || loadedWithVision)) {
            Log.d(TAG, "Reusing warm engine for ${spec.name} (vision=$loadedWithVision)")
            return engine
        }
        closeEngineLocked()
        // Release AICore client before allocating LiteRT-LM weights so both aren't resident together
        AiCorePromptEngine.closeIfIdleAsync()
        pruneBloatedCache(context)

        val mi = memoryInfo(context)
        val availBeforeMb = mi?.let { it.availMem / (1024L * 1024L) } ?: -1L
        if (mi != null && (mi.lowMemory || availBeforeMb in 0 until MIN_FREE_RAM_MB)) {
            Log.w(TAG, "Skipping ${spec.name} init: low available RAM (${availBeforeMb}MB < ${MIN_FREE_RAM_MB}MB); falling back to AICore")
            return null
        }
        Log.i(TAG, "Initializing ${spec.name} (preferGpu=$preferGpu, vision=$needVision, maxNumTokens=$MAX_NUM_TOKENS, availRam=${availBeforeMb}MB)")

        val isLargeModel = spec.minBytes >= LARGE_MODEL_BYTES
        val textBackends = when {
            preferGpu && isLargeModel -> listOf(Backend.GPU())
            preferGpu -> listOf(Backend.GPU(), Backend.CPU())
            else -> listOf(Backend.CPU())
        }
        // Enable visionBackend when the model supports vision (Gemma 4 E4B loads vision encoder lazily on demand)
        val attempts: List<Pair<Backend, Backend?>> = buildList {
            for (tb in textBackends) {
                if (spec.supportsVision) {
                    if (preferGpu) add(tb to Backend.GPU())
                    add(tb to Backend.CPU())
                }
                add(tb to null)
            }
        }.distinctBy { it.first.name to it.second?.name }

        for ((textBackend, visionBackend) in attempts) {
            val startMs = SystemClock.elapsedRealtime()
            val candidate = runCatching {
                val cfg = EngineConfig(
                    modelPath = modelPath,
                    backend = textBackend,
                    visionBackend = visionBackend,
                    maxNumTokens = MAX_NUM_TOKENS,
                    maxNumImages = if (visionBackend != null) 1 else null,
                    cacheDir = context.cacheDir.path,
                )
                Engine(cfg).also { it.initialize() }
            }.onFailure { err ->
                Log.w(
                    TAG,
                    "Engine init failed for ${spec.name} on text=${textBackend.name}, vision=${visionBackend?.name}: ${err.message}",
                    err,
                )
            }.getOrNull()
            if (candidate != null) {
                val initMs = SystemClock.elapsedRealtime() - startMs
                val availAfterMb = availableRamMb(context)
                Log.i(
                    TAG,
                    "Engine ready for ${spec.name} on text=${textBackend.name}, vision=${visionBackend?.name} in ${initMs}ms (availRam=${availAfterMb}MB)",
                )
                engine = candidate
                loadedPath = modelPath
                loadedModelId = spec.id
                loadedWithVision = visionBackend != null
                _state.update { it.copy(loadedModelId = spec.id) }
                return candidate
            }
        }
        return null
    }

    private fun closeEngineLocked() {
        val current = engine
        val prevId = loadedModelId
        engine = null
        loadedPath = null
        loadedModelId = null
        loadedWithVision = false
        if (current != null) {
            Log.i(TAG, "Closing LiteRT-LM engine ($prevId)")
            runCatching { current.close() }
        }
        _state.update { it.copy(loadedModelId = null) }
    }
}
