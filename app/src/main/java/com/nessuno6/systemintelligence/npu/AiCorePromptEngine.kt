package com.nessuno6.systemintelligence.npu

import android.graphics.Bitmap
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AiCorePromptState(
    val featureStatus: Int = FeatureStatus.UNAVAILABLE,
    val label: String = "Checking…",
    val isReady: Boolean = false,
    val isDownloadable: Boolean = false,
    val isDownloading: Boolean = false,
)

/**
 * On-demand on-device Gemini Nano engine backed by Android AICore (ML Kit GenAI Prompt API).
 * Runs in AICore's system NPU service with zero app-process weight overhead.
 */
object AiCorePromptEngine {

    private val mutex = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: GenerativeModel? = null
    private var idleCloseJob: Job? = null
    @Volatile
    private var activeCalls: Int = 0
    private const val IDLE_CLOSE_MS = 15_000L

    private fun getOrCreateClient(): GenerativeModel {
        idleCloseJob?.cancel()
        idleCloseJob = null
        return client ?: Generation.getClient().also { client = it }
    }

    private fun scheduleIdleClose() {
        idleCloseJob?.cancel()
        idleCloseJob = idleScope.launch {
            delay(IDLE_CLOSE_MS)
            if (activeCalls == 0) {
                mutex.withLock {
                    if (activeCalls == 0) {
                        closeLocked()
                    }
                }
            }
        }
    }

    private fun closeLocked() {
        val current = client
        client = null
        if (current != null) {
            runCatching { current.close() }
        }
    }

    suspend fun inspectStatus(): AiCorePromptState = mutex.withLock {
        runCatching {
            val status = getOrCreateClient().checkStatus()
            when (status) {
                FeatureStatus.AVAILABLE -> AiCorePromptState(
                    featureStatus = status,
                    label = "Ready",
                    isReady = true,
                )
                FeatureStatus.DOWNLOADABLE -> AiCorePromptState(
                    featureStatus = status,
                    label = "Available to download",
                    isDownloadable = true,
                )
                FeatureStatus.DOWNLOADING -> AiCorePromptState(
                    featureStatus = status,
                    label = "Downloading…",
                    isDownloading = true,
                )
                else -> AiCorePromptState(
                    featureStatus = FeatureStatus.UNAVAILABLE,
                    label = "Unavailable",
                )
            }
        }.getOrElse {
            AiCorePromptState(
                featureStatus = FeatureStatus.UNAVAILABLE,
                label = "Unavailable",
            )
        }.also {
            scheduleIdleClose()
        }
    }

    suspend fun downloadIfNeeded(onBytesProgress: (Long) -> Unit = {}): Result<Unit> = mutex.withLock {
        try {
            val model = getOrCreateClient()
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> return Result.success(Unit)
                FeatureStatus.UNAVAILABLE -> return Result.failure(IllegalStateException("AICore unavailable on this device"))
                else -> Unit
            }
            var failed: Throwable? = null
            model.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadProgress -> onBytesProgress(status.totalBytesDownloaded)
                    is DownloadStatus.DownloadFailed -> failed = status.e
                    else -> Unit
                }
            }
            failed?.let { Result.failure(it) } ?: Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun generate(
        systemInstruction: String,
        prompt: String,
        maxOutputTokens: Int = 512,
    ): Result<String> {
        activeCalls++
        return try {
            mutex.withLock {
                try {
                    val model = getOrCreateClient()
                    val status = model.checkStatus()
                    if (status != FeatureStatus.AVAILABLE) {
                        val msg = when (status) {
                            FeatureStatus.DOWNLOADABLE -> "AICore model not downloaded yet"
                            FeatureStatus.DOWNLOADING -> "AICore model is downloading"
                            else -> "AICore unavailable on this device"
                        }
                        return@withLock Result.failure(IllegalStateException(msg))
                    }
                    val fullPrompt = buildString {
                        if (systemInstruction.isNotBlank()) {
                            appendLine(systemInstruction.trim())
                            appendLine()
                        }
                        append(prompt.trim())
                    }
                    val response = model.generateContent(
                        generateContentRequest(TextPart(fullPrompt)) {
                            temperature = 0.1f
                            topK = 10
                            candidateCount = 1
                            this.maxOutputTokens = maxOutputTokens
                        },
                    )
                    val text = response.candidates.firstOrNull()?.text?.trim().orEmpty()
                    if (text.isBlank()) {
                        Result.failure(IllegalStateException("AICore returned an empty response"))
                    } else {
                        Result.success(text)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
        } finally {
            activeCalls = (activeCalls - 1).coerceAtLeast(0)
            if (activeCalls == 0) scheduleIdleClose()
        }
    }

    /**
     * Runs multimodal image + text inference on AICore Gemini Nano when supported,
     * falling back cleanly to text-only inference if the device's AICore image pipeline rejects it.
     */
    suspend fun generateWithImage(
        bitmap: Bitmap,
        systemInstruction: String,
        prompt: String,
        maxOutputTokens: Int = 512,
    ): Result<String> {
        activeCalls++
        val multimodal = try {
            mutex.withLock {
                try {
                    val model = getOrCreateClient()
                    val status = model.checkStatus()
                    if (status != FeatureStatus.AVAILABLE) {
                        val msg = when (status) {
                            FeatureStatus.DOWNLOADABLE -> "AICore model not downloaded yet"
                            FeatureStatus.DOWNLOADING -> "AICore model is downloading"
                            else -> "AICore unavailable on this device"
                        }
                        return@withLock Result.failure(IllegalStateException(msg))
                    }
                    val fullPrompt = buildString {
                        if (systemInstruction.isNotBlank()) {
                            appendLine(systemInstruction.trim())
                            appendLine()
                        }
                        append(prompt.trim())
                    }
                    val response = model.generateContent(
                        generateContentRequest(ImagePart(bitmap), TextPart(fullPrompt)) {
                            temperature = 0.15f
                            topK = 10
                            candidateCount = 1
                            this.maxOutputTokens = maxOutputTokens
                        },
                    )
                    val text = response.candidates.firstOrNull()?.text?.trim().orEmpty()
                    if (text.isBlank()) {
                        Result.failure(IllegalStateException("AICore multimodal returned empty response"))
                    } else {
                        Result.success(text)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
        } finally {
            activeCalls = (activeCalls - 1).coerceAtLeast(0)
            if (activeCalls == 0) scheduleIdleClose()
        }
        return if (multimodal.isSuccess) {
            multimodal
        } else {
            generate(systemInstruction, prompt, maxOutputTokens)
        }
    }

    fun closeIfIdleAsync() {
        if (activeCalls > 0) return
        idleCloseJob?.cancel()
        idleCloseJob = null
        idleScope.launch {
            mutex.withLock {
                if (activeCalls == 0) {
                    closeLocked()
                }
            }
        }
    }

    fun close() {
        closeIfIdleAsync()
    }
}
