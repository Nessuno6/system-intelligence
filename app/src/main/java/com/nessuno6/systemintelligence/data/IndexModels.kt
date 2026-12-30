package com.nessuno6.systemintelligence.data

import android.content.Context
import android.content.SharedPreferences

enum class IndexedType(val key: String, val label: String) {
    PHOTO("PHOTO", "Photos"),
    VIDEO("VIDEO", "Videos"),
    FILE("FILE", "Files & Docs"),
    APP("APP", "Apps"),
    CONTACT("CONTACT", "Contacts"),
    NOTIFICATION("NOTIFICATION", "Notifications"),
    CALENDAR("CALENDAR", "Calendar"),
    ;

    companion object {
        fun fromKey(raw: String?): IndexedType? = entries.firstOrNull { it.key.equals(raw, ignoreCase = true) }
    }
}

data class IndexedItem(
    val id: String,
    val type: IndexedType,
    val title: String,
    val subtitle: String = "",
    val shortDescription: String = "",
    val bodyText: String = "",
    val tags: String = "",
    val uri: String = "",
    val mimeType: String = "",
    val path: String = "",
    val sizeBytes: Long = 0L,
    val timestampMs: Long = 0L,
    val modifiedMs: Long = 0L,
    val indexedAtMs: Long = System.currentTimeMillis(),
    val lat: Double? = null,
    val lng: Double? = null,
    val embedding: FloatArray? = null,
    val embeddingDim: Int = 0,
    val modelSignature: String = "",
    val videoFrameTimeUs: Long = 0L,
)

data class SearchHit(
    val item: IndexedItem,
    val score: Double,
    val matchSource: String, // "hybrid", "semantic", "keyword"
)

data class IndexStats(
    val totalItems: Int = 0,
    val embeddedItems: Int = 0,
    val countsByType: Map<IndexedType, Int> = emptyMap(),
    val lastRunTimestampMs: Long = 0L,
    val lastRunSummary: String = "Never indexed",
    val activeModelSignature: String = "",
    val activeEmbeddingDim: Int = 0,
)

data class PersonCluster(
    val id: Long,
    val name: String,
    val avatarPath: String,
    val photoCount: Int,
    val isNamed: Boolean,
    val contactUri: String = "",
    val distinctDays: Int = 1,
    val relationship: String = "",
    val avatarScore: Float = 0f,
    val avatarLocked: Boolean = false,
    val isHidden: Boolean = false,
)

data class PersonPhotoLink(
    val item: IndexedItem,
    val confidence: Float = 1.0f,
    val frameTimeUs: Long = 0L,
)

data class ClientAppRecord(
    val packageName: String,
    val appLabel: String,
    val allowed: Boolean,
    val hasSystemPermission: Boolean,
    val queryCount: Int,
    val lastQueryMs: Long,
)

enum class ProposedActionKind(val key: String, val label: String) {
    CALENDAR("CALENDAR", "Calendar"),
    REMINDER("REMINDER", "Reminder"),
    NOTES_LIST("NOTES_LIST", "Samsung Notes List"),
    ;

    companion object {
        fun fromKey(raw: String?): ProposedActionKind = when (raw?.trim()?.uppercase()) {
            "CALENDAR", "CALENDAR_EVENT", "EVENT" -> CALENDAR
            "NOTES_LIST", "SAMSUNG_NOTES_LIST", "SAMSUNG_NOTES", "LIST", "CHECKLIST", "SHOPPING_LIST" -> NOTES_LIST
            else -> entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: REMINDER
        }
    }
}

enum class ProposalStatus(val key: String, val label: String) {
    PENDING("PENDING", "Pending"),
    APPROVED("APPROVED", "Approved"),
    REJECTED("REJECTED", "Dismissed"),
    ;

    companion object {
        fun fromKey(raw: String?): ProposalStatus =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

data class ProposedAction(
    val id: Long = 0L,
    val kind: ProposedActionKind,
    val title: String,
    val notes: String = "",
    val dateTimeLabel: String = "",
    val startEpochMs: Long = 0L,
    val endEpochMs: Long = 0L,
    val location: String = "",
    val sourceItemId: String = "",
    val sourceTitle: String = "",
    val modelName: String = "",
    val status: ProposalStatus = ProposalStatus.PENDING,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
    val syncKey: String = "",
)

data class IndexRunRecord(
    val id: Long,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val trigger: String,
    val itemsScanned: Int,
    val embeddingsGenerated: Int,
    val accelerator: String,
    val status: String,
)

class IndexPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("system_intelligence_prefs", Context.MODE_PRIVATE)

    var nightStartHour: Int
        get() = prefs.getInt("night_start_hour", 22)
        set(value) = prefs.edit().putInt("night_start_hour", value.coerceIn(0, 23)).apply()

    var nightEndHour: Int
        get() = prefs.getInt("night_end_hour", 7)
        set(value) = prefs.edit().putInt("night_end_hour", value.coerceIn(0, 23)).apply()

    var indexPhotosVideos: Boolean
        get() = prefs.getBoolean("src_photos", true)
        set(value) = prefs.edit().putBoolean("src_photos", value).apply()

    var indexFilesDocs: Boolean
        get() = prefs.getBoolean("src_files", true)
        set(value) = prefs.edit().putBoolean("src_files", value).apply()

    var indexAppsContacts: Boolean
        get() = prefs.getBoolean("src_apps_contacts", true)
        set(value) = prefs.edit().putBoolean("src_apps_contacts", value).apply()

    var indexApps: Boolean
        get() = prefs.getBoolean("src_apps", indexAppsContacts)
        set(value) = prefs.edit().putBoolean("src_apps", value).apply()

    var indexContacts: Boolean
        get() = prefs.getBoolean("src_contacts", indexAppsContacts)
        set(value) = prefs.edit().putBoolean("src_contacts", value).apply()

    var indexNotificationsCalendar: Boolean
        get() = prefs.getBoolean("src_notif_calendar", true)
        set(value) = prefs.edit().putBoolean("src_notif_calendar", value).apply()

    var indexNotifications24h: Boolean
        get() = prefs.getBoolean("src_notifications_24h", indexNotificationsCalendar)
        set(value) = prefs.edit().putBoolean("src_notifications_24h", value).apply()

    var indexCalendar: Boolean
        get() = prefs.getBoolean("src_calendar", indexNotificationsCalendar)
        set(value) = prefs.edit().putBoolean("src_calendar", value).apply()

    var showSingleDayFaces: Boolean
        get() = prefs.getBoolean("dev_show_single_day_faces", false)
        set(value) = prefs.edit().putBoolean("dev_show_single_day_faces", value).apply()

    var enableNpuEmbeddings: Boolean
        get() = prefs.getBoolean("enable_npu_embeddings", true)
        set(value) = prefs.edit().putBoolean("enable_npu_embeddings", value).apply()

    var enablePhotoOcr: Boolean
        get() = prefs.getBoolean("enable_photo_ocr", true)
        set(value) = prefs.edit().putBoolean("enable_photo_ocr", value).apply()

    var enableFaceDetection: Boolean
        get() = prefs.getBoolean("enable_face_detection", true)
        set(value) = prefs.edit().putBoolean("enable_face_detection", value).apply()

    // Zero-Trust Security: ON by default so NO external app can access indexed files
    var lockExternalAccess: Boolean
        get() = prefs.getBoolean("lock_external_access", true)
        set(value) = prefs.edit().putBoolean("lock_external_access", value).apply()

    var screenPrivacyLock: Boolean
        get() = prefs.getBoolean("screen_privacy_lock", false)
        set(value) = prefs.edit().putBoolean("screen_privacy_lock", value).apply()

    var appLockEnabled: Boolean
        get() = prefs.getBoolean("app_lock_enabled", false)
        set(value) = prefs.edit().putBoolean("app_lock_enabled", value).apply()

    var activeModelSignature: String
        get() = prefs.getString("active_model_signature", "").orEmpty()
        set(value) = prefs.edit().putString("active_model_signature", value).apply()

    var activeEmbeddingDim: Int
        get() = prefs.getInt("active_embedding_dim", 0)
        set(value) = prefs.edit().putInt("active_embedding_dim", value).apply()

    var lastUpdateCheckMs: Long
        get() = prefs.getLong("last_update_check_ms", 0L)
        set(value) = prefs.edit().putLong("last_update_check_ms", value).apply()

    // Real measured per-item throughput (ms) learned from actual runs on this device
    var measuredMsPerPhotoOcr: Float
        get() = prefs.getFloat("ms_per_photo_ocr", -1f)
        set(value) = prefs.edit().putFloat("ms_per_photo_ocr", value).apply()

    var measuredMsPerPhotoNoOcr: Float
        get() = prefs.getFloat("ms_per_photo_no_ocr", -1f)
        set(value) = prefs.edit().putFloat("ms_per_photo_no_ocr", value).apply()

    var measuredMsPerFile: Float
        get() = prefs.getFloat("ms_per_file", -1f)
        set(value) = prefs.edit().putFloat("ms_per_file", value).apply()

    var measuredMsPerEmbedding: Float
        get() = prefs.getFloat("ms_per_embedding", -1f)
        set(value) = prefs.edit().putFloat("ms_per_embedding", value).apply()

    var measuredSampleCount: Int
        get() = prefs.getInt("measured_sample_count", 0)
        set(value) = prefs.edit().putInt("measured_sample_count", value).apply()

    var avatarsUprightedV3: Boolean
        get() = prefs.getBoolean("avatars_uprighted_v3", false)
        set(value) = prefs.edit().putBoolean("avatars_uprighted_v3", value).apply()

    var selectedLocalLlmId: String
        get() = prefs.getString("selected_local_llm_id", "qwen-3.5-4b-fp16-int4").orEmpty().ifBlank { "qwen-3.5-4b-fp16-int4" }
        set(value) = prefs.edit().putString("selected_local_llm_id", value).apply()

    var localLlmUseGpu: Boolean
        get() = prefs.getBoolean("local_llm_use_gpu", true)
        set(value) = prefs.edit().putBoolean("local_llm_use_gpu", value).apply()

    // Optional local-only personal smart-reply GGUF model (never uploaded to GitHub or cloud backup)
    var personalReplyGgufEnabled: Boolean
        get() = prefs.getBoolean("personal_reply_gguf_enabled", true)
        set(value) = prefs.edit().putBoolean("personal_reply_gguf_enabled", value).apply()

    var personalReplyGgufName: String
        get() = prefs.getString("personal_reply_gguf_name", "").orEmpty()
        set(value) = prefs.edit().putString("personal_reply_gguf_name", value).apply()

    var personalReplyGgufSizeBytes: Long
        get() = prefs.getLong("personal_reply_gguf_size_bytes", 0L)
        set(value) = prefs.edit().putLong("personal_reply_gguf_size_bytes", value).apply()

    /** Sync scanned & analyzed data over Better Ecosystem Services' Intelligence plugin during the night. */
    var enableNighttimeBesSync: Boolean
        get() = prefs.getBoolean("enable_nighttime_bes_sync", true)
        set(value) = prefs.edit().putBoolean("enable_nighttime_bes_sync", value).apply()

    /** Nvidia Pair-style compute offload: send raw items to a charging paired peer for analysis and receive results back. */
    var enablePeerComputeOffload: Boolean
        get() = prefs.getBoolean("enable_peer_compute_offload", true)
        set(value) = prefs.edit().putBoolean("enable_peer_compute_offload", value).apply()

    // ─── Centralized Cloud AI Models & Privacy Policy (shared with companion apps) ───

    var geminiModel: String
        get() {
            val raw = prefs.getString("gemini_model", com.nessuno6.systemintelligence.npu.CloudGeminiBroker.DEFAULT_GEMINI_MODEL)
                .orEmpty().trim()
            return if (raw.isBlank() || raw.equals("gemini-4-hydrogen", ignoreCase = true)) {
                com.nessuno6.systemintelligence.npu.CloudGeminiBroker.DEFAULT_GEMINI_MODEL
            } else {
                raw
            }
        }
        set(value) {
            val clean = value.trim()
            val resolved = if (clean.isBlank() || clean.equals("gemini-4-hydrogen", ignoreCase = true)) {
                com.nessuno6.systemintelligence.npu.CloudGeminiBroker.DEFAULT_GEMINI_MODEL
            } else {
                clean
            }
            prefs.edit().putString("gemini_model", resolved).apply()
        }

    fun getThinkingLevel(modelId: String): com.nessuno6.systemintelligence.npu.ThinkingLevel {
        val stored = prefs.getString("thinking_level_$modelId", null)
        if (stored != null) return com.nessuno6.systemintelligence.npu.ThinkingLevel.fromName(stored)
        return com.nessuno6.systemintelligence.npu.CloudGeminiBroker.MODEL_CATALOG
            .firstOrNull { it.id == modelId }?.defaultThinking
            ?: com.nessuno6.systemintelligence.npu.ThinkingLevel.AUTO
    }

    fun setThinkingLevel(modelId: String, level: com.nessuno6.systemintelligence.npu.ThinkingLevel) {
        prefs.edit().putString("thinking_level_$modelId", level.name).apply()
    }

    fun getAllThinkingLevels(modelIds: Collection<String>): Map<String, com.nessuno6.systemintelligence.npu.ThinkingLevel> =
        modelIds.associateWith { getThinkingLevel(it) }

    var activeKeyCursor: Int
        get() = prefs.getInt("active_key_cursor", 0)
        set(value) = prefs.edit().putInt("active_key_cursor", value.coerceAtLeast(0)).apply()

    var aiPrivacyMode: com.nessuno6.systemintelligence.npu.AiPrivacyMode
        get() = com.nessuno6.systemintelligence.npu.AiPrivacyMode.fromKey(
            prefs.getString("ai_privacy_mode", com.nessuno6.systemintelligence.npu.AiPrivacyMode.PRIVATE_HYBRID.key),
        )
        set(value) = prefs.edit().putString("ai_privacy_mode", value.key).apply()

    var allowCollectionItemsInCloud: Boolean
        get() = prefs.getBoolean("cloud_allow_collection", true)
        set(value) = prefs.edit().putBoolean("cloud_allow_collection", value).apply()

    var allowCalendarInCloud: Boolean
        get() = prefs.getBoolean("cloud_allow_calendar", false)
        set(value) = prefs.edit().putBoolean("cloud_allow_calendar", value).apply()

    var allowNotificationsContactsInCloud: Boolean
        get() = prefs.getBoolean("cloud_allow_notif_contacts", false)
        set(value) = prefs.edit().putBoolean("cloud_allow_notif_contacts", value).apply()

    var allowPhotosFilesInCloud: Boolean
        get() = prefs.getBoolean("cloud_allow_photos_files", false)
        set(value) = prefs.edit().putBoolean("cloud_allow_photos_files", value).apply()

    var redactPiiBeforeCloud: Boolean
        get() = prefs.getBoolean("cloud_redact_pii", true)
        set(value) = prefs.edit().putBoolean("cloud_redact_pii", value).apply()

    var confirmBeforeCloudSend: Boolean
        get() = prefs.getBoolean("cloud_confirm_before_send", false)
        set(value) = prefs.edit().putBoolean("cloud_confirm_before_send", value).apply()

    // ─── Encrypted Google Drive Backup (WhatsApp-style appDataFolder) ───

    var cloudBackupEnabled: Boolean
        get() = prefs.getBoolean("cloud_backup_enabled", false)
        set(value) = prefs.edit().putBoolean("cloud_backup_enabled", value).apply()

    var cloudBackupSignedIn: Boolean
        get() = prefs.getBoolean("cloud_backup_signed_in", false)
        set(value) = prefs.edit().putBoolean("cloud_backup_signed_in", value).apply()

    var cloudBackupLastMs: Long
        get() = prefs.getLong("cloud_backup_last_ms", 0L)
        set(value) = prefs.edit().putLong("cloud_backup_last_ms", value).apply()

    var cloudBackupSummary: String
        get() = prefs.getString("cloud_backup_summary", "").orEmpty()
        set(value) = prefs.edit().putString("cloud_backup_summary", value).apply()

    var cloudBackupRemoteFileId: String
        get() = prefs.getString("cloud_backup_remote_file_id", "").orEmpty()
        set(value) = prefs.edit().putString("cloud_backup_remote_file_id", value).apply()

    var cloudBackupRemoteBytes: Long
        get() = prefs.getLong("cloud_backup_remote_bytes", 0L)
        set(value) = prefs.edit().putLong("cloud_backup_remote_bytes", value).apply()

    fun exportAllToJson(): org.json.JSONObject {
        val root = org.json.JSONObject()
        for ((k, v) in prefs.all) {
            // Skip transient local-only sync/update pointers and local-only GGUF file metadata
            if (k == "last_update_check_ms" ||
                k == "cloud_backup_remote_file_id" ||
                k.startsWith("personal_reply_gguf_")
            ) continue
            when (v) {
                is Boolean, is Int, is Long, is Float, is String -> root.put(k, v)
            }
        }
        return root
    }

    fun importAllFromJson(root: org.json.JSONObject) {
        val editor = prefs.edit()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "last_update_check_ms" ||
                k == "cloud_backup_remote_file_id" ||
                k.startsWith("personal_reply_gguf_")
            ) continue
            val v = root.opt(k)
            when (v) {
                is Boolean -> editor.putBoolean(k, v)
                is Int -> editor.putInt(k, v)
                is Long -> editor.putLong(k, v)
                is Double -> editor.putFloat(k, v.toFloat())
                is String -> editor.putString(k, v)
            }
        }
        editor.apply()
    }

    fun updateTimingEma(current: Float, batchElapsedMs: Long, batchCount: Int): Float {
        if (batchCount <= 0 || batchElapsedMs <= 0L) return current
        val observed = (batchElapsedMs.toFloat() / batchCount.toFloat()).coerceIn(1f, 30_000f)
        return if (current <= 0f) observed else (current * 0.65f + observed * 0.35f)
    }
}
