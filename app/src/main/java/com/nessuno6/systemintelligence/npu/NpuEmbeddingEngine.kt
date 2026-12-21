package com.nessuno6.systemintelligence.npu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.embedding.Content
import com.google.mlkit.genai.embedding.EmbeddingGeneration
import com.google.mlkit.genai.embedding.EmbeddingModel
import com.google.mlkit.genai.embedding.EmbeddingRequest
import com.google.mlkit.genai.embedding.EmbeddingResult
import com.google.mlkit.genai.embedding.ImagePart
import com.google.mlkit.genai.embedding.Modality
import com.google.mlkit.genai.embedding.TaskConfig
import com.google.mlkit.genai.embedding.TextPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.time.Duration

data class EmbeddingStatus(
    val available: Boolean,
    val statusLabel: String,
    val modelSignature: String = "",
    val outputDimension: Int = 0,
    val supportsImages: Boolean = false,
    val isDeprecated: Boolean = false,
)

/**
 * Manages the on-device ML Kit GenAI EmbeddingGemma handle running on AICore
 * (accelerated by Qualcomm Hexagon NPU / MediaTek APU NPU on supported devices).
 */
class NpuEmbeddingEngine(private val context: Context) : AutoCloseable {

    private var model: EmbeddingModel? = null
    private var requestedOutputDim: Int? = null
    private var supportsImages: Boolean = false
    private var modelSignature: String = ""

    suspend fun probeStatus(): EmbeddingStatus {
        return try {
            val models = EmbeddingGeneration.getEmbeddingModels()
            val selected = selectPreferred(models)
            models.filter { it !== selected }.forEach { runCatching { it.close() } }
            if (selected == null) {
                return EmbeddingStatus(
                    available = false,
                    statusLabel = "AICore EmbeddingGemma unavailable (FTS5 fallback active)",
                )
            }
            try {
                val status = selected.checkStatus()
                val meta = runCatching { selected.getMetadata() }.getOrNull()
                val supportedDims = meta?.supportedOutputDimensions.orEmpty()
                val chosenDim = chooseMrlDimension(supportedDims) ?: supportedDims.firstOrNull() ?: 768
                val hasImg = meta?.supportedModalities?.contains(Modality.IMAGE) == true
                val deprecated = runCatching { selected.isDeprecated() }.getOrDefault(false)
                val sig = runCatching { selected.getModelSignature() }.getOrDefault("")

                val label = when (status) {
                    FeatureStatus.AVAILABLE -> "Ready on NPU ($sig)"
                    FeatureStatus.DOWNLOADABLE -> "Downloadable via AICore"
                    FeatureStatus.DOWNLOADING -> "Downloading via AICore..."
                    else -> "Unavailable on this device (FTS5 fallback)"
                }
                EmbeddingStatus(
                    available = status == FeatureStatus.AVAILABLE || status == FeatureStatus.DOWNLOADABLE,
                    statusLabel = label,
                    modelSignature = sig,
                    outputDimension = chosenDim,
                    supportsImages = hasImg,
                    isDeprecated = deprecated,
                )
            } finally {
                runCatching { selected.close() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Embedding probe failed", t)
            EmbeddingStatus(
                available = false,
                statusLabel = "AICore unavailable (FTS5 keyword search active)",
            )
        }
    }

    /**
     * Acquires and warms up the EmbeddingGemma handle. Returns null if AICore is unavailable.
     */
    suspend fun acquireReady(): EmbeddingStatus? {
        close()
        return try {
            val models = EmbeddingGeneration.getEmbeddingModels()
            val selected = selectPreferred(models)
            models.filter { it !== selected }.forEach { runCatching { it.close() } }
            if (selected == null) return null

            val ready = try {
                when (selected.checkStatus()) {
                    FeatureStatus.UNAVAILABLE -> {
                        selected.close()
                        null
                    }
                    FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                        selected.download().collect()
                        selected.warmup()
                        selected
                    }
                    FeatureStatus.AVAILABLE -> {
                        selected.warmup()
                        selected
                    }
                    else -> {
                        selected.close()
                        null
                    }
                }
            } catch (ce: CancellationException) {
                runCatching { selected.close() }
                throw ce
            } catch (t: Throwable) {
                runCatching { selected.close() }
                Log.w(TAG, "Failed to ready EmbeddingGemma", t)
                null
            } ?: return null

            model = ready
            val meta = runCatching { ready.getMetadata() }.getOrNull()
            val supportedDims = meta?.supportedOutputDimensions.orEmpty()
            // Full native resolution (768-dim on embedding_gemma_v2) for maximum accuracy instead of MRL truncation
            requestedOutputDim = null
            supportsImages = meta?.supportedModalities?.contains(Modality.IMAGE) == true
            modelSignature = runCatching { ready.getModelSignature() }.getOrDefault("")
            val deprecated = runCatching { ready.isDeprecated() }.getOrDefault(false)

            EmbeddingStatus(
                available = true,
                statusLabel = "Full-resolution NPU ($modelSignature • ${supportedDims.maxOrNull() ?: 768}d)",
                modelSignature = modelSignature,
                outputDimension = supportedDims.maxOrNull() ?: 768,
                supportsImages = supportsImages,
                isDeprecated = deprecated,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "acquireReady error", t)
            null
        }
    }

    suspend fun embedDocument(text: String, title: String?, imageUri: Uri? = null): Pair<FloatArray, String>? {
        val active = model ?: return null
        val task = TaskConfig.RetrievalDocument(title = title?.takeIf { it.isNotBlank() })

        return executeWithQuotaBackoff {
            val result = if (imageUri != null && supportsImages) {
                val bitmap = runCatching { decodeBoundedBitmap(context, imageUri, 1280) }.getOrNull()
                if (bitmap != null) {
                    try {
                        ImagePart(bitmap).use { part ->
                            embedWithBackoff(active, text, task, imagePart = part, outputDimension = requestedOutputDim)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                } else {
                    embedWithBackoff(active, text, task, imagePart = null, outputDimension = requestedOutputDim)
                }
            } else {
                embedWithBackoff(active, text, task, imagePart = null, outputDimension = requestedOutputDim)
            }
            result.embedding.vector to result.modelSignature
        }
    }

    /**
     * Generates a deep neural face embedding on the NPU when multimodal image input is supported.
     */
    suspend fun embedFaceCrop(faceBitmap: Bitmap): FloatArray? {
        val active = model ?: return null
        if (!supportsImages) return null
        return executeWithQuotaBackoff {
            ImagePart(faceBitmap).use { part ->
                val result = embedWithBackoff(
                    model = active,
                    rawText = "face portrait identity",
                    taskConfig = TaskConfig.SemanticSimilarity(),
                    imagePart = part,
                    outputDimension = requestedOutputDim,
                )
                result.embedding.vector
            }
        }
    }

    suspend fun embedQuery(query: String): Pair<FloatArray, String>? {
        val active = model ?: return null
        return executeWithQuotaBackoff {
            val result = embedWithBackoff(
                model = active,
                rawText = query,
                taskConfig = TaskConfig.RetrievalQuery(),
                imagePart = null,
                outputDimension = requestedOutputDim,
            )
            result.embedding.vector to result.modelSignature
        }
    }

    override fun close() {
        model?.let { runCatching { it.close() } }
        model = null
    }

    private suspend fun <T> executeWithQuotaBackoff(block: suspend () -> T): T? {
        var attempt = 0
        while (attempt < 3) {
            try {
                return block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: GenAiException) {
                when (e.errorCode) {
                    GenAiException.ErrorCode.BUSY -> {
                        val waitMs = e.retryDelay?.toMillis()?.takeIf { it > 0L } ?: (500L shl attempt)
                        delay(waitMs.coerceAtMost(10_000L))
                        attempt++
                    }
                    GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> {
                        val wait = e.retryDelay?.takeIf { !it.isZero } ?: Duration.ofHours(1)
                        Log.w(TAG, "AICore battery quota reached; pausing embeddings for ${wait.toMinutes()}m")
                        throw QuotaPausedException(wait)
                    }
                    else -> {
                        Log.w(TAG, "Embedding GenAiException code=${e.errorCode}", e)
                        return null
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Embedding unexpected error", t)
                return null
            }
        }
        return null
    }

    class QuotaPausedException(val retryAfter: Duration) : Exception("AICore quota reached")

    companion object {
        private const val TAG = "NpuEmbeddingEngine"
        private val PREFERRED_SIGNATURES = listOf("embedding_gemma_v2", "embedding_gemma_v1")
        private const val TARGET_MRL_DIM = 256

        private suspend fun selectPreferred(models: List<EmbeddingModel>): EmbeddingModel? {
            return PREFERRED_SIGNATURES.firstNotNullOfOrNull { target ->
                models.firstOrNull { runCatching { target in it.getModelSignature() }.getOrDefault(false) }
            } ?: models.firstOrNull()
        }

        private fun chooseMrlDimension(supported: List<Int>): Int? {
            // Return null to use full native resolution (768-dim) for maximum semantic accuracy
            return null
        }

        fun truncateSurrogateSafe(text: String, maxChars: Int): String {
            if (text.length <= maxChars) return text
            var end = maxChars.coerceAtLeast(0)
            if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
                end -= 1
            }
            return text.substring(0, end).trimEnd()
        }

        private suspend fun embedWithBackoff(
            model: EmbeddingModel,
            rawText: String,
            taskConfig: TaskConfig,
            imagePart: ImagePart?,
            outputDimension: Int?,
            maxRetries: Int = 4,
        ): EmbeddingResult {
            val rawLimit = runCatching { model.getTokenLimit() }.getOrDefault(256)
            val hasNoLimit = rawLimit == Int.MAX_VALUE
            val limit = rawLimit.takeIf { it > 0 && !hasNoLimit } ?: 256
            var candidate = if (hasNoLimit) {
                rawText.trim()
            } else {
                val textBudget = if (imagePart != null) (limit - 140).coerceAtLeast(16) else limit
                truncateSurrogateSafe(rawText.trim(), textBudget * 4)
            }

            fun buildRequest(text: String): EmbeddingRequest {
                val parts = listOfNotNull(imagePart, text.takeIf { it.isNotEmpty() }?.let { TextPart(it) })
                return EmbeddingRequest.Builder(Content(parts))
                    .setTaskConfig(taskConfig)
                    .setOutputDimension(outputDimension)
                    .build()
            }

            var budgetConfirmed = false
            if (!hasNoLimit) {
                while (candidate.length > 32) {
                    val fits = try {
                        model.countTokens(buildRequest(candidate)).totalTokens <= limit
                    } catch (e: GenAiException) {
                        if (e.errorCode == GenAiException.ErrorCode.NOT_SUPPORTED) break
                        throw e
                    }
                    if (fits) {
                        budgetConfirmed = true
                        break
                    }
                    candidate = truncateSurrogateSafe(candidate, (candidate.length * 3) / 4)
                }
            }

            repeat(maxRetries) {
                try {
                    return model.generateEmbedding(buildRequest(candidate))
                } catch (e: GenAiException) {
                    if (
                        e.errorCode != GenAiException.ErrorCode.REQUEST_TOO_LARGE ||
                        budgetConfirmed ||
                        candidate.length <= 32
                    ) {
                        throw e
                    }
                    candidate = truncateSurrogateSafe(candidate, (candidate.length * 3) / 4)
                }
            }
            return model.generateEmbedding(buildRequest(candidate))
        }

        private suspend fun decodeBoundedBitmap(
            context: Context,
            imageUri: Uri,
            maxDimensionPx: Int = 768,
        ): Bitmap = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(imageUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDimensionPx ||
                bounds.outHeight / sampleSize > maxDimensionPx
            ) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = context.contentResolver.openInputStream(imageUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            }
            requireNotNull(bitmap) { "Unable to decode bitmap from $imageUri" }
        }
    }
}
