package com.nessuno6.systemintelligence.npu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.ProposalStatus
import com.nessuno6.systemintelligence.data.ProposedAction
import com.nessuno6.systemintelligence.data.ProposedActionKind
import com.nessuno6.systemintelligence.indexer.FaceIndexer
import com.nessuno6.systemintelligence.indexer.FileDescriptionEngine
import com.nessuno6.systemintelligence.indexer.PhotoVideoIndexer
import com.nessuno6.systemintelligence.indexer.FileDocumentIndexer
import com.nessuno6.systemintelligence.indexer.CalendarIndexer
import com.nessuno6.systemintelligence.indexer.AppContactIndexer
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Nvidia Pair-style distributed overnight compute engine for System Intelligence.
 *
 * When one paired device (e.g. phone) is NOT charging at night while another paired device
 * (e.g. tablet) IS charging:
 *  1. The unplugged device exports compact batches of un-analyzed raw items (metadata + optional
 *     downscaled JPEG bytes for photos needing OCR/face vectors) via [exportRawBatchForOffload].
 *  2. Better Ecosystem Services' Intelligence plugin transfers the batch end-to-end encrypted over
 *     the local Wi-Fi / Wi-Fi Direct link to the charging peer.
 *  3. The charging peer executes [analyzeOffloadBatch] strictly in RAM (never saving the peer's
 *     raw photos locally): ML Kit OCR, ArcFace 512-dim face embeddings, Gemini Nano descriptions,
 *     NPU EmbeddingGemma vectors, and Qwen 3.5 / Gemini Nano action proposals.
 *  4. The charging peer sends ONLY the computed analysis JSON back, and the unplugged device
 *     applies it via [applyOffloadResult] into its own SQLite + vector index + People graph.
 */
object PeerOffloadAnalyzer {

    private const val MAX_PHOTO_SIDE = 1024
    private const val PHOTO_JPEG_QUALITY = 76
    private const val MAX_BATCH_APPROX_BYTES = 620_000

    /**
     * Runs a fast, zero-NPU metadata-only delta scan on an unplugged device so new photos,
     * files, and calendar events are in SQLite ready to offload to a charging peer.
     */
    suspend fun runLightweightMetadataScan(context: Context): Int {
        val appCtx = context.applicationContext
        val db = IndexDatabase.getInstance(appCtx)
        val prefs = IndexPreferences(appCtx)
        var scanned = 0
        if (prefs.indexPhotosVideos) {
            scanned += PhotoVideoIndexer(appCtx, db).indexAll(
                enableOcr = false,
                enableFaces = false,
                shouldContinue = { true },
                onProgress = {},
            )
        }
        if (prefs.indexFilesDocs) {
            scanned += FileDocumentIndexer(appCtx, db).indexAll(
                shouldContinue = { true },
                onProgress = {},
            )
        }
        if (prefs.indexCalendar) {
            scanned += CalendarIndexer(appCtx, db).indexAll { true }
        }
        if (prefs.indexApps || prefs.indexContacts) {
            scanned += AppContactIndexer(appCtx, db).indexAll(
                includeApps = prefs.indexApps,
                includeContacts = prefs.indexContacts,
                shouldContinue = { true },
                onProgress = {},
            )
        }
        return scanned
    }

    /**
     * Exports a bounded batch of un-analyzed local items (missing embeddings, descriptions,
     * or photo OCR/faces) ready to be sent to a charging peer for remote NPU/LLM analysis.
     */
    fun exportRawBatchForOffload(
        context: Context,
        maxTextItems: Int = 8,
        maxPhotoItems: Int = 2,
    ): Pair<String, Int> {
        val appCtx = context.applicationContext
        val db = IndexDatabase.getInstance(appCtx)
        val prefs = IndexPreferences(appCtx)

        val needEmbed = db.getItemsNeedingEmbeddings(limit = maxTextItems * 2)
            .filterNot { it.id.startsWith("peer:") }
        val needDesc = db.getItemsNeedingDescriptions(limit = maxTextItems)
            .filterNot { it.id.startsWith("peer:") }
        val needFaces = if (prefs.enableFaceDetection) {
            db.getMediaNeedingFaceScan(limit = maxPhotoItems * 2)
                .filter { it.second == IndexedType.PHOTO && !it.first.startsWith("peer:") }
                .mapNotNull { db.findItemForDescribe(it.first, null, null) }
        } else {
            emptyList()
        }

        val itemsArr = JSONArray()
        val seen = HashSet<String>()
        var approxBytes = 0
        var photoCount = 0
        var textCount = 0

        fun tryAddItem(item: IndexedItem, includeImage: Boolean, needsFaces: Boolean) {
            if (item.id in seen) return
            val obj = JSONObject().apply {
                put("id", item.id)
                put("type", item.type.key)
                put("title", item.title.take(180))
                put("subtitle", item.subtitle.take(180))
                put("body_text", item.bodyText.take(1800))
                put("tags", item.tags.take(300))
                put("mime_type", item.mimeType)
                put("path", item.path.take(260))
                put("size_bytes", item.sizeBytes)
                put("timestamp_ms", item.timestampMs)
                put("needs_desc", item.shortDescription.isBlank())
                put("needs_embed", item.embeddingDim == 0)
                put("needs_ocr", includeImage && prefs.enablePhotoOcr && item.bodyText.isBlank())
                put("needs_faces", needsFaces)
                put(
                    "needs_proposals",
                    item.type in setOf(IndexedType.NOTIFICATION, IndexedType.FILE, IndexedType.PHOTO) &&
                        item.bodyText.length >= 24 &&
                        !QwenActionAnalyzer.isNonActionableNoiseItem(item),
                )
            }
            var imgBytesLen = 0
            if (includeImage && item.uri.isNotBlank()) {
                encodeDownscaledPhotoBase64(appCtx, item.uri)?.let { b64 ->
                    imgBytesLen = b64.length
                    if (approxBytes + imgBytesLen < MAX_BATCH_APPROX_BYTES) {
                        obj.put("image_jpeg_b64", b64)
                    }
                }
            }
            val itemCost = obj.toString().length
            if (approxBytes + itemCost > MAX_BATCH_APPROX_BYTES && itemsArr.length() > 0) return
            seen += item.id
            itemsArr.put(obj)
            approxBytes += itemCost
            if (includeImage) photoCount++ else textCount++
        }

        // Priority 1: Photos needing face/OCR vision analysis (capped strictly for frame size)
        for (photo in needFaces) {
            if (photoCount >= maxPhotoItems) break
            tryAddItem(photo, includeImage = true, needsFaces = true)
        }

        // Priority 2: Items needing NPU embeddings or AI descriptions
        for (item in (needEmbed + needDesc)) {
            if (textCount >= maxTextItems) break
            val attachPhoto = item.type == IndexedType.PHOTO && photoCount < maxPhotoItems && item.bodyText.isBlank()
            tryAddItem(item, includeImage = attachPhoto, needsFaces = false)
        }

        val remainingPending = (
            db.countPendingEmbeddings() +
                (db.countTotalFaceScanMedia() - db.countFaceScannedMedia()).coerceAtLeast(0)
            ).coerceAtLeast(0)

        val payload = JSONObject()
            .put("version", 1)
            .put("exported_at_ms", System.currentTimeMillis())
            .put("remaining_estimate", (remainingPending - itemsArr.length()).coerceAtLeast(0))
            .put("items", itemsArr)
            .toString()
        return payload to itemsArr.length()
    }

    /**
     * Executed on the CHARGING peer (worker node).
     * Processes each raw item purely in memory — NEVER saves the requester's photos or records
     * into the worker's own database — and returns ONLY computed analysis vectors/text/proposals.
     */
    suspend fun analyzeOffloadBatch(
        context: Context,
        rawBatchJson: String,
        shouldContinue: () -> Boolean,
    ): String {
        val appCtx = context.applicationContext
        val root = runCatching { JSONObject(rawBatchJson) }.getOrNull()
            ?: return JSONObject().put("version", 1).put("results", JSONArray()).toString()
        val items = root.optJSONArray("items") ?: JSONArray()
        val results = JSONArray()

        val npuInfo = NpuAccelerator.detect()
        val embEngine = NpuEmbeddingEngine(appCtx)
        val embReady = runCatching { embEngine.acquireReady()?.available == true }.getOrDefault(false)
        val ocrClient = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val faceDetector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.06f)
                .build(),
        )
        val arcFace = ArcFaceEngine(appCtx)
        val arcReady = runCatching { arcFace.ensureReady() }.getOrDefault(false)
        val faceNet = if (!arcReady) MobileFaceNetEngine(appCtx).also { runCatching { it.ensureReady() } } else null

        var proposalsRunCount = 0
        try {
            for (i in 0 until items.length()) {
                if (!shouldContinue()) break
                val raw = items.optJSONObject(i) ?: continue
                val id = raw.optString("id").ifBlank { continue }
                val type = IndexedType.fromKey(raw.optString("type")) ?: IndexedType.FILE
                val title = raw.optString("title")
                val subtitle = raw.optString("subtitle")
                var bodyText = raw.optString("body_text")
                val tags = raw.optString("tags")
                val mimeType = raw.optString("mime_type")
                val path = raw.optString("path")
                val sizeBytes = raw.optLong("size_bytes", 0L)
                val tsMs = raw.optLong("timestamp_ms", 0L)
                val needsDesc = raw.optBoolean("needs_desc", true)
                val needsEmbed = raw.optBoolean("needs_embed", true)
                val needsOcr = raw.optBoolean("needs_ocr", false)
                val needsFaces = raw.optBoolean("needs_faces", false)
                val needsProposals = raw.optBoolean("needs_proposals", false)
                val imgB64 = raw.optString("image_jpeg_b64")

                val resObj = JSONObject().put("id", id)
                val faceArr = JSONArray()
                var bitmap: Bitmap? = null
                try {
                    if (imgB64.isNotBlank()) {
                        bitmap = runCatching {
                            val bytes = Base64.decode(imgB64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                    }

                    // 1. Ephemeral in-RAM OCR on peer's photo (PP-OCRv5 ONNX + high-res ML Kit fallback)
                    if (bitmap != null && needsOcr) {
                        val ocr = runCatching {
                            PpOcrV5Engine.extractTextFromBitmap(appCtx, bitmap, maxChars = 2500)
                        }.getOrDefault("")
                        if (ocr.isNotBlank()) {
                            resObj.put("ocr_text", ocr)
                            bodyText = if (bodyText.isBlank()) ocr else "$bodyText\n$ocr"
                        }
                    }

                    // 2. Ephemeral in-RAM ArcFace / MobileFaceNet 512-dim face embeddings
                    if (bitmap != null && needsFaces && (arcReady || faceNet != null)) {
                        val detected = runCatching {
                            faceDetector.process(InputImage.fromBitmap(bitmap, 0)).await()
                        }.getOrDefault(emptyList())
                        for (face in detected.take(8)) {
                            if (face.boundingBox.width() < 48 || face.boundingBox.height() < 48) continue
                            if (kotlin.math.abs(face.headEulerAngleY) > 42f) continue
                            val aligned = ArcFaceEngine.alignFace5Point(bitmap, face) ?: continue
                            try {
                                val vec = if (arcReady) {
                                    arcFace.embedAlignedFace(aligned)
                                } else {
                                    faceNet?.embedFace(aligned)
                                }
                                if (vec != null && vec.isNotEmpty()) {
                                    faceArr.put(
                                        JSONObject()
                                            .put("dim", vec.size)
                                            .put(
                                                "descriptor_b64",
                                                Base64.encodeToString(
                                                    IndexDatabase.floatArrayToBytes(vec),
                                                    Base64.NO_WRAP,
                                                ),
                                            ),
                                    )
                                }
                            } finally {
                                if (!aligned.isRecycled) aligned.recycle()
                            }
                        }
                        resObj.put("faces_scanned", true)
                        resObj.put("faces", faceArr)
                    }

                    val reconstructed = IndexedItem(
                        id = id,
                        type = type,
                        title = title,
                        subtitle = subtitle,
                        bodyText = bodyText,
                        tags = tags,
                        mimeType = mimeType,
                        path = path,
                        sizeBytes = sizeBytes,
                        timestampMs = tsMs,
                    )

                    // 3. AI Short Description via Gemini Nano (or smart fallback)
                    if (needsDesc) {
                        val desc = FileDescriptionEngine.generateDescription(reconstructed, preferAi = true)
                        if (desc.isNotBlank()) resObj.put("short_description", desc)
                    }

                    // 4. NPU Semantic Embedding (EmbeddingGemma)
                    if (needsEmbed && embReady) {
                        val textForEmb = buildString {
                            append(title)
                            if (subtitle.isNotBlank()) append(". ").append(subtitle)
                            if (bodyText.isNotBlank()) append("\n").append(bodyText)
                            if (tags.isNotBlank()) append("\n").append(tags)
                        }
                        runCatching {
                            embEngine.embedDocument(textForEmb, title, imageUri = null)
                        }.getOrNull()?.let { (vec, sig) ->
                            resObj.put(
                                "embedding_b64",
                                Base64.encodeToString(
                                    IndexDatabase.floatArrayToBytes(vec),
                                    Base64.NO_WRAP,
                                ),
                            )
                            resObj.put("embedding_dim", vec.size)
                            resObj.put("model_signature", sig)
                        }
                    }

                    // 5. Overnight LLM Action Proposal Extraction (Qwen 3.5 9B / Gemini Nano)
                    if (needsProposals && proposalsRunCount < 3 && bodyText.length >= 24) {
                        proposalsRunCount++
                        val extracted = extractProposalsEphemeral(appCtx, title, subtitle, bodyText)
                        if (extracted.first.length() > 0) {
                            resObj.put("proposals", extracted.first)
                            resObj.put("proposal_model", extracted.second)
                        }
                    }
                } finally {
                    if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                }
                results.put(resObj)
            }
        } finally {
            runCatching { embEngine.close() }
            runCatching { ocrClient.close() }
            runCatching { faceDetector.close() }
            runCatching { arcFace.close() }
            runCatching { faceNet?.close() }
        }

        return JSONObject()
            .put("version", 1)
            .put("analyzed_at_ms", System.currentTimeMillis())
            .put("accelerator", npuInfo.vendor.displayName)
            .put("count", results.length())
            .put("results", results)
            .toString()
    }

    /**
     * Executed on the UNPLUGGED requester device once the charging peer sends back analysis results.
     * Writes descriptions, OCR text, NPU embeddings, ArcFace face clusters, and action proposals
     * directly into the local database.
     */
    fun applyOffloadResult(
        context: Context,
        resultJson: String,
        workerPeerName: String,
    ): ApplyOffloadStats {
        val appCtx = context.applicationContext
        val db = IndexDatabase.getInstance(appCtx)
        val prefs = IndexPreferences(appCtx)
        val root = runCatching { JSONObject(resultJson) }.getOrNull() ?: return ApplyOffloadStats()
        val arr = root.optJSONArray("results") ?: return ApplyOffloadStats()
        val workerAccel = root.optString("accelerator").ifBlank { "Peer NPU" }

        var updatedItems = 0
        var embeddingsApplied = 0
        var facesApplied = 0
        var proposalsApplied = 0
        val startedAt = System.currentTimeMillis()

        val existingPeople = db.getAllPeopleWithDescriptors().toMutableList()

        for (i in 0 until arr.length()) {
            val res = arr.optJSONObject(i) ?: continue
            val itemId = res.optString("id").ifBlank { continue }
            val existingItem = db.findItemForDescribe(itemId, null, null) ?: continue

            var dirtyItem = existingItem
            var itemChanged = false

            val ocrText = res.optString("ocr_text").trim()
            if (ocrText.isNotBlank() && !dirtyItem.bodyText.contains(ocrText.take(40))) {
                val mergedBody = if (dirtyItem.bodyText.isBlank()) ocrText else "${dirtyItem.bodyText}\n$ocrText"
                dirtyItem = dirtyItem.copy(bodyText = mergedBody.take(4000))
                itemChanged = true
            }

            val shortDesc = res.optString("short_description").trim()
            if (shortDesc.isNotBlank()) {
                dirtyItem = dirtyItem.copy(shortDescription = shortDesc)
                itemChanged = true
            }

            if (itemChanged) {
                db.upsertItem(dirtyItem)
            }

            val embB64 = res.optString("embedding_b64")
            val embDim = res.optInt("embedding_dim", 0)
            val modelSig = res.optString("model_signature")
            if (embB64.isNotBlank() && embDim > 0) {
                runCatching {
                    val bytes = Base64.decode(embB64, Base64.DEFAULT)
                    val vec = IndexDatabase.bytesToFloatArray(bytes)
                    if (vec.size == embDim) {
                        db.updateEmbedding(itemId, vec, embDim, modelSig)
                        if (prefs.activeModelSignature.isBlank() && modelSig.isNotBlank()) {
                            prefs.activeModelSignature = modelSig
                            prefs.activeEmbeddingDim = embDim
                        }
                        embeddingsApplied++
                    }
                }
            }

            // Apply returned ArcFace face vectors directly into local People clustering
            if (res.optBoolean("faces_scanned", false)) {
                val facesArr = res.optJSONArray("faces")
                if (facesArr != null) {
                    for (fIdx in 0 until facesArr.length()) {
                        val fObj = facesArr.optJSONObject(fIdx) ?: continue
                        val descB64 = fObj.optString("descriptor_b64")
                        if (descB64.isBlank()) continue
                        val vec = runCatching {
                            IndexDatabase.bytesToFloatArray(Base64.decode(descB64, Base64.DEFAULT))
                        }.getOrNull() ?: continue
                        if (vec.isEmpty()) continue

                        val threshold = if (vec.size >= 512) 0.42 else 0.58
                        var bestIdx = -1
                        var bestSim = -1.0
                        for (pIdx in existingPeople.indices) {
                            val stored = existingPeople[pIdx].second ?: continue
                            if (stored.size != vec.size) continue
                            val sim = IndexDatabase.cosineSimilarity(vec, stored)
                            if (sim > bestSim) {
                                bestSim = sim
                                bestIdx = pIdx
                            }
                        }
                        if (bestIdx >= 0 && bestSim >= threshold) {
                            val (person, _) = existingPeople[bestIdx]
                            db.linkPhotoFace(itemId, person.id, bestSim.toFloat(), 0L)
                            facesApplied++
                        } else {
                            val nextNum = existingPeople.size + 1
                            val newId = db.createPerson(
                                name = "Person $nextNum",
                                avatarPath = "",
                                descriptor = vec,
                                avatarScore = 0f,
                            )
                            if (newId > 0L) {
                                db.linkPhotoFace(itemId, newId, 1.0f, 0L)
                                existingPeople += com.nessuno6.systemintelligence.data.PersonCluster(
                                    id = newId,
                                    name = "Person $nextNum",
                                    avatarPath = "",
                                    photoCount = 1,
                                    isNamed = false,
                                ) to vec
                                facesApplied++
                            }
                        }
                    }
                }
                db.markPhotoFaceScanned(itemId)
            }

            // Apply returned LLM action proposals
            val propArr = res.optJSONArray("proposals")
            val propModel = res.optString("proposal_model").ifBlank { "On-device" }
            if (propArr != null) {
                for (pIdx in 0 until propArr.length()) {
                    val pObj = propArr.optJSONObject(pIdx) ?: continue
                    val rawProp = RawProposal(
                        kind = pObj.optString("kind", "REMINDER"),
                        title = pObj.optString("title").trim(),
                        notes = pObj.optString("notes").trim(),
                        dateTime = pObj.optString("date_time").trim(),
                        location = pObj.optString("location").trim(),
                    )
                    if (QwenActionAnalyzer.isNoisyOrInvalidProposal(rawProp)) continue
                    val pTitle = rawProp.title
                    val kind = ProposedActionKind.fromKey(rawProp.kind)
                    if (db.hasProposalForSourceAndTitle(itemId, pTitle, kind = kind, dateTimeLabel = rawProp.dateTime)) {
                        continue
                    }
                    val startMs = pObj.optLong("start_epoch_ms", 0L)
                    val endMs = if (startMs > 0L) startMs + 3_600_000L else 0L
                    val now = System.currentTimeMillis()
                    db.insertProposedAction(
                        ProposedAction(
                            kind = kind,
                            title = pTitle,
                            notes = rawProp.notes,
                            dateTimeLabel = rawProp.dateTime,
                            startEpochMs = startMs,
                            endEpochMs = endMs,
                            location = rawProp.location,
                            sourceItemId = itemId,
                            sourceTitle = existingItem.title,
                            modelName = "$propModel (via $workerPeerName)",
                            status = ProposalStatus.PENDING,
                            createdAtMs = now,
                            updatedAtMs = now,
                            syncKey = IndexDatabase.computeProposalSyncKey(kind, pTitle, rawProp.dateTime),
                        ),
                    )
                    proposalsApplied++
                }
            }

            updatedItems++
        }

        if (proposalsApplied > 0) {
            com.nessuno6.systemintelligence.provider.IndexedFilesProvider.notifyProposalsChanged(appCtx)
        }

        if (updatedItems > 0) {
            db.recordRun(
                startedAtMs = startedAt,
                finishedAtMs = System.currentTimeMillis(),
                trigger = "Pair offload ($workerPeerName)",
                itemsScanned = updatedItems,
                embeddingsGenerated = embeddingsApplied,
                accelerator = "$workerAccel via $workerPeerName",
                status = "Analyzed by $workerPeerName",
            )
        }

        return ApplyOffloadStats(
            itemsUpdated = updatedItems,
            embeddingsApplied = embeddingsApplied,
            facesApplied = facesApplied,
            proposalsApplied = proposalsApplied,
        )
    }

    data class ApplyOffloadStats(
        val itemsUpdated: Int = 0,
        val embeddingsApplied: Int = 0,
        val facesApplied: Int = 0,
        val proposalsApplied: Int = 0,
    )

    private suspend fun extractProposalsEphemeral(
        context: Context,
        title: String,
        subtitle: String,
        bodyText: String,
    ): Pair<JSONArray, String> {
        val content = buildString {
            appendLine("Title: $title")
            if (subtitle.isNotBlank()) appendLine("Info: $subtitle")
            appendLine("Content: ${bodyText.take(1200)}")
        }
        if (QwenActionAnalyzer.isNonActionableNoiseText(content)) {
            return JSONArray() to ""
        }
        val today = SimpleDateFormat("yyyy-MM-dd (EEEE)", Locale.US).format(Date())
        val systemInstruction = QwenActionAnalyzer.buildActionSystemInstruction()
        val prompt = QwenActionAnalyzer.buildActionUserPrompt(today = today, text = content)
        val (reply, modelName) = QwenActionAnalyzer.runInference(
            context = context,
            systemInstruction = systemInstruction,
            prompt = prompt,
            mode = QwenActionAnalyzer.ExecutionMode.OVERNIGHT,
        ).getOrElse { return JSONArray() to "" }

        val parsed = QwenActionAnalyzer.parseProposals(reply)
        val seenKeys = HashSet<String>()
        val out = JSONArray()
        for (raw in parsed) {
            if (QwenActionAnalyzer.isNoisyOrInvalidProposal(raw)) continue
            val pTitle = raw.title.trim()
            val kind = ProposedActionKind.fromKey(raw.kind)
            val dtStr = raw.dateTime.trim()
            val key = IndexDatabase.computeProposalSyncKey(kind, pTitle, dtStr)
            if (!seenKeys.add(key)) continue
            val startMs = QwenActionAnalyzer.parseDateTimeMs(dtStr)
            out.put(
                JSONObject()
                    .put("kind", kind.key)
                    .put("title", pTitle)
                    .put("notes", raw.notes.trim())
                    .put("date_time", dtStr)
                    .put("start_epoch_ms", startMs)
                    .put("location", raw.location.trim()),
            )
        }
        return out to modelName
    }

    private fun encodeDownscaledPhotoBase64(context: Context, uriStr: String): String? = runCatching {
        val uri = Uri.parse(uriStr)
        val bmp = FaceIndexer.decodeUprightBitmap(context, uri, MAX_PHOTO_SIDE) ?: return@runCatching null
        try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, PHOTO_JPEG_QUALITY, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }.getOrNull()
}
