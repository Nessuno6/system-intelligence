package com.nessuno6.systemintelligence.npu

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.embedding.EmbeddingGeneration
import com.google.mlkit.genai.prompt.Generation
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect

data class ModelDownloadPlan(
    val allReady: Boolean = true,
    val needsDownload: Boolean = false,
    val pendingModels: List<String> = emptyList(),
    val estimatedSizeMb: Int = 0,
    val estimatedDownloadMs: Long = 0L,
    val networkLabel: String = "Wi-Fi",
    val summaryText: String = "All on-device models ready",
)

/**
 * Checks which on-device AI models still need downloading during first setup
 * (EmbeddingGemma + Gemini Nano via AICore; MobileFaceNet is bundled in APK)
 * and estimates download time using the device's live network link speed.
 */
object ModelSetupEstimator {

    private const val EMBEDDING_GEMMA_MB = 180
    private const val GEMINI_NANO_MB = 1450

    suspend fun inspect(context: Context): ModelDownloadPlan {
        val arcFaceNeedsDownload = !ArcFaceEngine.isDownloaded(context)
        var embedNeedsDownload = false
        var promptNeedsDownload = false

        try {
            val models = EmbeddingGeneration.getEmbeddingModels()
            val primary = models.firstOrNull()
            models.filter { it !== primary }.forEach { runCatching { it.close() } }
            if (primary != null) {
                try {
                    val status = primary.checkStatus()
                    if (status == FeatureStatus.DOWNLOADABLE || status == FeatureStatus.DOWNLOADING) {
                        embedNeedsDownload = true
                    }
                } finally {
                    runCatching { primary.close() }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // AICore unavailable — no download needed
        }

        try {
            val client = Generation.getClient()
            try {
                val promptStatus = client.checkStatus()
                if (promptStatus == FeatureStatus.DOWNLOADABLE || promptStatus == FeatureStatus.DOWNLOADING) {
                    promptNeedsDownload = true
                }
            } finally {
                runCatching { client.close() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Prompt API unavailable
        }

        val pending = buildList {
            if (arcFaceNeedsDownload) add("ArcFace R50 Face ID (~${ArcFaceEngine.MODEL_SIZE_MB} MB)")
            if (embedNeedsDownload) add("Semantic Search (~${EMBEDDING_GEMMA_MB} MB)")
            if (promptNeedsDownload) add("File Summaries (~${GEMINI_NANO_MB} MB)")
        }
        val totalMb = (if (arcFaceNeedsDownload) ArcFaceEngine.MODEL_SIZE_MB else 0) +
            (if (embedNeedsDownload) EMBEDDING_GEMMA_MB else 0) +
            (if (promptNeedsDownload) GEMINI_NANO_MB else 0)

        val (netLabel, mbps) = estimateNetworkMbps(context)
        val downloadMs = if (totalMb > 0) {
            // Conservative 55% of reported link speed for real-world throughput
            val effectiveMbps = (mbps * 0.55).coerceIn(5.0, 250.0)
            ((totalMb * 8.0) / effectiveMbps * 1000.0).toLong()
        } else {
            0L
        }

        return if (pending.isEmpty()) {
            ModelDownloadPlan(
                allReady = true,
                needsDownload = false,
                networkLabel = netLabel,
                summaryText = "All on-device models ready (ArcFace R50 512d + Search)",
            )
        } else {
            val eta = IndexEstimator.formatDuration(downloadMs)
            ModelDownloadPlan(
                allReady = false,
                needsDownload = true,
                pendingModels = pending,
                estimatedSizeMb = totalMb,
                estimatedDownloadMs = downloadMs,
                networkLabel = netLabel,
                summaryText = "~$eta on $netLabel (~$totalMb MB) • ${pending.joinToString(" + ")}",
            )
        }
    }

    suspend fun downloadAllPending(
        context: Context,
        onProgress: (Float?, String) -> Unit,
    ): Boolean {
        var arcFaceJustDownloaded = false
        if (!ArcFaceEngine.isDownloaded(context)) {
            arcFaceJustDownloaded = ArcFaceEngine.downloadModel(context, onProgress)
        }
        try {
            val models = EmbeddingGeneration.getEmbeddingModels()
            val primary = models.firstOrNull()
            models.filter { it !== primary }.forEach { runCatching { it.close() } }
            if (primary != null) {
                try {
                    val status = primary.checkStatus()
                    if (status == FeatureStatus.DOWNLOADABLE || status == FeatureStatus.DOWNLOADING) {
                        onProgress(null, "Downloading Semantic Search model...")
                        primary.download().collect { ds ->
                            when (ds) {
                                is DownloadStatus.DownloadProgress -> {
                                    val p = (ds.totalBytesDownloaded.toFloat() / (EMBEDDING_GEMMA_MB * 1024f * 1024f))
                                        .coerceIn(0.02f, 0.99f)
                                    onProgress(p, "Downloading Semantic Search model...")
                                }
                                else -> Unit
                            }
                        }
                    }
                } finally {
                    runCatching { primary.close() }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort
        }

        try {
            val client = Generation.getClient()
            try {
                val promptStatus = client.checkStatus()
                if (promptStatus == FeatureStatus.DOWNLOADABLE || promptStatus == FeatureStatus.DOWNLOADING) {
                    onProgress(null, "Downloading File Summaries model...")
                    client.download().collect { ds ->
                        when (ds) {
                            is DownloadStatus.DownloadProgress -> {
                                val p = (ds.totalBytesDownloaded.toFloat() / (GEMINI_NANO_MB * 1024f * 1024f))
                                    .coerceIn(0.02f, 0.99f)
                                onProgress(p, "Downloading File Summaries model...")
                            }
                            else -> Unit
                        }
                    }
                }
            } finally {
                runCatching { client.close() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort
        }
        return arcFaceJustDownloaded
    }

    private fun estimateNetworkMbps(context: Context): Pair<String, Double> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "Wi-Fi" to 60.0
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Wi-Fi" to 50.0
        val label = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            else -> "Network"
        }
        val downKbps = caps.linkDownstreamBandwidthKbps
        val mbps = if (downKbps > 0) (downKbps / 1000.0).coerceIn(5.0, 500.0) else 50.0
        return label to mbps
    }
}
