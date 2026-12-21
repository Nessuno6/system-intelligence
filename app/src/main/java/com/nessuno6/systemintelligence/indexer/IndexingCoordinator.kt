package com.nessuno6.systemintelligence.indexer

import android.content.Context
import android.net.Uri
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.npu.NpuAccelerator
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class IndexingProgress(
    val isRunning: Boolean = false,
    val phase: String = "Idle",
    val itemsScanned: Int = 0,
    val embeddingsGenerated: Int = 0,
    val estimatedRemainingMs: Long? = null,
)

/**
 * Coordinates incremental scanning across all enabled data sources followed by
 * Qualcomm/MediaTek NPU semantic embedding generation via AICore EmbeddingGemma.
 */
object IndexingCoordinator {

    private val _progress = MutableStateFlow(IndexingProgress())
    val progress: StateFlow<IndexingProgress> = _progress.asStateFlow()

    suspend fun runFullIndex(
        context: Context,
        trigger: String,
        shouldContinue: () -> Boolean,
    ): IndexingProgress {
        if (_progress.value.isRunning) return _progress.value

        val appCtx = context.applicationContext
        val db = IndexDatabase.getInstance(appCtx)
        val prefs = IndexPreferences(appCtx)
        val npuInfo = NpuAccelerator.detect()
        val startedAt = System.currentTimeMillis()
        var totalScanned = 0
        var totalEmbedded = 0
        var status = "Completed"

        _progress.value = IndexingProgress(isRunning = true, phase = "Starting scan...")

        try {
            if (prefs.indexPhotosVideos && shouldContinue()) {
                _progress.value = _progress.value.copy(phase = "Scanning photos, EXIF & OCR...")
                val photoStart = System.currentTimeMillis()
                val photoCount = PhotoVideoIndexer(appCtx, db).indexAll(
                    enableOcr = prefs.enablePhotoOcr,
                    shouldContinue = shouldContinue,
                ) { msg ->
                    _progress.value = _progress.value.copy(phase = msg, itemsScanned = totalScanned)
                }
                val photoElapsed = System.currentTimeMillis() - photoStart
                if (photoCount > 0) {
                    if (prefs.enablePhotoOcr) {
                        prefs.measuredMsPerPhotoOcr = prefs.updateTimingEma(prefs.measuredMsPerPhotoOcr, photoElapsed, photoCount)
                    } else {
                        prefs.measuredMsPerPhotoNoOcr = prefs.updateTimingEma(prefs.measuredMsPerPhotoNoOcr, photoElapsed, photoCount)
                    }
                    prefs.measuredSampleCount += photoCount
                }
                totalScanned += photoCount
            }

            if (prefs.indexFilesDocs && shouldContinue()) {
                _progress.value = _progress.value.copy(phase = "Scanning files & documents...", itemsScanned = totalScanned)
                val fileStart = System.currentTimeMillis()
                val fileCount = FileDocumentIndexer(appCtx, db).indexAll(
                    shouldContinue = shouldContinue,
                ) { msg ->
                    _progress.value = _progress.value.copy(phase = msg, itemsScanned = totalScanned)
                }
                val fileElapsed = System.currentTimeMillis() - fileStart
                if (fileCount > 0) {
                    prefs.measuredMsPerFile = prefs.updateTimingEma(prefs.measuredMsPerFile, fileElapsed, fileCount)
                    prefs.measuredSampleCount += fileCount
                }
                totalScanned += fileCount
            }

            if (prefs.indexAppsContacts && shouldContinue()) {
                _progress.value = _progress.value.copy(phase = "Scanning apps & contacts...", itemsScanned = totalScanned)
                totalScanned += AppContactIndexer(appCtx, db).indexAll(
                    shouldContinue = shouldContinue,
                ) { msg ->
                    _progress.value = _progress.value.copy(phase = msg, itemsScanned = totalScanned)
                }
            }

            if (prefs.indexNotificationsCalendar && shouldContinue()) {
                _progress.value = _progress.value.copy(phase = "Scanning calendar events...", itemsScanned = totalScanned)
                totalScanned += CalendarIndexer(appCtx, db).indexAll(shouldContinue)
            }

            if (prefs.enableNpuEmbeddings && shouldContinue()) {
                _progress.value = _progress.value.copy(
                    phase = "Warming up ${npuInfo.vendor.displayName}...",
                    itemsScanned = totalScanned,
                )
                NpuEmbeddingEngine(appCtx).use { engine ->
                    val embStatus = engine.acquireReady()
                    if (embStatus != null && embStatus.available) {
                        if (embStatus.isDeprecated) {
                            db.clearAllEmbeddings()
                        } else if (
                            prefs.activeModelSignature != embStatus.modelSignature ||
                            prefs.activeEmbeddingDim != embStatus.outputDimension
                        ) {
                            db.clearStaleEmbeddings(embStatus.modelSignature, embStatus.outputDimension)
                            prefs.activeModelSignature = embStatus.modelSignature
                            prefs.activeEmbeddingDim = embStatus.outputDimension
                        }

                        val pending = db.getItemsNeedingEmbeddings(limit = 300)
                        val embedBatchStart = System.currentTimeMillis()
                        for ((idx, item) in pending.withIndex()) {
                            if (!shouldContinue()) {
                                status = "Paused (unplugged or outside night window)"
                                break
                            }
                            val textForEmbedding = buildString {
                                append(item.title)
                                if (item.subtitle.isNotBlank()) append(". ").append(item.subtitle)
                                if (item.bodyText.isNotBlank()) append("\n").append(item.bodyText)
                                if (item.tags.isNotBlank()) append("\n").append(item.tags)
                            }
                            val imgUri = if (item.type == IndexedType.PHOTO && item.uri.isNotBlank()) {
                                runCatching { Uri.parse(item.uri) }.getOrNull()
                            } else {
                                null
                            }

                            try {
                                val res = engine.embedDocument(textForEmbedding, item.title, imgUri)
                                if (res != null) {
                                    val (vec, sig) = res
                                    db.updateEmbedding(item.id, vec, vec.size, sig)
                                    if (prefs.activeModelSignature != sig || prefs.activeEmbeddingDim != vec.size) {
                                        prefs.activeModelSignature = sig
                                        prefs.activeEmbeddingDim = vec.size
                                    }
                                    totalEmbedded++
                                }
                            } catch (qp: NpuEmbeddingEngine.QuotaPausedException) {
                                status = "Paused (AICore quota reached; will resume next window)"
                                break
                            }

                            if ((idx + 1) % 10 == 0 || idx == pending.lastIndex) {
                                val elapsed = (System.currentTimeMillis() - embedBatchStart).coerceAtLeast(1L)
                                val done = (idx + 1).coerceAtLeast(1)
                                val remaining = (pending.size - done).coerceAtLeast(0)
                                val liveEtaMs = (elapsed.toDouble() / done * remaining).toLong()
                                _progress.value = _progress.value.copy(
                                    phase = "NPU embedding $done/${pending.size} (${npuInfo.vendor.displayName})",
                                    itemsScanned = totalScanned,
                                    embeddingsGenerated = totalEmbedded,
                                    estimatedRemainingMs = liveEtaMs,
                                )
                            }
                        }
                        if (totalEmbedded > 0) {
                            val embedElapsed = System.currentTimeMillis() - embedBatchStart
                            prefs.measuredMsPerEmbedding = prefs.updateTimingEma(
                                prefs.measuredMsPerEmbedding,
                                embedElapsed,
                                totalEmbedded,
                            )
                            prefs.measuredSampleCount += totalEmbedded
                        }
                    } else {
                        status = "Completed (FTS5 index; AICore NPU unavailable)"
                    }
                }
            }

            if (!shouldContinue() && status == "Completed") {
                status = "Paused (unplugged or outside night window)"
            }
        } catch (ce: CancellationException) {
            status = "Cancelled"
            throw ce
        } catch (t: Throwable) {
            status = "Error: ${t.message ?: "Indexing failed"}"
        } finally {
            db.recordRun(
                startedAtMs = startedAt,
                finishedAtMs = System.currentTimeMillis(),
                trigger = trigger,
                itemsScanned = totalScanned,
                embeddingsGenerated = totalEmbedded,
                accelerator = npuInfo.vendor.displayName,
                status = status,
            )
            _progress.value = IndexingProgress(
                isRunning = false,
                phase = status,
                itemsScanned = totalScanned,
                embeddingsGenerated = totalEmbedded,
            )
        }
        return _progress.value
    }
}
