package com.nessuno6.systemintelligence.indexer

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.npu.ArcFaceEngine
import com.nessuno6.systemintelligence.npu.MobileFaceNetEngine
import com.nessuno6.systemintelligence.npu.NpuAccelerator
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

data class IndexingProgress(
    val isRunning: Boolean = false,
    val phase: String = "Idle",
    val itemsScanned: Int = 0,
    val embeddingsGenerated: Int = 0,
    val progressFraction: Float? = null,
    val estimatedRemainingMs: Long? = null,
)

/**
 * Coordinates incremental scanning across all enabled data sources followed by
 * Qualcomm/MediaTek NPU semantic embedding generation via AICore EmbeddingGemma.
 */
object IndexingCoordinator {

    private val _progress = MutableStateFlow(IndexingProgress())
    val progress: StateFlow<IndexingProgress> = _progress.asStateFlow()

    private val stopRequested = AtomicBoolean(false)

    fun requestStop() {
        stopRequested.set(true)
        if (_progress.value.isRunning) {
            _progress.value = _progress.value.copy(phase = "Stopping...")
        }
    }

    suspend fun runFullIndex(
        context: Context,
        trigger: String,
        onlySource: String? = null, // null = all enabled, or "photos" | "files" | "apps" | "contacts" | "calendar" | "notifications"
        shouldContinue: () -> Boolean,
    ): IndexingProgress {
        if (_progress.value.isRunning) return _progress.value
        stopRequested.set(false)
        val canContinue: () -> Boolean = { !stopRequested.get() && shouldContinue() }

        val appCtx = context.applicationContext
        val db = IndexDatabase.getInstance(appCtx)
        val prefs = IndexPreferences(appCtx)
        val npuInfo = NpuAccelerator.detect()
        val startedAt = System.currentTimeMillis()
        var totalScanned = 0
        var totalEmbedded = 0
        var status = "Completed"

        val preEstimate = IndexEstimator.estimate(appCtx, db, prefs, npuInfo)
        val expectedScanWork = preEstimate.remainingItemsToScan.coerceAtLeast(1)
        val expectedEmbedWork = if (prefs.enableNpuEmbeddings) preEstimate.pendingEmbeddingsTotal.coerceAtMost(300) else 0
        val totalWorkUnits = (expectedScanWork + expectedEmbedWork).coerceAtLeast(1)

        fun updateProgress(phase: String, scanned: Int, embedded: Int, etaMs: Long? = null) {
            val doneUnits = (scanned + embedded).coerceAtMost(totalWorkUnits)
            val frac = (doneUnits.toFloat() / totalWorkUnits.toFloat()).coerceIn(0.02f, 0.99f)
            _progress.value = IndexingProgress(
                isRunning = true,
                phase = phase,
                itemsScanned = scanned,
                embeddingsGenerated = embedded,
                progressFraction = frac,
                estimatedRemainingMs = etaMs,
            )
        }

        _progress.value = IndexingProgress(
            isRunning = true,
            phase = "Starting scan...",
            progressFraction = null,
            estimatedRemainingMs = preEstimate.remainingTimeMs.takeIf { it > 0L },
        )

        try {
            val runFacesAll = onlySource == "faces_all"
            val runPhotos = (onlySource == null && prefs.indexPhotosVideos) || onlySource == "photos"
            val runFiles = (onlySource == null && prefs.indexFilesDocs) || onlySource == "files"
            val runApps = (onlySource == null && prefs.indexApps) || onlySource == "apps"
            val runContacts = (onlySource == null && prefs.indexContacts) || onlySource == "contacts"
            val runCalendar = (onlySource == null && prefs.indexCalendar) || onlySource == "calendar"
            val runNotifications = (onlySource == null && prefs.indexNotifications24h) || onlySource == "notifications"

            if (runNotifications && canContinue()) {
                updateProgress("Refreshing 24h notification history...", totalScanned, totalEmbedded)
                db.pruneNotificationsOlderThan24Hours()
            }

            if (runPhotos && canContinue()) {
                updateProgress("Scanning photos, EXIF & OCR...", totalScanned, totalEmbedded)
                val photoStart = System.currentTimeMillis()
                var batchPhotos = 0
                val photoCount = PhotoVideoIndexer(appCtx, db).indexAll(
                    enableOcr = prefs.enablePhotoOcr,
                    enableFaces = prefs.enableFaceDetection,
                    shouldContinue = canContinue,
                ) { msg ->
                    batchPhotos += 25
                    updateProgress(msg, totalScanned + batchPhotos, totalEmbedded)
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

            if (runFiles && canContinue()) {
                updateProgress("Scanning files & documents...", totalScanned, totalEmbedded)
                val fileStart = System.currentTimeMillis()
                var batchFiles = 0
                val fileCount = FileDocumentIndexer(appCtx, db).indexAll(
                    shouldContinue = canContinue,
                ) { msg ->
                    batchFiles += 40
                    updateProgress(msg, totalScanned + batchFiles, totalEmbedded)
                }
                val fileElapsed = System.currentTimeMillis() - fileStart
                if (fileCount > 0) {
                    prefs.measuredMsPerFile = prefs.updateTimingEma(prefs.measuredMsPerFile, fileElapsed, fileCount)
                    prefs.measuredSampleCount += fileCount
                }
                totalScanned += fileCount
            }

            if ((runApps || runContacts) && canContinue()) {
                updateProgress("Scanning apps & contacts...", totalScanned, totalEmbedded)
                totalScanned += AppContactIndexer(appCtx, db).indexAll(
                    includeApps = runApps,
                    includeContacts = runContacts,
                    shouldContinue = canContinue,
                ) { msg ->
                    updateProgress(msg, totalScanned, totalEmbedded)
                }
            }

            if (runCalendar && canContinue()) {
                updateProgress("Scanning calendar events...", totalScanned, totalEmbedded)
                totalScanned += CalendarIndexer(appCtx, db).indexAll(canContinue)
            }

            // High-precision ArcFace ResNet-50 (512-dim) face recognition for photos & videos
            if ((runFacesAll || (runPhotos && prefs.enableFaceDetection)) && canContinue()) {
                // Ensure MediaStore photos & videos exist in DB first if user tapped Index All People on an empty DB
                if (runFacesAll && db.countTotalFaceScanMedia() == 0) {
                    PhotoVideoIndexer(appCtx, db).indexAll(
                        enableOcr = false,
                        enableFaces = false,
                        shouldContinue = canContinue,
                    ) { msg -> updateProgress(msg, totalScanned, totalEmbedded) }
                }

                val totalMedia = db.countTotalFaceScanMedia().coerceAtLeast(1)
                var alreadyDone = db.countFaceScannedMedia()
                val batchLimit = if (runFacesAll) Int.MAX_VALUE else 250
                var processedThisRun = 0
                val faceStartMs = System.currentTimeMillis()

                ArcFaceEngine(appCtx).use { arcFace ->
                    val arcReady = arcFace.ensureReady()
                    val fallbackFaceNet = if (!arcReady) MobileFaceNetEngine(appCtx).also { it.ensureReady() } else null
                    try {
                        val activeLabel = if (arcReady) arcFace.backendLabel else (fallbackFaceNet?.backendLabel ?: "Face Recognition")
                        FaceIndexer(appCtx, db, arcFace.takeIf { arcReady }, fallbackFaceNet).use { faceIndexer ->
                            faceIndexer.repairEmptyAvatars()
                            while (processedThisRun < batchLimit && canContinue()) {
                                val chunkSize = if (runFacesAll) 100 else (batchLimit - processedThisRun).coerceAtMost(100)
                                val pendingMedia = db.getMediaNeedingFaceScan(limit = chunkSize)
                                if (pendingMedia.isEmpty()) break

                                for (entry in pendingMedia) {
                                    if (!canContinue()) break
                                    val (itemId, mediaType, uriStr) = entry
                                    val uri = runCatching { Uri.parse(uriStr) }.getOrNull()
                                    if (uri != null) {
                                        if (mediaType == IndexedType.VIDEO) {
                                            runCatching {
                                                val retriever = MediaMetadataRetriever()
                                                try {
                                                    retriever.setDataSource(appCtx, uri)
                                                    val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                                        ?.toLongOrNull() ?: 0L
                                                    val sampleTimesUs = if (durMs > 1500L) {
                                                        listOf(durMs * 150L, durMs * 450L, durMs * 750L)
                                                    } else {
                                                        listOf(0L)
                                                    }
                                                    for (tUs in sampleTimesUs) {
                                                        if (!canContinue()) break
                                                        val frame = retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                                        if (frame != null) {
                                                            try {
                                                                faceIndexer.indexFacesInBitmap(itemId, frame)
                                                            } finally {
                                                                if (!frame.isRecycled) frame.recycle()
                                                            }
                                                        }
                                                    }
                                                } finally {
                                                    runCatching { retriever.release() }
                                                }
                                            }
                                        } else {
                                            runCatching {
                                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                                appCtx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                                                var sample = 1
                                                while (bounds.outWidth / sample > 1536 || bounds.outHeight / sample > 1536) sample *= 2
                                                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                                                val bmp = appCtx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                                                if (bmp != null) {
                                                    try {
                                                        faceIndexer.indexFacesInBitmap(itemId, bmp)
                                                    } finally {
                                                        bmp.recycle()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    db.markPhotoFaceScanned(itemId)
                                    processedThisRun++
                                    alreadyDone++
                                    totalScanned++

                                    if (processedThisRun % 3 == 0 || alreadyDone >= totalMedia) {
                                        val elapsed = (System.currentTimeMillis() - faceStartMs).coerceAtLeast(1L)
                                        val remaining = (totalMedia - alreadyDone).coerceAtLeast(0)
                                        val etaMs = (elapsed.toDouble() / processedThisRun * remaining).toLong()
                                        val frac = (alreadyDone.toFloat() / totalMedia.toFloat()).coerceIn(0.01f, 0.99f)
                                        _progress.value = IndexingProgress(
                                            isRunning = true,
                                            phase = "$activeLabel • $alreadyDone / $totalMedia",
                                            itemsScanned = alreadyDone,
                                            embeddingsGenerated = totalEmbedded,
                                            progressFraction = frac,
                                            estimatedRemainingMs = etaMs,
                                        )
                                    }
                                }
                            }
                        }
                    } finally {
                        fallbackFaceNet?.close()
                    }
                }
            }

            // Skip descriptions & NPU text embeddings when user specifically tapped "Index All People"
            if (!runFacesAll && canContinue()) {
                val undescribed = db.getItemsNeedingDescriptions(limit = 150)
                if (undescribed.isNotEmpty()) {
                    updateProgress("Generating file descriptions (${undescribed.size} items)...", totalScanned, totalEmbedded)
                    for ((idx, item) in undescribed.withIndex()) {
                        if (!canContinue()) break
                        val desc = FileDescriptionEngine.generateDescription(
                            item = item,
                            preferAi = prefs.enableNpuEmbeddings && idx < 40,
                        )
                        if (desc.isNotBlank()) {
                            db.updateShortDescription(item.id, desc)
                        }
                    }
                }
            }

            if (!runFacesAll && prefs.enableNpuEmbeddings && canContinue()) {
                updateProgress("Warming up ${npuInfo.vendor.displayName}...", totalScanned, totalEmbedded)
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

                        val maxPerRun = if (trigger.contains("Manual", ignoreCase = true)) 400 else 5000
                        val embedBatchStart = System.currentTimeMillis()
                        var quotaPaused = false

                        while (totalEmbedded < maxPerRun && canContinue() && !quotaPaused) {
                            val pending = db.getItemsNeedingEmbeddings(limit = 100)
                            if (pending.isEmpty()) break

                            for ((idx, item) in pending.withIndex()) {
                                if (!canContinue()) {
                                    status = if (stopRequested.get()) "Stopped by user" else "Paused (unplugged or outside night window)"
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
                                    quotaPaused = true
                                    break
                                }

                                if (totalEmbedded % 5 == 0 || idx == pending.lastIndex) {
                                    val elapsed = (System.currentTimeMillis() - embedBatchStart).coerceAtLeast(1L)
                                    val done = totalEmbedded.coerceAtLeast(1)
                                    val remaining = db.countPendingEmbeddings()
                                    val liveEtaMs = (elapsed.toDouble() / done * remaining).toLong()
                                    updateProgress(
                                        phase = "NPU embedding $totalEmbedded done ($remaining left • ${npuInfo.vendor.displayName})",
                                        scanned = totalScanned,
                                        embedded = totalEmbedded,
                                        etaMs = liveEtaMs,
                                    )
                                }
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
                        status = "Completed (FTS4 index; AICore NPU unavailable)"
                    }
                }
            }

            if (stopRequested.get()) {
                status = "Stopped by user"
            } else if (!shouldContinue() && status == "Completed") {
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
                progressFraction = 1f,
            )
        }
        return _progress.value
    }
}
