package com.nessuno6.systemintelligence.npu

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.nessuno6.systemintelligence.data.IndexPreferences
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
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class PersonalReplyGgufUiState(
    val installed: Boolean = false,
    val enabled: Boolean = true,
    val fileName: String = "",
    val sizeBytes: Long = 0L,
    val isImporting: Boolean = false,
    val importProgress: Float = 0f,
    val isLoadedInRam: Boolean = false,
    val statusMessage: String = "",
)

/**
 * Optional, user-selected on-device **llama.cpp GGUF** engine hosted inside System Intelligence
 * for personalized smart replies in OpenNudge Keyboard.
 *
 * - Never ships a model in the APK or on GitHub: the user explicitly selects a local `.gguf` file
 *   from device storage, which is copied privately into `filesDir/llm/personal_smart_reply.gguf`.
 * - Runs off the main thread on a dedicated daemon executor with `mmap` and 45s idle auto-unload.
 * - Matches the exact ChatML system prompt used during personal LoRA fine-tuning:
 *   `"Reply briefly and naturally in my exact texting style."`
 */
object PersonalReplyGgufEngine {

    private const val TAG = "PersonalReplyGguf"
    private const val MODEL_DIR_NAME = "llm"
    private const val MODEL_FILE_NAME = "personal_smart_reply.gguf"
    private const val SYSTEM_PROMPT =
        "Generate one short, relevant chat reply in my exact texting style. " +
            "Directly respond to the latest incoming message in the same language, naturally and concisely."
    private const val MAX_CTX_TOKENS = 512
    private const val MAX_NEW_TOKENS = 28
    private const val MAX_REPLY_CHARS = 52
    private const val IDLE_UNLOAD_MS = 45_000L
    private const val TRIM_GRACE_MS = 20_000L
    private const val MIN_FREE_RAM_MB = 850L

    private val nativeReady: Boolean by lazy {
        runCatching {
            System.loadLibrary("si_llama")
            true
        }.onFailure { err ->
            runCatching { Log.e(TAG, "Failed to load libsi_llama.so: ${err.message}", err) }
        }.getOrDefault(false)
    }

    private val engineExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "si-personal-gguf").apply { isDaemon = true }
    }
    private val engineDispatcher = engineExecutor.asCoroutineDispatcher()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val seedCounter = AtomicInteger((System.currentTimeMillis() and 0xFFFF).toInt())

    private var nativeHandle: Long = 0L
    private var loadedPath: String? = null
    private var usesThinkingTemplate: Boolean = false
    private var idleUnloadJob: Job? = null

    @Volatile
    private var activeInferenceCount: Int = 0

    @Volatile
    private var lastInferenceFinishedElapsedMs: Long = 0L

    private val thinkBlockRegex = Regex("""(?is)<think>.*?</think>""")
    private val unclosedThinkRegex = Regex("""(?is)<think>.*$""")
    private val specialTagRegex = Regex("""<\|im_(?:start|end)\|>.*$""", RegexOption.DOT_MATCHES_ALL)

    private val _state = MutableStateFlow(PersonalReplyGgufUiState())
    val state: StateFlow<PersonalReplyGgufUiState> = _state.asStateFlow()

    private external fun nativeLoadModel(modelPath: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeUsesThinkingTemplate(handle: Long): Boolean
    private external fun nativeGenerateCandidatesBytes(
        handle: Long,
        prompt: String,
        numCandidates: Int,
        maxNewTokens: Int,
        temperature: Float,
        topP: Float,
        baseSeed: Int,
    ): Array<ByteArray>

    private external fun nativeFreeModel(handle: Long)

    fun modelFile(context: Context): File =
        File(File(context.applicationContext.filesDir, MODEL_DIR_NAME), MODEL_FILE_NAME)

    fun refreshState(context: Context) {
        val appCtx = context.applicationContext
        val prefs = IndexPreferences(appCtx)
        val file = modelFile(appCtx)
        val exists = file.isFile && file.length() > 1_000_000L
        _state.update { cur ->
            cur.copy(
                installed = exists,
                enabled = prefs.personalReplyGgufEnabled,
                fileName = if (exists) prefs.personalReplyGgufName.ifBlank { file.name } else "",
                sizeBytes = if (exists) file.length() else 0L,
                isLoadedInRam = nativeHandle != 0L,
            )
        }
    }

    fun isEnabledAndPresent(context: Context): Boolean {
        if (!nativeReady) return false
        val appCtx = context.applicationContext
        val prefs = IndexPreferences(appCtx)
        if (!prefs.personalReplyGgufEnabled) return false
        val file = modelFile(appCtx)
        return file.isFile && file.length() > 1_000_000L
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        IndexPreferences(appCtx).personalReplyGgufEnabled = enabled
        _state.update { it.copy(enabled = enabled) }
        if (!enabled) {
            unloadIfIdleAsync(respectGracePeriod = false)
        }
    }

    /**
     * Imports a user-selected `.gguf` file from Android's document picker into private app storage,
     * verifying the 4-byte `GGUF` magic header before committing.
     */
    suspend fun importModelFromUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (_state.value.isImporting) {
            return@withContext Result.failure(IllegalStateException("Import already in progress"))
        }

        val (displayName, reportedSize) = queryDisplayMeta(appCtx, uri)
        _state.update {
            it.copy(
                isImporting = true,
                importProgress = 0.01f,
                statusMessage = "Validating $displayName…",
            )
        }

        runCatching {
            val dir = File(appCtx.filesDir, MODEL_DIR_NAME).apply { mkdirs() }
            val tempFile = File(dir, "$MODEL_FILE_NAME.part")
            val targetFile = File(dir, MODEL_FILE_NAME)

            appCtx.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Unable to open selected file" }

                val header = ByteArray(4)
                val headerRead = input.read(header)
                val isGguf = headerRead == 4 &&
                    header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
                require(isGguf) { "Selected file is not a valid GGUF model" }

                FileOutputStream(tempFile).use { out ->
                    out.write(header, 0, 4)
                    val buffer = ByteArray(256 * 1024)
                    var copied = 4L
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        copied += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmit >= 120L) {
                            lastEmit = now
                            val frac = if (reportedSize > 0L) {
                                (copied.toFloat() / reportedSize.toFloat()).coerceIn(0.02f, 0.99f)
                            } else {
                                0.5f
                            }
                            _state.update {
                                it.copy(
                                    importProgress = frac,
                                    statusMessage = "Importing $displayName (${copied / (1024 * 1024)} MB)…",
                                )
                            }
                        }
                    }
                    out.flush()
                }
            }

            // Unload any previously loaded model before swapping the file on disk
            unloadLockedSuspend()
            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            val finalBytes = targetFile.length()
            val prefs = IndexPreferences(appCtx)
            prefs.personalReplyGgufName = displayName
            prefs.personalReplyGgufSizeBytes = finalBytes
            prefs.personalReplyGgufEnabled = true

            _state.update {
                it.copy(
                    installed = true,
                    enabled = true,
                    fileName = displayName,
                    sizeBytes = finalBytes,
                    isImporting = false,
                    importProgress = 1f,
                    isLoadedInRam = false,
                    statusMessage = "Ready · $displayName (${formatSizeLabel(finalBytes)})",
                )
            }
            displayName
        }.onFailure { err ->
            runCatching { File(File(appCtx.filesDir, MODEL_DIR_NAME), "$MODEL_FILE_NAME.part").delete() }
            _state.update {
                it.copy(
                    isImporting = false,
                    importProgress = 0f,
                    statusMessage = err.message ?: "Failed to import GGUF model",
                )
            }
        }
    }

    suspend fun removeModel(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        unloadLockedSuspend()
        runCatching { modelFile(appCtx).delete() }
        val prefs = IndexPreferences(appCtx)
        prefs.personalReplyGgufName = ""
        prefs.personalReplyGgufSizeBytes = 0L
        _state.update {
            PersonalReplyGgufUiState(
                installed = false,
                enabled = prefs.personalReplyGgufEnabled,
                statusMessage = "Removed personal model",
            )
        }
    }

    /**
     * Generates up to [numCandidates] distinct, natural smart replies in the user's exact texting
     * style from OpenNudge's `<conversation>` transcript (or raw incoming message).
     *
     * Returns `Pair(jsonArrayString, modelDisplayName)` on success, or `null` if unavailable.
     */
    suspend fun generateSuggestedRepliesJson(
        context: Context,
        transcript: String,
        numCandidates: Int = 3,
        temperature: Float = 0.60f,
        topP: Float = 0.85f,
    ): Pair<String, String>? {
        if (!isEnabledAndPresent(context)) return null
        val appCtx = context.applicationContext
        val file = modelFile(appCtx)
        val turns = parseConversationTranscript(transcript)
        if (turns.isEmpty()) return null

        idleUnloadJob?.cancel()
        activeInferenceCount += 1
        try {
            return mutex.withLock {
                withContext(engineDispatcher) {
                    val handle = ensureLoadedLocked(appCtx, file) ?: return@withContext null
                    val prompt = buildChatMlPrompt(turns, usesThinkingTemplate)
                    val startMs = SystemClock.elapsedRealtime()
                    val seed = seedCounter.addAndGet(31)
                    val rawByteCandidates = nativeGenerateCandidatesBytes(
                        handle = handle,
                        prompt = prompt,
                        numCandidates = (numCandidates + 1).coerceAtMost(5),
                        maxNewTokens = MAX_NEW_TOKENS,
                        temperature = temperature,
                        topP = topP,
                        baseSeed = seed,
                    )
                    val rawCandidates = rawByteCandidates.map { bytes ->
                        String(bytes, Charsets.UTF_8).replace("\uFFFD", "")
                    }
                    val elapsedMs = SystemClock.elapsedRealtime() - startMs

                    val distinct = cleanAndDeduplicate(rawCandidates, numCandidates)
                    if (distinct.isEmpty()) {
                        Log.w(TAG, "Personal GGUF returned 0 usable replies in ${elapsedMs}ms")
                        return@withContext null
                    }

                    val jsonArr = JSONArray()
                    distinct.forEach { jsonArr.put(it) }
                    val displayName = IndexPreferences(appCtx).personalReplyGgufName
                        .removeSuffix(".gguf")
                        .ifBlank { "Personal GGUF" }
                    Log.i(TAG, "Generated ${distinct.size} personal replies in ${elapsedMs}ms via $displayName")
                    jsonArr.toString() to "Personal · $displayName"
                }
            }
        } catch (err: Throwable) {
            Log.e(TAG, "Personal GGUF inference error: ${err.message}", err)
            return null
        } finally {
            lastInferenceFinishedElapsedMs = SystemClock.elapsedRealtime()
            activeInferenceCount = (activeInferenceCount - 1).coerceAtLeast(0)
            scheduleIdleUnload()
        }
    }

    fun unloadIfIdleAsync(respectGracePeriod: Boolean = true) {
        lifecycleScope.launch {
            if (activeInferenceCount > 0) return@launch
            if (respectGracePeriod) {
                val sinceLast = SystemClock.elapsedRealtime() - lastInferenceFinishedElapsedMs
                if (lastInferenceFinishedElapsedMs > 0L && sinceLast < TRIM_GRACE_MS) {
                    return@launch
                }
            }
            unloadLockedSuspend()
        }
    }

    private suspend fun unloadLockedSuspend() {
        mutex.withLock {
            withContext(engineDispatcher) {
                closeLocked()
            }
        }
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = lifecycleScope.launch {
            delay(IDLE_UNLOAD_MS)
            if (activeInferenceCount == 0) {
                unloadLockedSuspend()
            }
        }
    }

    private fun ensureLoadedLocked(context: Context, file: File): Long? {
        if (nativeHandle != 0L && loadedPath == file.absolutePath) {
            return nativeHandle
        }
        closeLocked()

        // Ensure heavy LiteRT-LM models aren't sitting in RAM alongside the keyboard GGUF
        LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = false)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val availMb = mi.availMem / (1024L * 1024L)
            if (mi.lowMemory || availMb < MIN_FREE_RAM_MB) {
                Log.w(TAG, "Skipping personal GGUF load due to low RAM (${availMb}MB < ${MIN_FREE_RAM_MB}MB)")
                return null
            }
        }

        val cpuCores = Runtime.getRuntime().availableProcessors()
        val threads = (cpuCores - 2).coerceIn(4, 6)
        val t0 = SystemClock.elapsedRealtime()
        val handle = nativeLoadModel(file.absolutePath, MAX_CTX_TOKENS, threads)
        if (handle == 0L) {
            Log.e(TAG, "Failed to initialize native llama.cpp model at ${file.absolutePath}")
            return null
        }

        nativeHandle = handle
        loadedPath = file.absolutePath
        usesThinkingTemplate = nativeUsesThinkingTemplate(handle)
        val elapsedMs = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "Loaded personal GGUF in ${elapsedMs}ms (threads=$threads, thinkingTmpl=$usesThinkingTemplate)")
        _state.update { it.copy(isLoadedInRam = true) }
        return handle
    }

    private fun closeLocked() {
        val h = nativeHandle
        nativeHandle = 0L
        loadedPath = null
        usesThinkingTemplate = false
        if (h != 0L) {
            runCatching { nativeFreeModel(h) }
        }
        _state.update { it.copy(isLoadedInRam = false) }
    }

    /**
     * Parses OpenNudge's `<conversation>` transcript into chronological `(role, content)` ChatML
     * turns, taking up to the last 3 turns (2 prior turns + latest incoming message) and ensuring
     * the sequence starts with `user` and ends with `user`.
     */
    internal fun parseConversationTranscript(transcript: String): List<Pair<String, String>> {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) return emptyList()

        val body = run {
            val s = trimmed.indexOf("<conversation>")
            val e = trimmed.lastIndexOf("</conversation>")
            if (s >= 0 && e > s) {
                trimmed.substring(s + "<conversation>".length, e).trim()
            } else {
                trimmed
            }
        }

        val parsed = ArrayList<Pair<String, String>>()
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("Chat:", ignoreCase = true)) continue

            val colonIdx = line.indexOf(": ")
            val (role, content) = if (colonIdx in 1..28) {
                val speaker = line.substring(0, colonIdx).trim()
                val text = line.substring(colonIdx + 2).trim()
                val r = if (speaker.equals("Me", ignoreCase = true)) "assistant" else "user"
                r to text
            } else {
                "user" to line
            }
            if (content.isEmpty()) continue

            if (parsed.isNotEmpty() && parsed.last().first == role) {
                val prev = parsed.removeAt(parsed.lastIndex)
                parsed.add(role to "${prev.second}\n$content")
            } else {
                parsed.add(role to content)
            }
        }

        // Keep at most 2 prior turns + latest incoming turn (3 messages total) matching training
        val recent = ArrayList(parsed.takeLast(3))
        while (recent.isNotEmpty() && recent.first().first != "user") {
            recent.removeAt(0)
        }
        while (recent.isNotEmpty() && recent.last().first != "user") {
            recent.removeAt(recent.lastIndex)
        }
        return recent
    }

    internal fun buildChatMlPrompt(
        turns: List<Pair<String, String>>,
        withEmptyThinkingStub: Boolean,
    ): String = buildString {
        append("<|im_start|>system\n")
        append(SYSTEM_PROMPT)
        append("<|im_end|>\n")
        for ((role, content) in turns) {
            append("<|im_start|>").append(role).append('\n')
            append(content.take(400))
            append("<|im_end|>\n")
        }
        append("<|im_start|>assistant\n")
        if (withEmptyThinkingStub) {
            // Exact match to Qwen3 apply_chat_template(..., enable_thinking=False)
            append("<think>\n\n</think>\n\n")
        }
    }

    internal fun cleanAndDeduplicate(rawList: List<String>, maxCount: Int): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>(maxCount)
        for (raw in rawList) {
            val cleaned = raw
                .replace(thinkBlockRegex, "")
                .replace(unclosedThinkRegex, "")
                .replace(specialTagRegex, "")
                .replace("\r\n", "\n")
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .replace(Regex("[ \t]+"), " ")
                .trim()
            if (cleaned.isEmpty() || cleaned.length > MAX_REPLY_CHARS) continue
            val norm = cleaned.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
            if (seen.add(norm)) {
                out.add(cleaned)
                if (out.size >= maxCount) break
            }
        }
        return out
    }

    private fun queryDisplayMeta(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: MODEL_FILE_NAME
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) c.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    fun formatSizeLabel(bytes: Long): String {
        if (bytes <= 0L) return ""
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) {
            String.format(Locale.US, "%.2f GB", gb)
        } else {
            String.format(Locale.US, "%d MB", bytes / (1024L * 1024L))
        }
    }
}
