package com.nessuno6.systemintelligence.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.nessuno6.systemintelligence.accounts.ConnectedAccountsManager
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.data.PersonPhotoLink
import com.nessuno6.systemintelligence.data.ProposedActionKind
import com.nessuno6.systemintelligence.data.SearchHit
import com.nessuno6.systemintelligence.indexer.FileDescriptionEngine
import com.nessuno6.systemintelligence.npu.AiCorePromptEngine
import com.nessuno6.systemintelligence.npu.CloudGeminiBroker
import com.nessuno6.systemintelligence.npu.LocalLlmManager
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import com.nessuno6.systemintelligence.npu.NudgeNanoNetEngine
import com.nessuno6.systemintelligence.npu.PeerOffloadAnalyzer
import com.nessuno6.systemintelligence.npu.PersonalReplyGgufEngine
import com.nessuno6.systemintelligence.npu.PpOcrV5Engine
import com.nessuno6.systemintelligence.npu.QwenActionAnalyzer
import com.nessuno6.systemintelligence.npu.WhisperOnDeviceTranscriber
import com.nessuno6.systemintelligence.npu.WritingAssistEngine
import com.nessuno6.systemintelligence.worker.NighttimeScheduler
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException

/**
 * Exported ContentProvider exposing System Intelligence's unified on-device index
 * to authorized client apps holding `com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES`.
 *
 * Supported URIs:
 * - content://com.nessuno6.systemintelligence.provider/items?type=PHOTO&limit=50
 * - content://com.nessuno6.systemintelligence.provider/search?q=passport&type=FILE&semantic=true&limit=30
 * - content://com.nessuno6.systemintelligence.provider/photos?limit=100
 * - content://com.nessuno6.systemintelligence.provider/stats
 * - content://com.nessuno6.systemintelligence.provider/people?include_hidden=false&include_single_day=false
 * - content://com.nessuno6.systemintelligence.provider/person_photos?person_id=1&limit=200
 * - content://com.nessuno6.systemintelligence.provider/person_avatar/<id> (openFile read-only)
 */
class IndexedFilesProvider : ContentProvider() {

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, "items", CODE_ITEMS)
        addURI(AUTHORITY, "search", CODE_SEARCH)
        addURI(AUTHORITY, "photos", CODE_PHOTOS)
        addURI(AUTHORITY, "stats", CODE_STATS)
        addURI(AUTHORITY, "describe", CODE_DESCRIBE)
        addURI(AUTHORITY, "people_sync", CODE_PEOPLE_SYNC)
        addURI(AUTHORITY, "people", CODE_PEOPLE)
        addURI(AUTHORITY, "person_photos", CODE_PERSON_PHOTOS)
        addURI(AUTHORITY, "person_avatar/#", CODE_PERSON_AVATAR)
    }

    override fun onCreate(): Boolean = true

    private fun enforceAccess(
        ctx: android.content.Context,
        db: IndexDatabase,
        prefs: IndexPreferences,
    ) {
        val callerUid = Binder.getCallingUid()
        val myUid = android.os.Process.myUid()
        if (callerUid == myUid) return

        // Zero-Trust Security Gate:
        // 1. Verify calling package against Binder UID (prevents package spoofing)
        val uidPackages = ctx.packageManager.getPackagesForUid(callerUid)?.toSet().orEmpty()
        val caller = callingPackage?.takeIf { it in uidPackages } ?: uidPackages.firstOrNull()
            ?: throw SecurityException("Unable to verify caller identity")

        // 2. Global Lock (ON by default): blocks ALL external apps regardless of Android permission
        if (prefs.lockExternalAccess) {
            db.recordBlockedAttempt(caller)
            throw SecurityException("System Intelligence index is locked: external app access is disabled")
        }

        // 3. Explicit per-app opt-in allowlist (Default-Deny)
        if (!db.isClientAllowed(caller)) {
            db.recordBlockedAttempt(caller)
            throw SecurityException("Access to System Intelligence indexed files is not approved for $caller")
        }
        db.recordClientQuery(caller)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val db = IndexDatabase.getInstance(ctx)
        val prefs = IndexPreferences(ctx)
        enforceAccess(ctx, db, prefs)

        return when (method) {
            METHOD_EXPORT_PEOPLE_SYNC -> {
                val json = db.exportPeopleSyncJson()
                Bundle().apply {
                    putString("json", json)
                    putInt("count", db.getPeople(includeSingleDayUnnamed = true, includeHidden = true).size)
                }
            }
            METHOD_IMPORT_PEOPLE_SYNC -> {
                val payload = arg ?: extras?.getString("json").orEmpty()
                val res = db.importPeopleSyncJson(payload)
                Bundle().apply {
                    putInt("received", res.received)
                    putInt("matched", res.matched)
                    putInt("created", res.created)
                    putInt("merged", res.merged)
                }
            }
            METHOD_RENAME_PERSON -> {
                val personId = extras?.getLong("person_id", -1L) ?: -1L
                val name = extras?.getString("name") ?: arg.orEmpty()
                val relationship = if (extras != null && extras.containsKey("relationship")) {
                    extras.getString("relationship")
                } else {
                    null
                }
                val contactUri = extras?.getString("contact_uri").orEmpty()
                if (personId <= 0L || !db.personExists(personId)) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putLong("person_id", personId)
                        putString("error", "Person not found")
                    }
                } else if (name.trim().isEmpty() && relationship == null && contactUri.trim().isEmpty()) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putLong("person_id", personId)
                        putString("error", "Missing rename fields")
                    }
                } else {
                    val resultingId = db.renamePerson(
                        personId = personId,
                        rawName = name,
                        contactUri = contactUri,
                        relationship = relationship,
                    )
                    notifyPeopleChanged(ctx)
                    Bundle().apply {
                        putBoolean("ok", true)
                        putLong("person_id", resultingId)
                    }
                }
            }
            METHOD_MERGE_PEOPLE -> {
                val sourcePersonId = extras?.getLong("source_person_id", -1L) ?: -1L
                val targetPersonId = extras?.getLong("target_person_id", -1L) ?: -1L
                if (sourcePersonId <= 0L || targetPersonId <= 0L || sourcePersonId == targetPersonId ||
                    !db.personExists(sourcePersonId) || !db.personExists(targetPersonId)
                ) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putLong("person_id", targetPersonId)
                        putString("error", "Invalid source_person_id or target_person_id")
                    }
                } else {
                    val resultingId = db.mergePeople(
                        sourcePersonId = sourcePersonId,
                        targetPersonId = targetPersonId,
                    )
                    notifyPeopleChanged(ctx)
                    Bundle().apply {
                        putBoolean("ok", true)
                        putLong("person_id", resultingId)
                    }
                }
            }
            METHOD_SET_PERSON_HIDDEN -> {
                val personId = extras?.getLong("person_id", -1L) ?: -1L
                val hidden = extras?.getBoolean("hidden", true) ?: true
                if (personId <= 0L || !db.personExists(personId)) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putString("error", "Person not found")
                    }
                } else {
                    db.setPersonHidden(personId, hidden)
                    notifyPeopleChanged(ctx)
                    Bundle().apply {
                        putBoolean("ok", true)
                    }
                }
            }
            METHOD_CLASSIFY_NUDGE -> {
                val text = arg ?: extras?.getString("text").orEmpty()
                val res = NudgeNanoNetEngine.classify(ctx, text)
                Bundle().apply {
                    putBoolean("ok", res != null)
                    putFloatArray("scores", res?.scores ?: FloatArray(0))
                    putLong("latency_us", res?.latencyMicros ?: 0L)
                    putInt("param_count", res?.paramCount ?: 0)
                    putInt("size_bytes", res?.sizeBytes ?: 0)
                    putString("model_name", NudgeNanoNetEngine.MODEL_NAME)
                }
            }
            METHOD_SUGGESTED_REPLIES -> {
                val transcript = arg ?: extras?.getString("prompt").orEmpty()
                val numCandidates = (extras?.getInt("num_candidates", 3) ?: 3).coerceIn(1, 4)
                val res = if (PersonalReplyGgufEngine.isEnabledAndPresent(ctx)) {
                    runBlocking {
                        PersonalReplyGgufEngine.generateSuggestedRepliesJson(
                            context = ctx,
                            transcript = transcript,
                            numCandidates = numCandidates,
                        )
                    }
                } else {
                    null
                }
                Bundle().apply {
                    putBoolean("ok", res != null)
                    putString("reply", res?.first.orEmpty())
                    putString("result", res?.first.orEmpty())
                    putString("model_name", res?.second.orEmpty())
                    putString("engine", if (res != null) "Personal GGUF (llama.cpp)" else "")
                    putString(
                        "error",
                        if (res != null) "" else "No optional personal smart-reply GGUF model selected",
                    )
                }
            }
            METHOD_WRITING_ASSIST -> {
                val mode = WritingAssistEngine.Mode.fromKey(extras?.getString("mode"))
                val text = arg ?: extras?.getString("text").orEmpty()
                val tone = extras?.getString("tone").orEmpty().ifBlank { "Casual" }
                val length = extras?.getString("length").orEmpty().ifBlank { "Medium" }
                val allowPeer = extras?.getBoolean("allow_peer_offload", true) ?: true
                val allowInternet = extras?.getBoolean("allow_internet_offload", true) ?: true
                val res = runBlocking {
                    WritingAssistEngine.run(
                        context = ctx,
                        mode = mode,
                        text = text,
                        tone = tone,
                        length = length,
                        allowPeerOffload = allowPeer,
                        allowInternetOffload = allowInternet,
                    )
                }
                Bundle().apply {
                    putBoolean("ok", res.ok)
                    putString("result", res.text)
                    putString("engine", res.engine)
                    putString("error", res.error)
                }
            }
            METHOD_LOCAL_LLM_STATUS -> {
                val aiCoreReady = runBlocking { AiCorePromptEngine.inspectStatus().isReady }
                val active = LocalLlmManager.activeDownloadedSpec(ctx)
                Bundle().apply {
                    putBoolean("ready", aiCoreReady || active != null)
                    putString("model_id", if (aiCoreReady) "aicore-gemini-nano" else active?.id.orEmpty())
                    putString(
                        "model_name",
                        when {
                            aiCoreReady && active != null -> "Gemini Nano · ${active.name}"
                            aiCoreReady -> "Gemini Nano (AICore)"
                            active != null -> active.name
                            else -> ""
                        },
                    )
                    putString("backend", if (aiCoreReady) "AICore NPU" else if (prefs.localLlmUseGpu) "GPU" else "CPU")
                }
            }
            METHOD_TRANSCRIBE_AUDIO -> {
                val mediaUriStr = arg ?: extras?.getString("media_uri").orEmpty()
                if (mediaUriStr.isBlank()) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putString("transcript", "")
                        putString("language", "")
                        putString("error", "Missing audio URI")
                    }
                } else {
                    val res = runBlocking {
                        WhisperOnDeviceTranscriber.transcribeUri(ctx, Uri.parse(mediaUriStr))
                    }
                    val value = res.getOrNull()
                    Bundle().apply {
                        putBoolean("ok", res.isSuccess && !value?.text.isNullOrBlank())
                        putString("transcript", value?.text.orEmpty())
                        putString("language", value?.languageCode.orEmpty())
                        putString(
                            "error",
                            res.exceptionOrNull()?.message
                                ?: if (value?.text.isNullOrBlank()) "No speech detected in recording" else "",
                        )
                    }
                }
            }
            METHOD_RUN_LOCAL_LLM -> {
                val prompt = arg ?: extras?.getString("prompt").orEmpty()
                val system = extras?.getString("system").orEmpty()
                val preferOvernight = extras?.getBoolean("prefer_overnight", false) ?: false
                val preferPeerOffload = extras?.getBoolean("prefer_peer_offload", false) ?: false
                val allowLocalFallback = extras?.getBoolean("allow_local_fallback", true) ?: true
                val allowInternetOffload = extras?.getBoolean("allow_internet_offload", true) ?: true
                val mediaUriStr = extras?.getString("media_uri")?.takeIf { it.isNotBlank() }
                val mediaKind = extras?.getString("media_kind")?.takeIf { it.isNotBlank() }
                val mode = if (preferOvernight) {
                    QwenActionAnalyzer.ExecutionMode.OVERNIGHT
                } else {
                    QwenActionAnalyzer.ExecutionMode.ON_DEMAND
                }

                var extractedOcr = ""
                var extractedTag = "ocr"
                var imageJpegBytes: ByteArray? = null
                val hasLocalVlm = LocalLlmManager.activeDownloadedSpec(ctx) != null
                if (mediaUriStr != null && mediaKind.equals("image", ignoreCase = true)) {
                    val mediaUri = Uri.parse(mediaUriStr)
                    // 1. High-resolution tiled PP-OCRv5 ONNX (up to 2400px, auto-downloads 12.7 MB on first use)
                    extractedOcr = runBlocking {
                        PpOcrV5Engine.extractTextFromUri(ctx, mediaUri, allowAutoDownload = true, maxChars = 4500)
                    }
                    // 2. Crisp JPEG for native multimodal Vision models (Gemma 4 E4B / peer VLM / AICore)
                    imageJpegBytes = encodeDownscaledJpegBytes(ctx, mediaUri, maxSide = 1280, quality = 85)
                } else if (mediaUriStr != null && mediaKind.equals("audio", ignoreCase = true)) {
                    extractedTag = "transcript"
                    val whisperRes = runBlocking {
                        WhisperOnDeviceTranscriber.transcribeUri(ctx, Uri.parse(mediaUriStr))
                    }
                    if (whisperRes.isFailure) {
                        val errMsg = whisperRes.exceptionOrNull()?.message ?: "On-device Whisper transcription failed"
                        if (!prompt.contains("<text>")) {
                            return Bundle().apply {
                                putBoolean("ok", false)
                                putBoolean("no_peer", false)
                                putString("reply", "")
                                putString("error", errMsg)
                                putString("model_name", "")
                                putString("extracted_ocr", "")
                                putBoolean("offloaded", false)
                            }
                        }
                    }
                    extractedOcr = whisperRes.getOrNull()?.text.orEmpty()
                    if (extractedOcr.isBlank() && !prompt.contains("<text>")) {
                        return Bundle().apply {
                            putBoolean("ok", false)
                            putBoolean("no_peer", false)
                            putString("reply", "")
                            putString("error", "No speech detected in voice recording")
                            putString("model_name", "")
                            putString("extracted_ocr", "")
                            putBoolean("offloaded", false)
                        }
                    }
                }
                val enrichedPrompt = if (extractedOcr.isNotBlank()) {
                    buildString {
                        appendLine(prompt.trim())
                        appendLine()
                        appendLine("<$extractedTag>")
                        appendLine(extractedOcr.take(3500))
                        appendLine("</$extractedTag>")
                    }
                } else {
                    prompt
                }

                // On-demand peer offload path: sends BOTH the high-res OCR text AND the crisp JPEG
                // so the paired tablet (Gemma 4 E4B Vision) or desktop PC VLM actually sees the image.
                if (preferPeerOffload) {
                    val targetPeerId = extras?.getString("target_peer_id").orEmpty().trim()
                    val peerRequireCharging = extras?.getBoolean("peer_require_charging", true) ?: true
                    val imageB64 = imageJpegBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                    val peerBundle = callBesPeerLlm(
                        ctx = ctx,
                        system = system,
                        prompt = enrichedPrompt,
                        imageJpegB64 = imageB64,
                        allowInternet = allowInternetOffload,
                        targetPeerId = targetPeerId,
                        requireCharging = peerRequireCharging,
                    )
                    if (peerBundle != null && peerBundle.getBoolean("ok", false)) {
                        val peerName = peerBundle.getString("peer_name").orEmpty().ifBlank { "Paired device" }
                        val peerVia = peerBundle.getString("peer_via").orEmpty()
                        val remoteModel = peerBundle.getString("model_name").orEmpty().ifBlank { "On-device AI" }
                        val label = "$remoteModel · $peerName"
                        return Bundle().apply {
                            putBoolean("ok", true)
                            putString("reply", peerBundle.getString("reply").orEmpty())
                            putString("error", "")
                            putString("model_name", label)
                            putString("extracted_ocr", extractedOcr)
                            putBoolean("offloaded", true)
                            putString("peer_name", peerName)
                            putString("peer_via", peerVia)
                        }
                    }
                    val noPeer = peerBundle == null || peerBundle.getBoolean("no_peer", false)
                    val peerErr = peerBundle?.getString("error").orEmpty()
                        .ifBlank { "No charging paired device connected" }
                    if (!allowLocalFallback) {
                        return Bundle().apply {
                            putBoolean("ok", false)
                            putBoolean("no_peer", noPeer)
                            putString("reply", "")
                            putString("error", peerErr)
                            putString("model_name", "")
                            putString("extracted_ocr", extractedOcr)
                            putBoolean("offloaded", false)
                        }
                    }
                }

                val result = runBlocking {
                    // Use the heavy ~4 GB GPU overnight model ONLY when explicitly requested
                    // (`prefer_overnight = true`) OR while charging AND idle (screen off).
                    // Never hijack interactive daytime IPC calls onto Qwen 3.5 4B just because
                    // a USB cable or charger is plugged in — route interactive calls to fast
                    // AICore Gemini Nano (NPU, ~0 app RAM) instead.
                    val isChargingIdle = NighttimeScheduler.isCharging(ctx) && !NighttimeScheduler.isDeviceInUse(ctx)
                    val allowLocalVlm = hasLocalVlm && (preferOvernight || isChargingIdle)
                    if (allowLocalVlm) {
                        val vlmRes = QwenActionAnalyzer.runInference(
                            context = ctx,
                            systemInstruction = system,
                            prompt = enrichedPrompt,
                            mode = QwenActionAnalyzer.ExecutionMode.OVERNIGHT,
                            imageJpegBytes = imageJpegBytes,
                        )
                        if (vlmRes.isSuccess) {
                            vlmRes
                        } else if (imageJpegBytes != null) {
                            val fallbackBmp = BitmapFactory.decodeByteArray(imageJpegBytes, 0, imageJpegBytes.size)
                            if (fallbackBmp != null) {
                                try {
                                    AiCorePromptEngine.generateWithImage(
                                        bitmap = fallbackBmp,
                                        systemInstruction = system,
                                        prompt = enrichedPrompt,
                                        maxOutputTokens = 512,
                                    ).map { it to "Gemini Nano (AICore)" }
                                } finally {
                                    if (!fallbackBmp.isRecycled) fallbackBmp.recycle()
                                }
                            } else {
                                vlmRes
                            }
                        } else {
                            vlmRes
                        }
                    } else if (imageJpegBytes != null) {
                        val bmp = BitmapFactory.decodeByteArray(imageJpegBytes, 0, imageJpegBytes.size)
                        if (bmp != null) {
                            try {
                                val multi = AiCorePromptEngine.generateWithImage(
                                    bitmap = bmp,
                                    systemInstruction = system,
                                    prompt = enrichedPrompt,
                                    maxOutputTokens = 512,
                                )
                                if (multi.isSuccess) {
                                    Result.success(multi.getOrThrow() to "Gemini Nano (AICore)")
                                } else {
                                    AiCorePromptEngine.generate(system, enrichedPrompt, maxOutputTokens = 512)
                                        .map { it to "Gemini Nano (AICore)" }
                                }
                            } finally {
                                if (!bmp.isRecycled) bmp.recycle()
                            }
                        } else {
                            AiCorePromptEngine.generate(system, enrichedPrompt, maxOutputTokens = 512)
                                .map { it to "Gemini Nano (AICore)" }
                        }
                    } else {
                        AiCorePromptEngine.generate(system, enrichedPrompt, maxOutputTokens = 512)
                            .map { it to "Gemini Nano (AICore)" }
                    }
                }
                val pair = result.getOrNull()
                Bundle().apply {
                    putBoolean("ok", result.isSuccess)
                    putString("reply", pair?.first.orEmpty())
                    putString("error", result.exceptionOrNull()?.message.orEmpty())
                    putString("model_name", pair?.second.orEmpty())
                    putString("extracted_ocr", extractedOcr)
                }
            }
            METHOD_PEER_OFFLOAD_STATUS -> {
                val allowInternet = extras?.getBoolean("allow_internet", true) ?: true
                val waitMs = extras?.getLong("wait_ms", 0L) ?: 0L
                val besInstalled = isPackageInstalled(ctx, BES_PACKAGE)
                val besRes = if (besInstalled) {
                    runCatching {
                        val req = Bundle().apply {
                            putBoolean("allow_internet", allowInternet)
                            putLong("wait_ms", waitMs)
                        }
                        ctx.contentResolver.call(BES_DEVICES_URI, "intel_peer_status", null, req)
                    }.getOrNull()
                } else {
                    null
                }
                Bundle().apply {
                    putBoolean("bes_installed", besInstalled)
                    putBoolean("plugin_installed", besRes?.getBoolean("plugin_installed", false) == true)
                    putBoolean("paired", besRes?.getBoolean("paired", false) == true)
                    putBoolean("has_charging_peer", besRes?.getBoolean("has_charging_peer", false) == true)
                    putString("peer_name", besRes?.getString("peer_name").orEmpty())
                    putString("peer_via", besRes?.getString("peer_via").orEmpty().ifBlank { "offline" })
                    putInt("peer_battery", besRes?.getInt("peer_battery", 0) ?: 0)
                    putBoolean("peer_llm_ready", besRes?.getBoolean("peer_llm_ready", false) == true)
                    putBoolean("local_charging", NighttimeScheduler.isCharging(ctx))
                    putString("peers_json", besRes?.getString("peers_json").orEmpty().ifBlank { "[]" })
                }
            }
            METHOD_RUN_PEER_LLM_PROMPT -> {
                val prompt = arg ?: extras?.getString("prompt").orEmpty()
                val system = extras?.getString("system").orEmpty()
                val imageB64 = extras?.getString("image_jpeg_b64")?.takeIf { it.isNotBlank() }
                val requireCharging = extras?.getBoolean("require_charging", true) ?: true
                if (requireCharging && !NighttimeScheduler.isCharging(ctx)) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putString("reply", "")
                        putString("model_name", "")
                        putString("error", "Not charging")
                    }
                } else {
                    val result = runBlocking {
                        val imageBytes = imageB64?.let {
                            runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
                        }
                        // Only load the heavy ~4 GB GPU model first for peer offload when the
                        // screen is off (idle). If the user is actively using this device, prefer
                        // lightweight AICore NPU first so peer offload never causes UI lag.
                        val localSpec = LocalLlmManager.activeDownloadedSpec(ctx)
                        val allowHeavyLocalFirst = localSpec != null && !NighttimeScheduler.isDeviceInUse(ctx)
                        if (allowHeavyLocalFirst) {
                            val vlmRes = QwenActionAnalyzer.runInference(
                                context = ctx,
                                systemInstruction = system,
                                prompt = prompt,
                                mode = QwenActionAnalyzer.ExecutionMode.OVERNIGHT,
                                imageJpegBytes = imageBytes,
                            )
                            if (vlmRes.isSuccess) {
                                return@runBlocking vlmRes
                            }
                        }
                        if (imageBytes != null) {
                            val bmp = runCatching {
                                BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                            }.getOrNull()
                            if (bmp != null) {
                                try {
                                    val multi = AiCorePromptEngine.generateWithImage(
                                        bitmap = bmp,
                                        systemInstruction = system,
                                        prompt = prompt,
                                        maxOutputTokens = 512,
                                    )
                                    if (multi.isSuccess) {
                                        return@runBlocking Result.success(multi.getOrThrow() to "Gemini Nano (AICore)")
                                    }
                                } finally {
                                    if (!bmp.isRecycled) bmp.recycle()
                                }
                            }
                        }
                        QwenActionAnalyzer.runInference(
                            context = ctx,
                            systemInstruction = system,
                            prompt = prompt,
                            mode = if (NighttimeScheduler.isDeviceInUse(ctx)) {
                                QwenActionAnalyzer.ExecutionMode.ON_DEMAND
                            } else {
                                QwenActionAnalyzer.ExecutionMode.OVERNIGHT
                            },
                            imageJpegBytes = imageBytes,
                        )
                    }
                    val pair = result.getOrNull()
                    Bundle().apply {
                        putBoolean("ok", result.isSuccess)
                        putString("reply", pair?.first.orEmpty())
                        putString("model_name", pair?.second.orEmpty())
                        putString("error", result.exceptionOrNull()?.message.orEmpty())
                    }
                }
            }
            METHOD_PROPOSE_ACTIONS -> {
                val text = arg ?: extras?.getString("text").orEmpty()
                val sourceId = extras?.getString("source_id").orEmpty()
                val sourceTitle = extras?.getString("source_title").orEmpty()
                val result = runBlocking {
                    QwenActionAnalyzer.analyzeTextAndSave(
                        context = ctx,
                        text = text,
                        sourceItemId = sourceId,
                        sourceTitle = sourceTitle,
                        mode = QwenActionAnalyzer.ExecutionMode.ON_DEMAND,
                    )
                }
                Bundle().apply {
                    putBoolean("ok", result.isSuccess)
                    putInt("created", result.getOrDefault(0))
                    putString("error", result.exceptionOrNull()?.message.orEmpty())
                }
            }
            METHOD_MARK_PROPOSAL_COMPLETED -> {
                val sourceId = extras?.getString("source_item_id").orEmpty()
                val rawKind = extras?.getString("kind").orEmpty()
                val kind = rawKind.takeIf { it.isNotBlank() }?.let { ProposedActionKind.fromKey(it) }
                val title = arg ?: extras?.getString("title").orEmpty()
                val updated = db.markProposalCompleted(
                    sourceItemId = sourceId,
                    kind = kind,
                    titleHint = title,
                )
                if (updated > 0) {
                    notifyProposalsChanged(ctx)
                }
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("updated", updated)
                }
            }
            METHOD_EXPORT_PROPOSALS_SYNC -> {
                val limit = extras?.getInt("limit", 150) ?: 150
                val (json, count) = db.exportProposalsSyncJson(limit = limit)
                Bundle().apply {
                    putString("json", json)
                    putInt("count", count)
                }
            }
            METHOD_IMPORT_PROPOSALS_SYNC -> {
                val payload = arg ?: extras?.getString("json").orEmpty()
                val peerId = extras?.getString("peer_id").orEmpty()
                val peerName = extras?.getString("peer_name").orEmpty()
                val res = db.importProposalsSyncJson(peerId = peerId, peerName = peerName, rawJson = payload)
                Bundle().apply {
                    putInt("received", res.received)
                    putInt("inserted", res.inserted)
                    putInt("updated", res.updated)
                    putInt("deleted", res.deleted)
                }
            }
            METHOD_EXPORT_INDEX_SYNC -> {
                val sinceMs = extras?.getLong("since_ms", 0L) ?: 0L
                val limit = extras?.getInt("limit", 25) ?: 25
                val offset = extras?.getInt("offset", 0) ?: 0
                val (json, count) = db.exportIndexSyncJson(sinceMs = sinceMs, limit = limit, offset = offset)
                Bundle().apply {
                    putString("json", json)
                    putInt("count", count)
                }
            }
            METHOD_IMPORT_INDEX_SYNC -> {
                val payload = arg ?: extras?.getString("json").orEmpty()
                val peerId = extras?.getString("peer_id").orEmpty()
                val peerName = extras?.getString("peer_name").orEmpty()
                val res = db.importIndexSyncJson(peerId = peerId, peerName = peerName, rawJson = payload)
                Bundle().apply {
                    putInt("received", res.receivedItems)
                    putInt("upserted", res.upsertedItems)
                    putInt("proposals", res.proposalsImported)
                }
            }
            METHOD_GET_COMPUTE_STATUS -> {
                val charging = NighttimeScheduler.isCharging(ctx)
                val isNight = NighttimeScheduler.isCurrentlyNightWindow(prefs)
                val pending = db.countPendingRawWork()
                val llmReady = runBlocking { AiCorePromptEngine.inspectStatus().isReady } ||
                    LocalLlmManager.activeDownloadedSpec(ctx) != null
                Bundle().apply {
                    putBoolean("charging", charging)
                    putBoolean("is_night_window", isNight)
                    putInt("pending_work", pending)
                    putBoolean("peer_offload_enabled", prefs.enablePeerComputeOffload)
                    putBoolean("night_sync_enabled", prefs.enableNighttimeBesSync)
                    putBoolean("local_llm_ready", llmReady)
                    putString("model_signature", prefs.activeModelSignature)
                }
            }
            METHOD_EXPORT_RAW_OFFLOAD -> {
                val runLightScan = extras?.getBoolean("run_light_scan", false) ?: false
                if (runLightScan) {
                    runBlocking { runCatching { PeerOffloadAnalyzer.runLightweightMetadataScan(ctx) } }
                }
                val maxText = extras?.getInt("max_text", 8) ?: 8
                val maxPhotos = extras?.getInt("max_photos", 2) ?: 2
                val (json, count) = PeerOffloadAnalyzer.exportRawBatchForOffload(
                    context = ctx,
                    maxTextItems = maxText,
                    maxPhotoItems = maxPhotos,
                )
                Bundle().apply {
                    putString("json", json)
                    putInt("count", count)
                }
            }
            METHOD_ANALYZE_OFFLOAD_BATCH -> {
                val rawBatch = arg ?: extras?.getString("json").orEmpty()
                val requireCharging = extras?.getBoolean("require_charging", true) ?: true
                if (requireCharging && !NighttimeScheduler.isCharging(ctx)) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putString("error", "Not charging")
                    }
                } else {
                    val resultJson = runBlocking {
                        PeerOffloadAnalyzer.analyzeOffloadBatch(
                            context = ctx,
                            rawBatchJson = rawBatch,
                            shouldContinue = { !requireCharging || NighttimeScheduler.isCharging(ctx) },
                        )
                    }
                    Bundle().apply {
                        putBoolean("ok", true)
                        putString("json", resultJson)
                    }
                }
            }
            METHOD_APPLY_OFFLOAD_RESULT -> {
                val resultJson = arg ?: extras?.getString("json").orEmpty()
                val peerName = extras?.getString("peer_name").orEmpty().ifBlank { "Paired device" }
                val stats = PeerOffloadAnalyzer.applyOffloadResult(
                    context = ctx,
                    resultJson = resultJson,
                    workerPeerName = peerName,
                )
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("items_updated", stats.itemsUpdated)
                    putInt("embeddings_applied", stats.embeddingsApplied)
                    putInt("faces_applied", stats.facesApplied)
                    putInt("proposals_applied", stats.proposalsApplied)
                }
            }
            METHOD_MEDIA_ACCOUNTS_STATUS -> {
                val snap = ConnectedAccountsManager.snapshot(ctx)
                Bundle().apply {
                    putBoolean("ok", true)
                    putBoolean("spotify_signed_in", snap.spotifySignedIn)
                    putBoolean("spotify_personalized", snap.spotifyPersonalized)
                    putString("spotify_display_name", snap.spotifyDisplayName)
                    putString("spotify_status", snap.spotifyStatus())
                    putBoolean("youtube_signed_in", snap.youtubeSignedIn)
                    putBoolean("youtube_personalized", snap.youtubePersonalized)
                    putString("youtube_channel_title", snap.youtubeChannelTitle)
                    putInt("youtube_channel_count", snap.youtubeChannels.size)
                    putString("youtube_status", snap.youtubeStatus())
                    putString("summary", snap.settingsSummary())
                }
            }
            METHOD_GET_SPOTIFY_PICK -> {
                val hour = extras?.getInt("hour", java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY))
                    ?: java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                val pick = runBlocking { ConnectedAccountsManager.fetchPersonalizedSpotifyPick(ctx, hour) }
                Bundle().apply {
                    putBoolean("ok", pick != null)
                    putString("json", pick?.toJson()?.toString().orEmpty())
                }
            }
            METHOD_GET_YOUTUBE_PICKS -> {
                val limit = (extras?.getInt("limit", 3) ?: 3).coerceIn(1, 6)
                val picks = runBlocking { ConnectedAccountsManager.fetchPersonalizedYouTubePicks(ctx, limit) }
                val arr = org.json.JSONArray().apply { picks.forEach { put(it.toJson()) } }
                Bundle().apply {
                    putBoolean("ok", picks.isNotEmpty())
                    putString("json", arr.toString())
                    putInt("count", picks.size)
                }
            }
            METHOD_AI_CONFIG_STATUS -> {
                val broker = CloudGeminiBroker(ctx)
                val model = prefs.geminiModel
                val thinking = prefs.getThinkingLevel(model)
                val aiCoreReady = runBlocking { AiCorePromptEngine.inspectStatus().isReady }
                val activeLocal = LocalLlmManager.activeDownloadedSpec(ctx)
                Bundle().apply {
                    putBoolean("has_api_keys", broker.hasEnabledKeys())
                    putInt("active_key_count", broker.activeKeyCount())
                    putString("gemini_model", model)
                    putString("gemini_model_display", CloudGeminiBroker.displayNameFor(model))
                    putString("thinking_level", thinking.name)
                    putString("thinking_label", thinking.label)
                    putString("privacy_mode", prefs.aiPrivacyMode.key)
                    putBoolean("allow_collection_cloud", prefs.allowCollectionItemsInCloud)
                    putBoolean("allow_calendar_cloud", prefs.allowCalendarInCloud)
                    putBoolean("allow_notif_contacts_cloud", prefs.allowNotificationsContactsInCloud)
                    putBoolean("allow_photos_files_cloud", prefs.allowPhotosFilesInCloud)
                    putBoolean("redact_pii", prefs.redactPiiBeforeCloud)
                    putBoolean("confirm_before_send", prefs.confirmBeforeCloudSend)
                    putBoolean("cloud_backup_enabled", prefs.cloudBackupEnabled)
                    putBoolean("cloud_backup_signed_in", prefs.cloudBackupSignedIn)
                    putLong("cloud_backup_last_ms", prefs.cloudBackupLastMs)
                    putString("cloud_backup_summary", prefs.cloudBackupSummary)
                    putBoolean("local_llm_ready", aiCoreReady || activeLocal != null)
                    putString(
                        "local_llm_name",
                        when {
                            aiCoreReady && activeLocal != null -> "Gemini Nano · ${activeLocal.name}"
                            aiCoreReady -> "Gemini Nano (AICore)"
                            activeLocal != null -> activeLocal.name
                            else -> ""
                        },
                    )
                }
            }
            METHOD_RUN_CLOUD_GEMINI -> {
                val prompt = arg ?: extras?.getString("prompt").orEmpty()
                val temperature = extras?.getDouble("temperature", 0.25) ?: 0.25
                val responseMimeType = extras?.getString("response_mime_type")?.takeIf { it.isNotBlank() }
                val maxOutputTokens = extras?.getInt("max_output_tokens", 0)?.takeIf { it > 0 }
                val mediaUri = extras?.getString("media_uri")?.takeIf { it.isNotBlank() }
                val mediaKind = extras?.getString("media_kind")?.takeIf { it.isNotBlank() }
                val audioMimeType = extras?.getString("audio_mime_type")?.takeIf { it.isNotBlank() }
                val broker = CloudGeminiBroker(ctx)
                val res = runBlocking {
                    broker.generateContent(
                        prompt = prompt,
                        temperature = temperature,
                        responseMimeType = responseMimeType,
                        maxOutputTokens = maxOutputTokens,
                        mediaUri = mediaUri,
                        mediaKind = mediaKind,
                        audioMimeType = audioMimeType,
                    )
                }
                Bundle().apply {
                    putBoolean("ok", res.isSuccess)
                    putString("reply", res.getOrNull().orEmpty())
                    putString("error", res.exceptionOrNull()?.message.orEmpty())
                    putString("model_id", prefs.geminiModel)
                }
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        val db = IndexDatabase.getInstance(ctx)
        val prefs = IndexPreferences(ctx)
        enforceAccess(ctx, db, prefs)

        val limit = uri.getQueryParameter("limit")?.toIntOrNull()?.coerceIn(1, 500) ?: 50
        val typeFilter = IndexedType.fromKey(uri.getQueryParameter("type"))

        return when (matcher.match(uri)) {
            CODE_STATS -> {
                val stats = db.getStats(prefs)
                MatrixCursor(STATS_COLUMNS).apply {
                    addRow(
                        arrayOf<Any?>(
                            stats.totalItems,
                            stats.embeddedItems,
                            stats.lastRunTimestampMs,
                            stats.lastRunSummary,
                            stats.activeModelSignature,
                            stats.activeEmbeddingDim,
                        ),
                    )
                }
            }

            CODE_PHOTOS -> {
                val items = db.queryRecent(IndexedType.PHOTO, limit)
                buildItemCursor(items.map { SearchHit(it, 1.0, "recent") })
            }

            CODE_ITEMS -> {
                val q = uri.getQueryParameter("q").orEmpty().trim()
                if (q.isNotEmpty()) {
                    querySearch(ctx, db, prefs, q, typeFilter, uri.getQueryParameter("semantic") != "false", limit)
                } else {
                    val items = db.queryRecent(typeFilter, limit)
                    buildItemCursor(items.map { SearchHit(it, 1.0, "recent") })
                }
            }

            CODE_SEARCH -> {
                val q = uri.getQueryParameter("q").orEmpty().trim()
                val useSemantic = uri.getQueryParameter("semantic") != "false"
                querySearch(ctx, db, prefs, q, typeFilter, useSemantic, limit)
            }

            CODE_DESCRIBE -> {
                val itemId = uri.getQueryParameter("id")
                val targetUri = uri.getQueryParameter("uri")
                val targetPath = uri.getQueryParameter("path")
                val preferAi = uri.getQueryParameter("ai") != "false"
                val item = db.findItemForDescribe(itemId, targetUri, targetPath)
                MatrixCursor(DESCRIBE_COLUMNS).apply {
                    if (item != null) {
                        val description = item.shortDescription.ifBlank {
                            val generated = runBlocking {
                                FileDescriptionEngine.generateDescription(item, preferAi = preferAi)
                            }
                            if (generated.isNotBlank()) db.updateShortDescription(item.id, generated)
                            generated
                        }
                        addRow(
                            arrayOf<Any?>(
                                item.id,
                                item.title,
                                item.type.key,
                                item.path,
                                item.uri,
                                description,
                                item.tags,
                                item.mimeType,
                                item.sizeBytes,
                            ),
                        )
                    }
                }
            }

            CODE_PEOPLE_SYNC -> {
                val json = db.exportPeopleSyncJson()
                MatrixCursor(arrayOf("json")).apply {
                    addRow(arrayOf<Any?>(json))
                }
            }

            CODE_PEOPLE -> {
                val includeHidden = parseBooleanQueryParam(uri.getQueryParameter("include_hidden"), default = false)
                val includeSingleDay = parseBooleanQueryParam(uri.getQueryParameter("include_single_day"), default = false)
                val people = db.getPeople(
                    includeSingleDayUnnamed = includeSingleDay,
                    includeHidden = includeHidden,
                )
                val facesDir = File(ctx.filesDir, "faces")
                MatrixCursor(PEOPLE_COLUMNS).apply {
                    for (person in people) {
                        addRow(buildPersonRow(person, facesDir))
                    }
                }
            }

            CODE_PERSON_PHOTOS -> {
                val personId = uri.getQueryParameter("person_id")?.toLongOrNull() ?: -1L
                val photoLimit = clampPersonPhotosLimit(uri.getQueryParameter("limit"))
                MatrixCursor(PERSON_PHOTOS_COLUMNS).apply {
                    if (personId > 0L) {
                        val links = db.getPersonPhotoLinks(personId = personId, limit = photoLimit)
                        for (link in links) {
                            addRow(buildPersonPhotoRow(link))
                        }
                    }
                }
            }

            else -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val db = IndexDatabase.getInstance(ctx)
        val prefs = IndexPreferences(ctx)
        enforceAccess(ctx, db, prefs)

        if (!isReadOnlyOpenMode(mode)) {
            throw SecurityException("Read-only access: mode '$mode' is not allowed")
        }

        return when (matcher.match(uri)) {
            CODE_PERSON_AVATAR -> {
                val personId = parsePersonAvatarId(uri.lastPathSegment)
                    ?: throw FileNotFoundException("Invalid person_avatar URI: $uri")
                val avatarPath = db.getPersonAvatarPath(personId)
                val safeFile = resolveSafeAvatarFile(File(ctx.filesDir, "faces"), avatarPath)
                    ?: throw FileNotFoundException("Avatar not found for person $personId")
                ParcelFileDescriptor.open(safeFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            else -> throw FileNotFoundException("Unsupported openFile URI: $uri")
        }
    }

    private fun querySearch(
        ctx: android.content.Context,
        db: IndexDatabase,
        prefs: IndexPreferences,
        q: String,
        typeFilter: IndexedType?,
        useSemantic: Boolean,
        limit: Int,
    ): Cursor {
        var queryVec: FloatArray? = null
        var sig = prefs.activeModelSignature
        var dim = prefs.activeEmbeddingDim

        if (useSemantic && q.length >= 2 && sig.isNotEmpty() && dim > 0) {
            runCatching {
                runBlocking {
                    NpuEmbeddingEngine(ctx).use { engine ->
                        if (engine.acquireReady()?.available == true) {
                            engine.embedQuery(q)?.let { (vec, modelSig) ->
                                queryVec = vec
                                sig = modelSig
                                dim = vec.size
                            }
                        }
                    }
                }
            }
        }

        val hits = db.hybridSearch(
            query = q,
            typeFilter = typeFilter,
            queryEmbedding = queryVec,
            modelSignature = sig,
            embeddingDim = dim,
            limit = limit,
        )
        return buildItemCursor(hits)
    }

    private fun buildItemCursor(hits: List<SearchHit>): MatrixCursor {
        return MatrixCursor(ITEM_COLUMNS).apply {
            for (hit in hits) {
                val item = hit.item
                addRow(
                    arrayOf<Any?>(
                        item.id,
                        item.type.key,
                        item.title,
                        item.subtitle,
                        item.shortDescription.ifBlank { FileDescriptionEngine.buildInstantDescription(item) },
                        item.bodyText,
                        item.tags,
                        item.uri,
                        item.mimeType,
                        item.path,
                        item.sizeBytes,
                        item.timestampMs,
                        item.lat,
                        item.lng,
                        hit.score,
                        hit.matchSource,
                    ),
                )
            }
        }
    }

    private fun decodeScaledBitmap(ctx: android.content.Context, uri: Uri, maxSide: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@runCatching null
        var sample = 1
        while (w / (sample * 2) >= maxSide || h / (sample * 2) >= maxSide) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return@runCatching null
        val maxDim = maxOf(decoded.width, decoded.height)
        if (maxDim <= maxSide) {
            decoded
        } else {
            val scale = maxSide.toFloat() / maxDim.toFloat()
            val scaled = Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            )
            if (scaled !== decoded && !decoded.isRecycled) decoded.recycle()
            scaled
        }
    }.getOrNull()

    private suspend fun runOnDeviceOcr(bitmap: Bitmap): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).await().text.trim()
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { recognizer.close() }
        }
    }

    override fun getType(uri: Uri): String = when (matcher.match(uri)) {
        CODE_STATS -> "vnd.android.cursor.item/vnd.$AUTHORITY.stats"
        CODE_PEOPLE -> "vnd.android.cursor.dir/vnd.$AUTHORITY.people"
        CODE_PERSON_PHOTOS -> "vnd.android.cursor.dir/vnd.$AUTHORITY.person_photos"
        CODE_PERSON_AVATAR -> "image/jpeg"
        else -> "vnd.android.cursor.dir/vnd.$AUTHORITY.items"
    }

    private fun isPackageInstalled(ctx: android.content.Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun encodeDownscaledJpegBytes(
        ctx: android.content.Context,
        uri: Uri,
        maxSide: Int = 1280,
        quality: Int = 85,
    ): ByteArray? {
        val bmp = decodeScaledBitmap(ctx, uri, maxSide = maxSide) ?: return null
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun encodeDownscaledJpegBase64(
        ctx: android.content.Context,
        uri: Uri,
        maxSide: Int = 1024,
        quality: Int = 78,
    ): String? {
        val bytes = encodeDownscaledJpegBytes(ctx, uri, maxSide = maxSide, quality = quality) ?: return null
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun callBesPeerLlm(
        ctx: android.content.Context,
        system: String,
        prompt: String,
        imageJpegB64: String?,
        allowInternet: Boolean,
        targetPeerId: String = "",
        requireCharging: Boolean = true,
    ): Bundle? {
        if (!isPackageInstalled(ctx, BES_PACKAGE)) return null
        return runCatching {
            val req = Bundle().apply {
                putString("system", system)
                putString("prompt", prompt)
                putBoolean("allow_internet", allowInternet)
                putBoolean("require_charging", requireCharging)
                putLong("timeout_ms", 70_000L)
                if (targetPeerId.isNotBlank()) {
                    putString("target_peer_id", targetPeerId)
                }
                if (!imageJpegB64.isNullOrBlank()) {
                    putString("image_jpeg_b64", imageJpegB64)
                }
            }
            ctx.contentResolver.call(BES_DEVICES_URI, "intel_run_llm", prompt, req)
        }.getOrNull()
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "com.nessuno6.systemintelligence.provider"
        const val PERMISSION_ACCESS_INDEXED_FILES =
            "com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES"

        private const val CODE_ITEMS = 1
        private const val CODE_SEARCH = 2
        private const val CODE_PHOTOS = 3
        private const val CODE_STATS = 4
        private const val CODE_DESCRIBE = 5
        private const val CODE_PEOPLE_SYNC = 6
        private const val CODE_PEOPLE = 7
        private const val CODE_PERSON_PHOTOS = 8
        private const val CODE_PERSON_AVATAR = 9

        const val DEFAULT_PERSON_PHOTOS_LIMIT = 200
        const val MAX_PERSON_PHOTOS_LIMIT = 2000

        const val METHOD_EXPORT_PEOPLE_SYNC = "export_people_sync"
        const val METHOD_IMPORT_PEOPLE_SYNC = "import_people_sync"
        const val METHOD_RENAME_PERSON = "rename_person"
        const val METHOD_MERGE_PEOPLE = "merge_people"
        const val METHOD_SET_PERSON_HIDDEN = "set_person_hidden"
        const val METHOD_EXPORT_INDEX_SYNC = "export_index_sync"
        const val METHOD_IMPORT_INDEX_SYNC = "import_index_sync"
        const val METHOD_GET_COMPUTE_STATUS = "get_compute_status"
        const val METHOD_EXPORT_RAW_OFFLOAD = "export_raw_for_offload"
        const val METHOD_ANALYZE_OFFLOAD_BATCH = "analyze_offload_batch"
        const val METHOD_APPLY_OFFLOAD_RESULT = "apply_offload_result"
        const val METHOD_CLASSIFY_NUDGE = "classify_nudge"
        const val METHOD_SUGGESTED_REPLIES = "suggested_replies"
        const val METHOD_WRITING_ASSIST = "writing_assist"
        const val METHOD_LOCAL_LLM_STATUS = "local_llm_status"
        const val METHOD_TRANSCRIBE_AUDIO = "transcribe_audio"
        const val METHOD_RUN_LOCAL_LLM = "run_local_llm"
        const val METHOD_PEER_OFFLOAD_STATUS = "peer_offload_status"
        const val METHOD_RUN_PEER_LLM_PROMPT = "run_peer_llm_prompt"
        const val METHOD_PROPOSE_ACTIONS = "propose_actions"
        const val METHOD_MARK_PROPOSAL_COMPLETED = "mark_proposal_completed"
        const val METHOD_EXPORT_PROPOSALS_SYNC = "export_proposals_sync"
        const val METHOD_IMPORT_PROPOSALS_SYNC = "import_proposals_sync"
        const val METHOD_AI_CONFIG_STATUS = "ai_config_status"
        const val METHOD_RUN_CLOUD_GEMINI = "run_cloud_gemini"
        const val METHOD_MEDIA_ACCOUNTS_STATUS = "media_accounts_status"
        const val METHOD_GET_SPOTIFY_PICK = "get_spotify_pick"
        const val METHOD_GET_YOUTUBE_PICKS = "get_youtube_picks"
        const val ACTION_PEOPLE_CHANGED = "com.nessuno6.systemintelligence.ACTION_PEOPLE_CHANGED"
        const val ACTION_PROPOSALS_CHANGED = "com.nessuno6.systemintelligence.ACTION_PROPOSALS_CHANGED"
        const val ACTION_NIGHTTIME_SYNC_READY = "com.nessuno6.systemintelligence.ACTION_NIGHTTIME_SYNC_READY"
        const val ACTION_REQUEST_PEER_OFFLOAD = "com.nessuno6.systemintelligence.ACTION_REQUEST_PEER_OFFLOAD"
        const val ACTION_OPEN_AI_SETTINGS = "com.nessuno6.systemintelligence.ACTION_OPEN_AI_SETTINGS"
        private const val BES_PACKAGE = "com.deangelis.betterecosystemservices"
        private const val BES_INTELLIGENCE_PLUGIN_PACKAGE = "com.deangelis.betterecosystemservices.plugin.intelligence"
        private val BES_DEVICES_URI: Uri by lazy { Uri.parse("content://com.deangelis.betterecosystemservices.devices") }
        val PEOPLE_URI: Uri by lazy { Uri.parse("content://$AUTHORITY/people") }
        val PERSON_PHOTOS_URI: Uri by lazy { Uri.parse("content://$AUTHORITY/person_photos") }

        fun personAvatarUri(personId: Long): String = "content://$AUTHORITY/person_avatar/$personId"

        fun parseBooleanQueryParam(raw: String?, default: Boolean = false): Boolean = when (raw?.trim()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> default
        }

        fun clampPersonPhotosLimit(raw: String?, default: Int = DEFAULT_PERSON_PHOTOS_LIMIT): Int =
            raw?.trim()?.toIntOrNull()?.coerceIn(1, MAX_PERSON_PHOTOS_LIMIT) ?: default

        fun parsePersonAvatarId(segment: String?): Long? =
            segment?.trim()?.toLongOrNull()?.takeIf { it > 0L }

        fun isReadOnlyOpenMode(mode: String?): Boolean = mode == "r"

        fun parseMediaStoreId(itemId: String?): Long? {
            val clean = itemId?.trim().orEmpty()
            val rawId = when {
                clean.startsWith("photo:", ignoreCase = true) -> clean.substring(6)
                clean.startsWith("video:", ignoreCase = true) -> clean.substring(6)
                else -> return null
            }
            return rawId.toLongOrNull()?.takeIf { it > 0L }
        }

        fun resolveSafeAvatarFile(facesDir: File, avatarPath: String?): File? {
            val raw = avatarPath?.trim().orEmpty()
            if (raw.isEmpty()) return null
            val facesCanonical = runCatching { facesDir.canonicalFile }.getOrNull() ?: return null
            val candidate = runCatching { File(raw).canonicalFile }.getOrNull() ?: return null
            val facesPath = facesCanonical.toPath()
            val candidatePath = candidate.toPath()
            if (candidatePath == facesPath || !candidatePath.startsWith(facesPath)) return null
            if (!candidate.exists() || !candidate.isFile || candidate.length() <= 0L) return null
            return candidate
        }

        fun buildPersonRow(person: PersonCluster, facesDir: File): Array<Any?> {
            val hasAvatar = resolveSafeAvatarFile(facesDir, person.avatarPath) != null
            val avatarUri = if (hasAvatar) personAvatarUri(person.id) else ""
            return arrayOf(
                person.id,
                person.name,
                if (person.isNamed) 1 else 0,
                person.relationship,
                if (person.isHidden) 1 else 0,
                person.photoCount,
                person.distinctDays,
                avatarUri,
                person.avatarScore,
            )
        }

        fun buildPersonPhotoRow(link: PersonPhotoLink): Array<Any?> {
            val item = link.item
            return arrayOf(
                item.id,
                parseMediaStoreId(item.id),
                item.uri,
                item.title,
                item.path,
                item.mimeType,
                item.timestampMs,
                link.confidence,
                link.frameTimeUs,
            )
        }

        private fun sendBesBroadcastIfApproved(context: android.content.Context, action: String) {
            val appCtx = context.applicationContext
            val prefs = IndexPreferences(appCtx)
            if (prefs.lockExternalAccess) return
            val db = IndexDatabase.getInstance(appCtx)
            val besApproved = db.isClientAllowed(BES_INTELLIGENCE_PLUGIN_PACKAGE) || db.isClientAllowed(BES_PACKAGE)
            if (!besApproved) return
            for (pkg in listOf(BES_PACKAGE, BES_INTELLIGENCE_PLUGIN_PACKAGE)) {
                runCatching {
                    val intent = android.content.Intent(action).apply {
                        setPackage(pkg)
                    }
                    appCtx.sendBroadcast(intent)
                }
            }
        }

        /**
         * Notifies Better Ecosystem Services (only if explicitly approved in Privacy) that the
         * People identity graph changed so it can immediately sync to paired devices.
         */
        fun notifyPeopleChanged(context: android.content.Context) {
            runCatching {
                context.applicationContext.contentResolver.notifyChange(PEOPLE_URI, null)
            }
            sendBesBroadcastIfApproved(context, ACTION_PEOPLE_CHANGED)
        }

        /**
         * Notifies Better Ecosystem Services (only if explicitly approved in Privacy) that proposed
         * actions changed (created, approved, dismissed, or deleted) so paired devices sync immediately.
         */
        fun notifyProposalsChanged(context: android.content.Context) {
            sendBesBroadcastIfApproved(context, ACTION_PROPOSALS_CHANGED)
        }

        /**
         * Notifies Better Ecosystem Services that a nighttime indexing run finished (or charging started)
         * so it can sync scanned data and offer peer compute capacity to unplugged paired devices.
         */
        fun notifyNighttimeSyncReady(context: android.content.Context) {
            sendBesBroadcastIfApproved(context, ACTION_NIGHTTIME_SYNC_READY)
        }

        /**
         * Wakes Better Ecosystem Services from an unplugged device during the night window so it can
         * offload raw un-analyzed items to a charging paired device (Nvidia Pair-style).
         */
        fun requestPeerOffload(context: android.content.Context) {
            sendBesBroadcastIfApproved(context, ACTION_REQUEST_PEER_OFFLOAD)
        }

        val ITEM_COLUMNS = arrayOf(
            "id",
            "type",
            "title",
            "subtitle",
            "short_description",
            "body_text",
            "tags",
            "uri",
            "mime_type",
            "path",
            "size_bytes",
            "timestamp_ms",
            "lat",
            "lng",
            "score",
            "match_source",
        )

        val DESCRIBE_COLUMNS = arrayOf(
            "id",
            "title",
            "type",
            "path",
            "uri",
            "short_description",
            "tags",
            "mime_type",
            "size_bytes",
        )

        val STATS_COLUMNS = arrayOf(
            "total_items",
            "embedded_items",
            "last_run_ms",
            "last_run_summary",
            "model_signature",
            "embedding_dim",
        )

        val PEOPLE_COLUMNS = arrayOf(
            "id",
            "name",
            "is_named",
            "relationship",
            "is_hidden",
            "photo_count",
            "distinct_days",
            "avatar_uri",
            "avatar_score",
        )

        val PERSON_PHOTOS_COLUMNS = arrayOf(
            "item_id",
            "media_id",
            "uri",
            "title",
            "path",
            "mime_type",
            "timestamp_ms",
            "confidence",
            "frame_time_us",
        )
    }
}
