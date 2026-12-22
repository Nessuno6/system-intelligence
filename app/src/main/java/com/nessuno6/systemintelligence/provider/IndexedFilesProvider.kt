package com.nessuno6.systemintelligence.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.SearchHit
import com.nessuno6.systemintelligence.indexer.FileDescriptionEngine
import com.nessuno6.systemintelligence.npu.AiCorePromptEngine
import com.nessuno6.systemintelligence.npu.LocalLlmManager
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import com.nessuno6.systemintelligence.npu.QwenActionAnalyzer
import kotlinx.coroutines.runBlocking

/**
 * Exported ContentProvider exposing System Intelligence's unified on-device index
 * to authorized client apps holding `com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES`.
 *
 * Supported URIs:
 * - content://com.nessuno6.systemintelligence.provider/items?type=PHOTO&limit=50
 * - content://com.nessuno6.systemintelligence.provider/search?q=passport&type=FILE&semantic=true&limit=30
 * - content://com.nessuno6.systemintelligence.provider/photos?limit=100
 * - content://com.nessuno6.systemintelligence.provider/stats
 */
class IndexedFilesProvider : ContentProvider() {

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, "items", CODE_ITEMS)
        addURI(AUTHORITY, "search", CODE_SEARCH)
        addURI(AUTHORITY, "photos", CODE_PHOTOS)
        addURI(AUTHORITY, "stats", CODE_STATS)
        addURI(AUTHORITY, "describe", CODE_DESCRIBE)
        addURI(AUTHORITY, "people_sync", CODE_PEOPLE_SYNC)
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
            METHOD_RUN_LOCAL_LLM -> {
                val prompt = arg ?: extras?.getString("prompt").orEmpty()
                val system = extras?.getString("system").orEmpty()
                val preferOvernight = extras?.getBoolean("prefer_overnight", false) ?: false
                val mode = if (preferOvernight) {
                    QwenActionAnalyzer.ExecutionMode.OVERNIGHT
                } else {
                    QwenActionAnalyzer.ExecutionMode.ON_DEMAND
                }
                val result = runBlocking {
                    QwenActionAnalyzer.runInference(ctx, system, prompt, mode)
                }
                val pair = result.getOrNull()
                Bundle().apply {
                    putBoolean("ok", result.isSuccess)
                    putString("reply", pair?.first.orEmpty())
                    putString("error", result.exceptionOrNull()?.message.orEmpty())
                    putString("model_name", pair?.second.orEmpty())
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

            else -> null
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

    override fun getType(uri: Uri): String = when (matcher.match(uri)) {
        CODE_STATS -> "vnd.android.cursor.item/vnd.$AUTHORITY.stats"
        else -> "vnd.android.cursor.dir/vnd.$AUTHORITY.items"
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

        const val METHOD_EXPORT_PEOPLE_SYNC = "export_people_sync"
        const val METHOD_IMPORT_PEOPLE_SYNC = "import_people_sync"
        const val METHOD_LOCAL_LLM_STATUS = "local_llm_status"
        const val METHOD_RUN_LOCAL_LLM = "run_local_llm"
        const val METHOD_PROPOSE_ACTIONS = "propose_actions"
        const val ACTION_PEOPLE_CHANGED = "com.nessuno6.systemintelligence.ACTION_PEOPLE_CHANGED"
        private const val BES_PACKAGE = "com.deangelis.betterecosystemservices"

        /**
         * Notifies Better Ecosystem Services (only if explicitly approved in Privacy) that the
         * People identity graph changed so it can immediately sync to paired devices.
         */
        fun notifyPeopleChanged(context: android.content.Context) {
            val appCtx = context.applicationContext
            val prefs = IndexPreferences(appCtx)
            if (prefs.lockExternalAccess) return
            val db = IndexDatabase.getInstance(appCtx)
            if (!db.isClientAllowed(BES_PACKAGE)) return
            runCatching {
                val intent = android.content.Intent(ACTION_PEOPLE_CHANGED).apply {
                    setPackage(BES_PACKAGE)
                }
                appCtx.sendBroadcast(intent)
            }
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
    }
}
