package com.nessuno6.systemintelligence.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Unified local SQLite + FTS5 + Float32 vector index for System Intelligence.
 */
class IndexDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE indexed_items (
                id TEXT PRIMARY KEY,
                type TEXT NOT NULL,
                title TEXT NOT NULL,
                subtitle TEXT NOT NULL DEFAULT '',
                short_description TEXT NOT NULL DEFAULT '',
                body_text TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '',
                uri TEXT NOT NULL DEFAULT '',
                mime_type TEXT NOT NULL DEFAULT '',
                path TEXT NOT NULL DEFAULT '',
                size_bytes INTEGER NOT NULL DEFAULT 0,
                timestamp_ms INTEGER NOT NULL DEFAULT 0,
                modified_ms INTEGER NOT NULL DEFAULT 0,
                indexed_at_ms INTEGER NOT NULL DEFAULT 0,
                lat REAL,
                lng REAL,
                embedding BLOB,
                embedding_dim INTEGER NOT NULL DEFAULT 0,
                model_signature TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_items_type_ts ON indexed_items(type, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX idx_items_sig ON indexed_items(model_signature, embedding_dim)")

        db.execSQL(
            """
            CREATE VIRTUAL TABLE indexed_items_fts USING fts4(
                item_id,
                title,
                subtitle,
                body_text,
                tags,
                tokenize=unicode61
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE client_apps (
                package_name TEXT PRIMARY KEY,
                allowed INTEGER NOT NULL DEFAULT 0,
                query_count INTEGER NOT NULL DEFAULT 0,
                last_query_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE people (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                is_named INTEGER NOT NULL DEFAULT 0,
                avatar_path TEXT NOT NULL DEFAULT '',
                contact_uri TEXT NOT NULL DEFAULT '',
                relationship TEXT NOT NULL DEFAULT '',
                avatar_score REAL NOT NULL DEFAULT 0,
                avatar_locked INTEGER NOT NULL DEFAULT 0,
                is_hidden INTEGER NOT NULL DEFAULT 0,
                descriptor BLOB,
                created_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE photo_faces (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                item_id TEXT NOT NULL,
                person_id INTEGER NOT NULL,
                confidence REAL NOT NULL DEFAULT 1.0,
                frame_time_us INTEGER NOT NULL DEFAULT 0,
                UNIQUE(item_id, person_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_photo_faces_person ON photo_faces(person_id)")
        db.execSQL("CREATE INDEX idx_photo_faces_item ON photo_faces(item_id)")
        db.execSQL("CREATE TABLE face_scanned_photos (item_id TEXT PRIMARY KEY)")

        db.execSQL(
            """
            CREATE TABLE index_runs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                started_at_ms INTEGER NOT NULL,
                finished_at_ms INTEGER NOT NULL,
                trigger_reason TEXT NOT NULL,
                items_scanned INTEGER NOT NULL,
                embeddings_generated INTEGER NOT NULL,
                accelerator TEXT NOT NULL,
                status TEXT NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE proposed_actions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL,
                title TEXT NOT NULL,
                notes TEXT NOT NULL DEFAULT '',
                date_time_label TEXT NOT NULL DEFAULT '',
                start_epoch_ms INTEGER NOT NULL DEFAULT 0,
                end_epoch_ms INTEGER NOT NULL DEFAULT 0,
                location TEXT NOT NULL DEFAULT '',
                source_item_id TEXT NOT NULL DEFAULT '',
                source_title TEXT NOT NULL DEFAULT '',
                model_name TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'PENDING',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL DEFAULT 0,
                sync_key TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_proposals_status ON proposed_actions(status, created_at_ms DESC)")
        db.execSQL("CREATE INDEX idx_proposals_sync_key ON proposed_actions(sync_key)")
        db.execSQL(
            """
            CREATE TABLE proposal_tombstones (
                sync_key TEXT PRIMARY KEY,
                deleted_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("DROP TABLE IF EXISTS indexed_items_fts")
            db.execSQL(
                """
                CREATE VIRTUAL TABLE indexed_items_fts USING fts4(
                    item_id,
                    title,
                    subtitle,
                    body_text,
                    tags,
                    tokenize=unicode61
                )
                """.trimIndent(),
            )
        }
        if (oldVersion < 3) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS people (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    is_named INTEGER NOT NULL DEFAULT 0,
                    avatar_path TEXT NOT NULL DEFAULT '',
                    descriptor BLOB,
                    created_at_ms INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS photo_faces (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    item_id TEXT NOT NULL,
                    person_id INTEGER NOT NULL,
                    confidence REAL NOT NULL DEFAULT 1.0,
                    UNIQUE(item_id, person_id)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_photo_faces_person ON photo_faces(person_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_photo_faces_item ON photo_faces(item_id)")
        }
        if (oldVersion < 4) {
            db.execSQL("CREATE TABLE IF NOT EXISTS face_scanned_photos (item_id TEXT PRIMARY KEY)")
        }
        if (oldVersion < 5) {
            runCatching {
                db.execSQL("ALTER TABLE people ADD COLUMN contact_uri TEXT NOT NULL DEFAULT ''")
            }
        }
        if (oldVersion < 6) {
            runCatching {
                db.execSQL("ALTER TABLE indexed_items ADD COLUMN short_description TEXT NOT NULL DEFAULT ''")
            }
        }
        if (oldVersion < 7) {
            // Upgrade face clustering to MobileFaceNet 192-dim: clear old non-FaceNet clusters so they rebuild cleanly
            runCatching {
                db.execSQL("DELETE FROM photo_faces")
                db.execSQL("DELETE FROM people")
                db.execSQL("DELETE FROM face_scanned_photos")
            }
        }
        if (oldVersion < 8) {
            runCatching { db.execSQL("ALTER TABLE people ADD COLUMN relationship TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE people ADD COLUMN avatar_score REAL NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE people ADD COLUMN avatar_locked INTEGER NOT NULL DEFAULT 0") }
        }
        if (oldVersion < 9) {
            runCatching { db.execSQL("ALTER TABLE people ADD COLUMN is_hidden INTEGER NOT NULL DEFAULT 0") }
        }
        if (oldVersion < 10) {
            runCatching { db.execSQL("ALTER TABLE photo_faces ADD COLUMN frame_time_us INTEGER NOT NULL DEFAULT 0") }
        }
        if (oldVersion < 11) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS proposed_actions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    kind TEXT NOT NULL,
                    title TEXT NOT NULL,
                    notes TEXT NOT NULL DEFAULT '',
                    date_time_label TEXT NOT NULL DEFAULT '',
                    start_epoch_ms INTEGER NOT NULL DEFAULT 0,
                    end_epoch_ms INTEGER NOT NULL DEFAULT 0,
                    location TEXT NOT NULL DEFAULT '',
                    source_item_id TEXT NOT NULL DEFAULT '',
                    source_title TEXT NOT NULL DEFAULT '',
                    model_name TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    created_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_proposals_status ON proposed_actions(status, created_at_ms DESC)")
        }
        if (oldVersion < 12) {
            runCatching { db.execSQL("ALTER TABLE proposed_actions ADD COLUMN updated_at_ms INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE proposed_actions ADD COLUMN sync_key TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("UPDATE proposed_actions SET updated_at_ms = created_at_ms WHERE updated_at_ms = 0") }
            runCatching {
                db.rawQuery("SELECT id, kind, title, date_time_label FROM proposed_actions WHERE sync_key = ''", null).use { c ->
                    while (c.moveToNext()) {
                        val rowId = c.getLong(0)
                        val kind = ProposedActionKind.fromKey(c.getString(1))
                        val title = c.getString(2).orEmpty()
                        val dt = c.getString(3).orEmpty()
                        val key = computeProposalSyncKey(kind, title, dt)
                        val cv = ContentValues().apply { put("sync_key", key) }
                        db.update("proposed_actions", cv, "id = ?", arrayOf(rowId.toString()))
                    }
                }
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_proposals_sync_key ON proposed_actions(sync_key)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS proposal_tombstones (
                    sync_key TEXT PRIMARY KEY,
                    deleted_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }
    }

    fun getModifiedMap(type: IndexedType): Map<String, Long> {
        val map = HashMap<String, Long>()
        readableDatabase.rawQuery(
            "SELECT id, modified_ms FROM indexed_items WHERE type = ?",
            arrayOf(type.key),
        ).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0)] = c.getLong(1)
            }
        }
        return map
    }

    fun upsertItem(item: IndexedItem) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("id", item.id)
                put("type", item.type.key)
                put("title", item.title)
                put("subtitle", item.subtitle)
                put("short_description", item.shortDescription)
                put("body_text", item.bodyText)
                put("tags", item.tags)
                put("uri", item.uri)
                put("mime_type", item.mimeType)
                put("path", item.path)
                put("size_bytes", item.sizeBytes)
                put("timestamp_ms", item.timestampMs)
                put("modified_ms", item.modifiedMs)
                put("indexed_at_ms", item.indexedAtMs)
                if (item.lat != null) put("lat", item.lat) else putNull("lat")
                if (item.lng != null) put("lng", item.lng) else putNull("lng")
                if (item.embedding != null) {
                    put("embedding", floatArrayToBytes(item.embedding))
                    put("embedding_dim", item.embeddingDim)
                    put("model_signature", item.modelSignature)
                } else {
                    putNull("embedding")
                    put("embedding_dim", 0)
                    put("model_signature", "")
                }
            }
            db.insertWithOnConflict("indexed_items", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            db.delete("indexed_items_fts", "item_id = ?", arrayOf(item.id))
            val ftsBody = listOf(item.shortDescription, item.bodyText)
                .filter { it.isNotBlank() }
                .joinToString("\n")
            val fts = ContentValues().apply {
                put("item_id", item.id)
                put("title", item.title)
                put("subtitle", item.subtitle)
                put("body_text", ftsBody)
                put("tags", item.tags)
            }
            db.insert("indexed_items_fts", null, fts)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun updateShortDescription(itemId: String, description: String) {
        val cv = ContentValues().apply { put("short_description", description.trim()) }
        writableDatabase.update("indexed_items", cv, "id = ?", arrayOf(itemId))
    }

    fun getItemsNeedingDescriptions(limit: Int = 80): List<IndexedItem> {
        val out = mutableListOf<IndexedItem>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM indexed_items
            WHERE id NOT LIKE 'peer:%'
              AND type IN ('FILE', 'PHOTO', 'VIDEO')
              AND (short_description = '' OR short_description IS NULL)
            ORDER BY timestamp_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) out += cursorToItem(c, includeEmbedding = false)
        }
        return out
    }

    fun findItemForDescribe(id: String?, uri: String?, path: String?): IndexedItem? {
        val (where, arg) = when {
            !id.isNullOrBlank() -> "id = ?" to id.trim()
            !uri.isNullOrBlank() -> "uri = ?" to uri.trim()
            !path.isNullOrBlank() -> {
                val clean = path.trim()
                val suffix = clean.substringAfter("/storage/emulated/0/", clean).trimStart('/')
                "(path = ? OR path = ? OR path LIKE ?)" to suffix
            }
            else -> return null
        }
        val sql = "SELECT * FROM indexed_items WHERE $where ORDER BY timestamp_ms DESC LIMIT 1"
        val args = if (!path.isNullOrBlank() && id.isNullOrBlank() && uri.isNullOrBlank()) {
            val clean = path.trim()
            val suffix = clean.substringAfter("/storage/emulated/0/", clean).trimStart('/')
            arrayOf(clean, suffix, "%/$suffix")
        } else {
            arrayOf(arg)
        }
        readableDatabase.rawQuery(sql, args).use { c ->
            return if (c.moveToFirst()) cursorToItem(c, includeEmbedding = false) else null
        }
    }

    fun updatePersonAvatarPath(
        personId: Long,
        avatarPath: String,
        avatarScore: Float? = null,
        locked: Boolean? = null,
    ) {
        val cv = ContentValues().apply {
            put("avatar_path", avatarPath)
            if (avatarScore != null) put("avatar_score", avatarScore)
            if (locked != null) put("avatar_locked", if (locked) 1 else 0)
        }
        writableDatabase.update("people", cv, "id = ?", arrayOf(personId.toString()))
    }

    fun updatePersonDescriptor(personId: Long, descriptor: FloatArray) {
        val cv = ContentValues().apply { put("descriptor", floatArrayToBytes(descriptor)) }
        writableDatabase.update("people", cv, "id = ?", arrayOf(personId.toString()))
    }

    fun resetFacesForReclustering() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("photo_faces", null, null)
            db.delete("people", null, null)
            db.delete("face_scanned_photos", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun updateEmbedding(itemId: String, vector: FloatArray, dim: Int, modelSignature: String) {
        val cv = ContentValues().apply {
            put("embedding", floatArrayToBytes(vector))
            put("embedding_dim", dim)
            put("model_signature", modelSignature)
        }
        writableDatabase.update("indexed_items", cv, "id = ?", arrayOf(itemId))
    }

    fun clearStaleEmbeddings(activeSignature: String, activeDim: Int) {
        val cv = ContentValues().apply {
            putNull("embedding")
            put("embedding_dim", 0)
            put("model_signature", "")
        }
        writableDatabase.update(
            "indexed_items",
            cv,
            "embedding IS NOT NULL AND (model_signature != ? OR embedding_dim != ?)",
            arrayOf(activeSignature, activeDim.toString()),
        )
    }

    fun clearAllEmbeddings() {
        val cv = ContentValues().apply {
            putNull("embedding")
            put("embedding_dim", 0)
            put("model_signature", "")
        }
        writableDatabase.update("indexed_items", cv, null, null)
    }

    fun countPendingEmbeddings(): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM indexed_items WHERE id NOT LIKE 'peer:%' AND (embedding IS NULL OR embedding_dim = 0)",
            null,
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun getItemsNeedingEmbeddings(limit: Int = 250): List<IndexedItem> {
        val out = mutableListOf<IndexedItem>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM indexed_items
            WHERE id NOT LIKE 'peer:%' AND (embedding IS NULL OR embedding_dim = 0)
            ORDER BY timestamp_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out += cursorToItem(c, includeEmbedding = false)
            }
        }
        return out
    }

    fun pruneMissingIds(type: IndexedType, existingIds: Set<String>) {
        val current = getModifiedMap(type).keys.filterNot { it.startsWith("peer:") }.toSet()
        val toDelete = current - existingIds
        if (toDelete.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in toDelete) {
                db.delete("indexed_items", "id = ?", arrayOf(id))
                db.delete("indexed_items_fts", "item_id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun queryRecent(type: IndexedType? = null, limit: Int = 50): List<IndexedItem> {
        val out = mutableListOf<IndexedItem>()
        val sql = if (type != null) {
            "SELECT * FROM indexed_items WHERE type = ? ORDER BY timestamp_ms DESC LIMIT ?"
        } else {
            "SELECT * FROM indexed_items ORDER BY timestamp_ms DESC LIMIT ?"
        }
        val args = if (type != null) arrayOf(type.key, limit.toString()) else arrayOf(limit.toString())
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out += cursorToItem(c, includeEmbedding = false)
        }
        return out
    }

    /**
     * Hybrid search combining SQLite FTS5 BM25 keyword matches with optional NPU semantic cosine similarity.
     */
    fun hybridSearch(
        query: String,
        typeFilter: IndexedType? = null,
        queryEmbedding: FloatArray? = null,
        modelSignature: String = "",
        embeddingDim: Int = 0,
        limit: Int = 40,
    ): List<SearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return queryRecent(typeFilter, limit).map { SearchHit(it, 1.0, "recent") }
        }

        val keywordScores = LinkedHashMap<String, Pair<IndexedItem, Double>>()
        val ftsQuery = buildFtsQuery(trimmed)
        if (ftsQuery.isNotEmpty()) {
            val typeClause = if (typeFilter != null) "AND i.type = ?" else ""
            val sql = """
                SELECT i.*
                FROM indexed_items_fts f
                JOIN indexed_items i ON i.id = f.item_id
                WHERE indexed_items_fts MATCH ? $typeClause
                ORDER BY i.timestamp_ms DESC
                LIMIT ?
            """.trimIndent()
            val args = buildList {
                add(ftsQuery)
                if (typeFilter != null) add(typeFilter.key)
                add((limit * 2).toString())
            }.toTypedArray()

            runCatching {
                readableDatabase.rawQuery(sql, args).use { c ->
                    var rankIdx = 0
                    while (c.moveToNext()) {
                        val item = cursorToItem(c, includeEmbedding = false)
                        val titleBoost = when {
                            item.title.equals(trimmed, ignoreCase = true) -> 1.0
                            item.title.startsWith(trimmed, ignoreCase = true) -> 0.88
                            item.title.contains(trimmed, ignoreCase = true) -> 0.78
                            item.tags.contains(trimmed, ignoreCase = true) -> 0.68
                            else -> 0.58
                        }
                        val score = (titleBoost - rankIdx * 0.002).coerceAtLeast(0.1)
                        keywordScores[item.id] = item to score
                        rankIdx++
                    }
                }
            }
        }

        // Substring fallback if FTS5 returned few results (e.g. filenames with underscores/extensions)
        if (keywordScores.size < limit) {
            val likeArg = "%$trimmed%"
            val typeClause = if (typeFilter != null) "AND type = ?" else ""
            val sql = """
                SELECT * FROM indexed_items
                WHERE (title LIKE ? OR subtitle LIKE ? OR tags LIKE ? OR path LIKE ?) $typeClause
                ORDER BY timestamp_ms DESC
                LIMIT ?
            """.trimIndent()
            val args = buildList {
                add(likeArg); add(likeArg); add(likeArg); add(likeArg)
                if (typeFilter != null) add(typeFilter.key)
                add(limit.toString())
            }.toTypedArray()

            readableDatabase.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    val item = cursorToItem(c, includeEmbedding = false)
                    if (item.id !in keywordScores) {
                        val boost = if (item.title.startsWith(trimmed, ignoreCase = true)) 0.72 else 0.52
                        keywordScores[item.id] = item to boost
                    }
                }
            }
        }

        // Semantic vector search over items embedded with the matching NPU model space
        val semanticScores = LinkedHashMap<String, Pair<IndexedItem, Double>>()
        if (queryEmbedding != null && queryEmbedding.isNotEmpty() && modelSignature.isNotEmpty() && embeddingDim > 0) {
            val typeClause = if (typeFilter != null) "AND type = ?" else ""
            val sql = """
                SELECT * FROM indexed_items
                WHERE embedding IS NOT NULL AND model_signature = ? AND embedding_dim = ? $typeClause
                ORDER BY timestamp_ms DESC
                LIMIT 2500
            """.trimIndent()
            val args = buildList {
                add(modelSignature)
                add(embeddingDim.toString())
                if (typeFilter != null) add(typeFilter.key)
            }.toTypedArray()

            readableDatabase.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    val item = cursorToItem(c, includeEmbedding = true)
                    val vec = item.embedding ?: continue
                    val sim = cosineSimilarity(queryEmbedding, vec)
                    if (sim >= 0.28) {
                        semanticScores[item.id] = item.copy(embedding = null) to sim
                    }
                }
            }
        }

        val allIds = (keywordScores.keys + semanticScores.keys).toSet()
        val combined = allIds.mapNotNull { id ->
            val kw = keywordScores[id]
            val sem = semanticScores[id]
            val item = kw?.first ?: sem?.first ?: return@mapNotNull null
            val score: Double
            val source: String
            when {
                kw != null && sem != null -> {
                    score = (kw.second * 0.45) + (sem.second * 0.75)
                    source = "hybrid"
                }
                sem != null -> {
                    score = sem.second
                    source = "semantic"
                }
                else -> {
                    score = kw!!.second
                    source = "keyword"
                }
            }
            SearchHit(item = item, score = score, matchSource = source)
        }

        return combined.sortedByDescending { it.score }.take(limit)
    }

    fun getStats(prefs: IndexPreferences): IndexStats {
        var total = 0
        var embedded = 0
        val counts = LinkedHashMap<IndexedType, Int>()
        readableDatabase.rawQuery(
            "SELECT type, COUNT(*), SUM(CASE WHEN embedding IS NOT NULL AND embedding_dim > 0 THEN 1 ELSE 0 END) FROM indexed_items GROUP BY type",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val type = IndexedType.fromKey(c.getString(0)) ?: continue
                val count = c.getInt(1)
                val emb = c.getInt(2)
                counts[type] = count
                total += count
                embedded += emb
            }
        }

        var lastRunMs = 0L
        var lastSummary = "Waiting for nighttime charging window"
        readableDatabase.rawQuery(
            "SELECT finished_at_ms, items_scanned, embeddings_generated, status FROM index_runs ORDER BY id DESC LIMIT 1",
            null,
        ).use { c ->
            if (c.moveToFirst()) {
                lastRunMs = c.getLong(0)
                val scanned = c.getInt(1)
                val emb = c.getInt(2)
                val status = c.getString(3)
                lastSummary = "$status • $scanned scanned, $emb NPU vectors"
            }
        }

        return IndexStats(
            totalItems = total,
            embeddedItems = embedded,
            countsByType = counts,
            lastRunTimestampMs = lastRunMs,
            lastRunSummary = lastSummary,
            activeModelSignature = prefs.activeModelSignature,
            activeEmbeddingDim = prefs.activeEmbeddingDim,
        )
    }

    fun recordRun(
        startedAtMs: Long,
        finishedAtMs: Long,
        trigger: String,
        itemsScanned: Int,
        embeddingsGenerated: Int,
        accelerator: String,
        status: String,
    ) {
        val cv = ContentValues().apply {
            put("started_at_ms", startedAtMs)
            put("finished_at_ms", finishedAtMs)
            put("trigger_reason", trigger)
            put("items_scanned", itemsScanned)
            put("embeddings_generated", embeddingsGenerated)
            put("accelerator", accelerator)
            put("status", status)
        }
        writableDatabase.insert("index_runs", null, cv)
    }

    fun getRecentRuns(limit: Int = 10): List<IndexRunRecord> {
        val out = mutableListOf<IndexRunRecord>()
        readableDatabase.rawQuery(
            "SELECT id, started_at_ms, finished_at_ms, trigger_reason, items_scanned, embeddings_generated, accelerator, status FROM index_runs ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out += IndexRunRecord(
                    id = c.getLong(0),
                    startedAtMs = c.getLong(1),
                    finishedAtMs = c.getLong(2),
                    trigger = c.getString(3),
                    itemsScanned = c.getInt(4),
                    embeddingsGenerated = c.getInt(5),
                    accelerator = c.getString(6),
                    status = c.getString(7),
                )
            }
        }
        return out
    }

    /**
     * Zero-Trust default-deny: an external app is NEVER allowed unless explicitly enabled by the user.
     */
    fun isClientAllowed(packageName: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT allowed FROM client_apps WHERE package_name = ?",
            arrayOf(packageName),
        ).use { c ->
            if (c.moveToFirst()) return c.getInt(0) != 0
        }
        return false
    }

    fun recordBlockedAttempt(packageName: String) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL(
            """
            INSERT INTO client_apps (package_name, allowed, query_count, last_query_ms)
            VALUES (?, 0, 0, ?)
            ON CONFLICT(package_name) DO UPDATE SET last_query_ms = excluded.last_query_ms
            """.trimIndent(),
            arrayOf<Any>(packageName, now),
        )
    }

    fun recordClientQuery(packageName: String) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL(
            """
            INSERT INTO client_apps (package_name, allowed, query_count, last_query_ms)
            VALUES (?, 0, 1, ?)
            ON CONFLICT(package_name) DO UPDATE SET
                query_count = query_count + 1,
                last_query_ms = excluded.last_query_ms
            """.trimIndent(),
            arrayOf<Any>(packageName, now),
        )
    }

    // --- People & Face Clustering ---

    fun getAllPeopleWithDescriptors(): List<Pair<PersonCluster, FloatArray?>> {
        val out = mutableListOf<Pair<PersonCluster, FloatArray?>>()
        readableDatabase.rawQuery(
            """
            SELECT
                p.id,
                p.name,
                p.is_named,
                p.avatar_path,
                p.contact_uri,
                p.relationship,
                p.avatar_score,
                p.avatar_locked,
                p.is_hidden,
                p.descriptor,
                COUNT(f.item_id) AS cnt,
                COUNT(DISTINCT date(i.timestamp_ms / 1000, 'unixepoch', 'localtime')) AS distinct_days
            FROM people p
            LEFT JOIN photo_faces f ON f.person_id = p.id
            LEFT JOIN indexed_items i ON i.id = f.item_id
            GROUP BY p.id
            ORDER BY p.is_named DESC, cnt DESC, distinct_days DESC, p.id ASC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val descBytes = c.getBlob(9)
                val cluster = PersonCluster(
                    id = c.getLong(0),
                    name = c.getString(1),
                    isNamed = c.getInt(2) != 0,
                    avatarPath = c.getString(3),
                    contactUri = c.getString(4).orEmpty(),
                    relationship = c.getString(5).orEmpty(),
                    avatarScore = c.getFloat(6),
                    avatarLocked = c.getInt(7) != 0,
                    isHidden = c.getInt(8) != 0,
                    photoCount = c.getInt(10),
                    distinctDays = c.getInt(11),
                )
                out += cluster to descBytes?.let(::bytesToFloatArray)
            }
        }
        return out
    }

    /**
     * Returns People sorted with named people first, then by most photo appearances.
     * Excludes hidden people by default, and excludes unnamed single-day people unless enabled.
     */
    fun getPeople(
        includeSingleDayUnnamed: Boolean = false,
        includeHidden: Boolean = false,
    ): List<PersonCluster> {
        val all = getAllPeopleWithDescriptors().map { it.first }
        return filterPeople(
            people = all,
            includeSingleDayUnnamed = includeSingleDayUnnamed,
            includeHidden = includeHidden,
        )
    }

    fun personExists(personId: Long): Boolean {
        if (personId <= 0L) return false
        readableDatabase.rawQuery(
            "SELECT 1 FROM people WHERE id = ? LIMIT 1",
            arrayOf(personId.toString()),
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun getPersonAvatarPath(personId: Long): String? {
        if (personId <= 0L) return null
        readableDatabase.rawQuery(
            "SELECT avatar_path FROM people WHERE id = ? LIMIT 1",
            arrayOf(personId.toString()),
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0).orEmpty() else null
        }
    }

    fun getHiddenPeople(): List<PersonCluster> {
        return getAllPeopleWithDescriptors()
            .map { it.first }
            .filter { it.isHidden }
    }

    fun setPersonHidden(personId: Long, hidden: Boolean) {
        val cv = ContentValues().apply {
            put("is_hidden", if (hidden) 1 else 0)
        }
        writableDatabase.update("people", cv, "id = ?", arrayOf(personId.toString()))
    }

    /**
     * Resets all contact links, names, and relationships across all People clusters
     * without deleting face clusters or requiring a full photo re-scan.
     */
    fun resetAllContactLinks() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                """
                UPDATE people
                SET name = 'Person ' || id,
                    is_named = 0,
                    contact_uri = '',
                    relationship = ''
                """.trimIndent(),
            )
            val itemIds = mutableListOf<String>()
            db.rawQuery("SELECT DISTINCT item_id FROM photo_faces", null).use { c ->
                while (c.moveToNext()) itemIds += c.getString(0)
            }
            for (itemId in itemIds) {
                refreshPhotoPeopleTags(db, itemId)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    data class PeopleSyncImportResult(
        val received: Int,
        val matched: Int,
        val created: Int,
        val merged: Int,
    )

    /**
     * Exports a compact, photo-free People Identity Graph JSON for end-to-end encrypted sync
     * across devices (via Better Ecosystem Services). Only includes people with a name,
     * relationship, hidden flag, or valid face descriptor (capped at 160 to stay well under Binder limits).
     */
    fun exportPeopleSyncJson(maxPeople: Int = 160): String {
        val all = getAllPeopleWithDescriptors()
            .filter { (p, desc) -> p.isNamed || p.isHidden || p.relationship.isNotBlank() || (desc != null && desc.isNotEmpty()) }
            .take(maxPeople)
        val arr = org.json.JSONArray()
        for ((p, desc) in all) {
            val obj = org.json.JSONObject().apply {
                put("name", p.name)
                put("is_named", p.isNamed)
                put("relationship", p.relationship)
                put("is_hidden", p.isHidden)
                put("photo_count", p.photoCount)
                if (desc != null && desc.isNotEmpty()) {
                    put("dim", desc.size)
                    put(
                        "descriptor_b64",
                        android.util.Base64.encodeToString(
                            floatArrayToBytes(desc),
                            android.util.Base64.NO_WRAP,
                        ),
                    )
                }
            }
            arr.put(obj)
        }
        return org.json.JSONObject()
            .put("version", 1)
            .put("exported_at_ms", System.currentTimeMillis())
            .put("people", arr)
            .toString()
    }

    /**
     * Imports a People Identity Graph JSON from a paired device:
     * - Matches incoming people by exact name OR by ArcFace/MobileFaceNet centroid cosine similarity >= 0.42
     * - Automatically applies names, relationships, hidden flags, and merges duplicate clusters
     * - Pre-seeds named/hidden people with valid centroids even if this device hasn't seen them yet
     */
    fun importPeopleSyncJson(rawJson: String): PeopleSyncImportResult {
        val root = runCatching { org.json.JSONObject(rawJson) }.getOrNull()
            ?: return PeopleSyncImportResult(0, 0, 0, 0)
        val arr = root.optJSONArray("people")
            ?: return PeopleSyncImportResult(0, 0, 0, 0)

        var matched = 0
        var created = 0
        var merged = 0

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val incName = obj.optString("name").trim()
            val incIsNamed = obj.optBoolean("is_named", false) && incName.isNotEmpty()
            val incRel = obj.optString("relationship").trim()
            val incHidden = obj.optBoolean("is_hidden", false)
            val incPhotoCount = obj.optInt("photo_count", 1).coerceAtLeast(1)
            val b64 = obj.optString("descriptor_b64")
            val incDesc = if (b64.isNotEmpty()) {
                runCatching {
                    bytesToFloatArray(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
                }.getOrNull()
            } else {
                null
            }

            // Skip completely anonymous unhidden entries with no metadata
            if (!incIsNamed && !incHidden && incRel.isEmpty()) continue

            val localAll = getAllPeopleWithDescriptors()
            val matchedIds = LinkedHashSet<Long>()

            // 1. Exact named match
            if (incIsNamed) {
                localAll.filter { (p, _) -> p.isNamed && p.name.equals(incName, ignoreCase = true) }
                    .forEach { matchedIds += it.first.id }
            }

            // 2. Centroid similarity match (ArcFace 512-dim >= 0.42, MobileFaceNet 192-dim >= 0.52)
            if (incDesc != null && incDesc.isNotEmpty()) {
                val threshold = if (incDesc.size >= 512) 0.42 else 0.52
                var bestId: Long? = null
                var bestSim = threshold
                for ((p, desc) in localAll) {
                    if (desc == null || desc.size != incDesc.size) continue
                    val sim = cosineSimilarity(incDesc, desc)
                    if (sim >= bestSim) {
                        bestSim = sim
                        bestId = p.id
                    }
                }
                if (bestId != null) matchedIds += bestId
            }

            if (matchedIds.isNotEmpty()) {
                matched++
                val ids = matchedIds.toList()
                var targetId = ids.first()
                for (extraIdx in 1 until ids.size) {
                    targetId = mergePeople(sourcePersonId = ids[extraIdx], targetPersonId = targetId)
                    merged++
                }

                // Apply synced metadata & blend centroid
                val current = getAllPeopleWithDescriptors().firstOrNull { it.first.id == targetId }
                if (current != null) {
                    val (localPerson, localDesc) = current
                    val db = writableDatabase
                    db.beginTransaction()
                    try {
                        val cv = ContentValues()
                        if (incIsNamed && !localPerson.isNamed) {
                            cv.put("name", incName)
                            cv.put("is_named", 1)
                        }
                        if (incRel.isNotEmpty() && localPerson.relationship.isBlank()) {
                            cv.put("relationship", incRel)
                        }
                        if (incHidden && !localPerson.isHidden) {
                            cv.put("is_hidden", 1)
                        }
                        val blended = blendDescriptors(localDesc, localPerson.photoCount, incDesc, incPhotoCount)
                        if (blended != null && localDesc != null && blended.size == localDesc.size) {
                            cv.put("descriptor", floatArrayToBytes(blended))
                        } else if (localDesc == null && incDesc != null) {
                            cv.put("descriptor", floatArrayToBytes(incDesc))
                        }
                        if (cv.size() > 0) {
                            db.update("people", cv, "id = ?", arrayOf(targetId.toString()))
                            val itemIds = mutableListOf<String>()
                            db.rawQuery(
                                "SELECT item_id FROM photo_faces WHERE person_id = ?",
                                arrayOf(targetId.toString()),
                            ).use { c ->
                                while (c.moveToNext()) itemIds += c.getString(0)
                            }
                            for (itemId in itemIds) {
                                refreshPhotoPeopleTags(db, itemId)
                            }
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
            } else if (incDesc != null && incDesc.isNotEmpty() && (incIsNamed || incHidden)) {
                // Pre-seed identity centroid so future face scans on this device immediately recognize them
                val cv = ContentValues().apply {
                    put("name", incName.ifBlank { "Hidden Person" })
                    put("is_named", if (incIsNamed) 1 else 0)
                    put("avatar_path", "")
                    put("contact_uri", "")
                    put("relationship", incRel)
                    put("avatar_score", 0f)
                    put("avatar_locked", 0)
                    put("is_hidden", if (incHidden) 1 else 0)
                    put("descriptor", floatArrayToBytes(incDesc))
                    put("created_at_ms", System.currentTimeMillis())
                }
                writableDatabase.insert("people", null, cv)
                created++
            }
        }

        return PeopleSyncImportResult(
            received = arr.length(),
            matched = matched,
            created = created,
            merged = merged,
        )
    }

    /**
     * Keeps notification history strictly limited to the last 24 hours.
     */
    fun pruneNotificationsOlderThan24Hours() {
        val cutoff = System.currentTimeMillis() - 24L * 3600L * 1000L
        val db = writableDatabase
        db.beginTransaction()
        try {
            val staleIds = mutableListOf<String>()
            db.rawQuery(
                "SELECT id FROM indexed_items WHERE type = 'NOTIFICATION' AND timestamp_ms < ?",
                arrayOf(cutoff.toString()),
            ).use { c ->
                while (c.moveToNext()) staleIds += c.getString(0)
            }
            for (id in staleIds) {
                db.delete("indexed_items", "id = ?", arrayOf(id))
                db.delete("indexed_items_fts", "item_id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun createPerson(
        name: String,
        avatarPath: String,
        descriptor: FloatArray,
        avatarScore: Float = 0f,
    ): Long {
        val cv = ContentValues().apply {
            put("name", name)
            put("is_named", 0)
            put("avatar_path", avatarPath)
            put("avatar_score", avatarScore)
            put("avatar_locked", 0)
            put("descriptor", floatArrayToBytes(descriptor))
            put("created_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.insert("people", null, cv)
    }

    fun linkPhotoFace(itemId: String, personId: Long, confidence: Float, frameTimeUs: Long = 0L) {
        val cv = ContentValues().apply {
            put("item_id", itemId)
            put("person_id", personId)
            put("confidence", confidence)
            put("frame_time_us", frameTimeUs)
        }
        writableDatabase.insertWithOnConflict("photo_faces", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun renamePerson(
        personId: Long,
        rawName: String,
        contactUri: String = "",
        relationship: String? = null,
    ): Long {
        val clean = rawName.trim()
        val cleanRel = relationship?.trim()
        val cleanContact = contactUri.trim()
        val db = writableDatabase
        var duplicateTargetId: Long? = null

        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                if (clean.isNotEmpty()) {
                    put("name", clean)
                    put("is_named", 1)
                }
                if (cleanContact.isNotEmpty()) put("contact_uri", cleanContact)
                if (cleanRel != null) put("relationship", cleanRel)
            }
            if (cv.size() > 0) {
                db.update("people", cv, "id = ?", arrayOf(personId.toString()))
            }

            // Check if another named person already shares this exact name or contact URI -> auto-merge
            if (clean.isNotEmpty()) {
                db.rawQuery(
                    """
                    SELECT id FROM people
                    WHERE id != ? AND is_named = 1 AND LOWER(TRIM(name)) = LOWER(?)
                    ORDER BY id ASC LIMIT 1
                    """.trimIndent(),
                    arrayOf(personId.toString(), clean),
                ).use { c ->
                    if (c.moveToFirst()) duplicateTargetId = c.getLong(0)
                }
            }
            if (duplicateTargetId == null && cleanContact.isNotEmpty()) {
                db.rawQuery(
                    """
                    SELECT id FROM people
                    WHERE id != ? AND contact_uri = ?
                    ORDER BY is_named DESC, id ASC LIMIT 1
                    """.trimIndent(),
                    arrayOf(personId.toString(), cleanContact),
                ).use { c ->
                    if (c.moveToFirst()) duplicateTargetId = c.getLong(0)
                }
            }

            if (duplicateTargetId == null) {
                val itemIds = mutableListOf<String>()
                db.rawQuery(
                    "SELECT item_id FROM photo_faces WHERE person_id = ?",
                    arrayOf(personId.toString()),
                ).use { c ->
                    while (c.moveToNext()) itemIds += c.getString(0)
                }
                for (itemId in itemIds) {
                    refreshPhotoPeopleTags(db, itemId)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        val targetId = duplicateTargetId
        return if (targetId != null) {
            mergePeople(
                sourcePersonId = personId,
                targetPersonId = targetId,
                preferredRelationship = cleanRel?.takeIf { it.isNotEmpty() },
            )
        } else {
            personId
        }
    }

    /**
     * Merges [sourcePersonId] into [targetPersonId]:
     * - Moves all photo_faces links (deduplicating group photos where both appeared)
     * - Blends and L2-normalizes their ArcFace/MobileFaceNet descriptor centroids
     * - Keeps the locked or highest-quality cover avatar, contact URI, and relationship
     * - Deletes [sourcePersonId] and refreshes FTS4 people tags on all merged photos
     * Returns the surviving [targetPersonId].
     */
    fun mergePeople(
        sourcePersonId: Long,
        targetPersonId: Long,
        preferredRelationship: String? = null,
    ): Long {
        if (sourcePersonId == targetPersonId) return targetPersonId
        val db = writableDatabase
        var avatarToDelete: String? = null

        db.beginTransaction()
        try {
            data class PersonRow(
                val id: Long,
                val name: String,
                val isNamed: Boolean,
                val avatarPath: String,
                val contactUri: String,
                val relationship: String,
                val avatarScore: Float,
                val avatarLocked: Boolean,
                val descriptor: FloatArray?,
                val photoCount: Int,
            )

            fun loadRow(id: Long): PersonRow? {
                return db.rawQuery(
                    """
                    SELECT p.id, p.name, p.is_named, p.avatar_path, p.contact_uri,
                           p.relationship, p.avatar_score, p.avatar_locked, p.descriptor,
                           (SELECT COUNT(*) FROM photo_faces f WHERE f.person_id = p.id) AS cnt
                    FROM people p WHERE p.id = ?
                    """.trimIndent(),
                    arrayOf(id.toString()),
                ).use { c ->
                    if (!c.moveToFirst()) return@use null
                    PersonRow(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty(),
                        isNamed = c.getInt(2) != 0,
                        avatarPath = c.getString(3).orEmpty(),
                        contactUri = c.getString(4).orEmpty(),
                        relationship = c.getString(5).orEmpty(),
                        avatarScore = c.getFloat(6),
                        avatarLocked = c.getInt(7) != 0,
                        descriptor = c.getBlob(8)?.let(::bytesToFloatArray),
                        photoCount = c.getInt(9),
                    )
                }
            }

            val source = loadRow(sourcePersonId) ?: return targetPersonId
            val target = loadRow(targetPersonId) ?: return sourcePersonId

            // 1. Reassign all photo_faces links from source -> target without violating PRIMARY KEY(item_id, person_id)
            db.execSQL(
                """
                INSERT OR IGNORE INTO photo_faces(item_id, person_id, confidence, frame_time_us)
                SELECT item_id, ?, confidence, frame_time_us FROM photo_faces WHERE person_id = ?
                """.trimIndent(),
                arrayOf<Any>(targetPersonId, sourcePersonId),
            )
            db.delete("photo_faces", "person_id = ?", arrayOf(sourcePersonId.toString()))

            // 2. Choose surviving metadata
            val mergedName = when {
                target.isNamed -> target.name
                source.isNamed -> source.name
                else -> target.name
            }
            val mergedIsNamed = target.isNamed || source.isNamed
            val mergedContact = target.contactUri.ifBlank { source.contactUri }
            val mergedRelationship = preferredRelationship?.takeIf { it.isNotBlank() }
                ?: target.relationship.ifBlank { source.relationship }

            val keepSourceAvatar = when {
                target.avatarLocked -> false
                source.avatarLocked && source.avatarPath.isNotBlank() -> true
                target.avatarPath.isBlank() && source.avatarPath.isNotBlank() -> true
                source.avatarPath.isNotBlank() && source.avatarScore > target.avatarScore -> true
                else -> false
            }
            val mergedAvatarPath = if (keepSourceAvatar) source.avatarPath else target.avatarPath
            val mergedAvatarScore = if (keepSourceAvatar) source.avatarScore else target.avatarScore
            val mergedAvatarLocked = target.avatarLocked || source.avatarLocked

            val discardedAvatar = if (keepSourceAvatar) target.avatarPath else source.avatarPath
            if (discardedAvatar.isNotBlank() && discardedAvatar != mergedAvatarPath) {
                avatarToDelete = discardedAvatar
            }

            val mergedDescriptor = blendDescriptors(
                target.descriptor,
                target.photoCount,
                source.descriptor,
                source.photoCount,
            )

            // 3. Update target and remove source
            val upd = ContentValues().apply {
                put("name", mergedName)
                put("is_named", if (mergedIsNamed) 1 else 0)
                put("avatar_path", mergedAvatarPath)
                put("contact_uri", mergedContact)
                put("relationship", mergedRelationship)
                put("avatar_score", mergedAvatarScore)
                put("avatar_locked", if (mergedAvatarLocked) 1 else 0)
                if (mergedDescriptor != null) {
                    put("descriptor", floatArrayToBytes(mergedDescriptor))
                }
            }
            db.update("people", upd, "id = ?", arrayOf(targetPersonId.toString()))
            db.delete("people", "id = ?", arrayOf(sourcePersonId.toString()))

            // 4. Refresh FTS4 people tags for every photo now belonging to targetPersonId
            val itemIds = mutableListOf<String>()
            db.rawQuery(
                "SELECT item_id FROM photo_faces WHERE person_id = ?",
                arrayOf(targetPersonId.toString()),
            ).use { c ->
                while (c.moveToNext()) itemIds += c.getString(0)
            }
            for (itemId in itemIds) {
                refreshPhotoPeopleTags(db, itemId)
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        avatarToDelete?.let { path ->
            runCatching { java.io.File(path).delete() }
        }
        return targetPersonId
    }

    fun unlinkPhotoFace(itemId: String, personId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                "photo_faces",
                "item_id = ? AND person_id = ?",
                arrayOf(itemId, personId.toString()),
            )
            refreshPhotoPeopleTags(db, itemId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun addPhotoToPerson(itemId: String, personId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("item_id", itemId)
                put("person_id", personId)
                put("confidence", 1.0f)
            }
            db.insertWithOnConflict("photo_faces", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            refreshPhotoPeopleTags(db, itemId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun refreshPhotoPeopleTags(db: SQLiteDatabase, itemId: String) {
        val labels = mutableListOf<String>()
        db.rawQuery(
            """
            SELECT p.name, p.relationship, p.is_named FROM people p
            JOIN photo_faces f ON f.person_id = p.id
            WHERE f.item_id = ? AND (p.is_named = 1 OR p.relationship != '')
            """.trimIndent(),
            arrayOf(itemId),
        ).use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0)
                val rel = c.getString(1).orEmpty().trim()
                val isNamed = c.getInt(2) != 0
                val entry = when {
                    isNamed && rel.isNotBlank() -> "$n ($rel)"
                    isNamed -> n
                    rel.isNotBlank() -> rel
                    else -> ""
                }
                if (entry.isNotBlank()) labels += entry
            }
        }
        db.rawQuery(
            "SELECT title, subtitle, body_text, tags FROM indexed_items WHERE id = ?",
            arrayOf(itemId),
        ).use { c ->
            if (c.moveToFirst()) {
                val title = c.getString(0)
                val subtitle = c.getString(1)
                val body = c.getString(2)
                val existingTags = c.getString(3)
                val baseTags = existingTags.substringBefore(" | people:").trim()
                val updatedTags = if (labels.isNotEmpty()) {
                    "$baseTags | people: ${labels.joinToString(", ")}"
                } else {
                    baseTags
                }
                val upd = ContentValues().apply { put("tags", updatedTags) }
                db.update("indexed_items", upd, "id = ?", arrayOf(itemId))
                db.delete("indexed_items_fts", "item_id = ?", arrayOf(itemId))
                val fts = ContentValues().apply {
                    put("item_id", itemId)
                    put("title", title)
                    put("subtitle", subtitle)
                    put("body_text", body)
                    put("tags", updatedTags)
                }
                db.insert("indexed_items_fts", null, fts)
            }
        }
    }

    fun markPhotoFaceScanned(itemId: String) {
        val cv = ContentValues().apply { put("item_id", itemId) }
        writableDatabase.insertWithOnConflict("face_scanned_photos", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun countTotalFaceScanMedia(): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM indexed_items WHERE id NOT LIKE 'peer:%' AND type IN ('PHOTO', 'VIDEO') AND uri != ''",
            null,
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    fun countFaceScannedMedia(): Int {
        readableDatabase.rawQuery(
            """
            SELECT COUNT(*) FROM face_scanned_photos s
            JOIN indexed_items i ON i.id = s.item_id
            WHERE i.id NOT LIKE 'peer:%' AND i.type IN ('PHOTO', 'VIDEO')
            """.trimIndent(),
            null,
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    fun getMediaNeedingFaceScan(limit: Int = 250): List<Triple<String, IndexedType, String>> {
        val out = mutableListOf<Triple<String, IndexedType, String>>()
        readableDatabase.rawQuery(
            """
            SELECT i.id, i.type, i.uri FROM indexed_items i
            LEFT JOIN face_scanned_photos s ON s.item_id = i.id
            WHERE i.id NOT LIKE 'peer:%' AND i.type IN ('PHOTO', 'VIDEO') AND i.uri != '' AND s.item_id IS NULL
            ORDER BY i.timestamp_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val t = IndexedType.fromKey(c.getString(1)) ?: IndexedType.PHOTO
                out += Triple(c.getString(0), t, c.getString(2))
            }
        }
        return out
    }

    fun getIndexedContacts(limit: Int = 500): List<IndexedItem> {
        val out = mutableListOf<IndexedItem>()
        readableDatabase.rawQuery(
            "SELECT * FROM indexed_items WHERE type = 'CONTACT' ORDER BY title COLLATE NOCASE ASC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) out += cursorToItem(c, includeEmbedding = false)
        }
        return out
    }

    fun getPersonPhotoLinks(personId: Long, limit: Int = 200): List<PersonPhotoLink> {
        if (personId <= 0L) return emptyList()
        val out = mutableListOf<PersonPhotoLink>()
        readableDatabase.rawQuery(
            """
            SELECT i.*, f.confidence AS face_confidence, f.frame_time_us AS face_frame_time_us
            FROM indexed_items i
            JOIN photo_faces f ON f.item_id = i.id
            WHERE f.person_id = ?
            ORDER BY i.timestamp_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(personId.toString(), limit.coerceAtLeast(1).toString()),
        ).use { c ->
            val confIdx = c.getColumnIndex("face_confidence")
            val frameIdx = c.getColumnIndex("face_frame_time_us")
            while (c.moveToNext()) {
                val rawItem = cursorToItem(c, includeEmbedding = false)
                val conf = if (confIdx >= 0) c.getFloat(confIdx) else 1.0f
                val ft = if (frameIdx >= 0) c.getLong(frameIdx) else 0L
                val item = if (ft > 0L) rawItem.copy(videoFrameTimeUs = ft) else rawItem
                out += PersonPhotoLink(
                    item = item,
                    confidence = conf,
                    frameTimeUs = ft,
                )
            }
        }
        return out
    }

    fun getPhotosForPerson(personId: Long, limit: Int = 60): List<IndexedItem> {
        return getPersonPhotoLinks(personId, limit).map { it.item }
    }

    fun setClientAllowed(packageName: String, allowed: Boolean) {
        writableDatabase.execSQL(
            """
            INSERT INTO client_apps (package_name, allowed, query_count, last_query_ms)
            VALUES (?, ?, 0, 0)
            ON CONFLICT(package_name) DO UPDATE SET allowed = excluded.allowed
            """.trimIndent(),
            arrayOf<Any>(packageName, if (allowed) 1 else 0),
        )
    }

    fun getRecordedClients(): Map<String, Triple<Boolean, Int, Long>> {
        val map = LinkedHashMap<String, Triple<Boolean, Int, Long>>()
        readableDatabase.rawQuery(
            "SELECT package_name, allowed, query_count, last_query_ms FROM client_apps",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0)] = Triple(c.getInt(1) != 0, c.getInt(2), c.getLong(3))
            }
        }
        return map
    }

    private fun cursorToItem(c: Cursor, includeEmbedding: Boolean): IndexedItem {
        val embBytes = if (includeEmbedding) c.getBlob(c.getColumnIndexOrThrow("embedding")) else null
        val descIdx = c.getColumnIndex("short_description")
        return IndexedItem(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            type = IndexedType.fromKey(c.getString(c.getColumnIndexOrThrow("type"))) ?: IndexedType.FILE,
            title = c.getString(c.getColumnIndexOrThrow("title")),
            subtitle = c.getString(c.getColumnIndexOrThrow("subtitle")),
            shortDescription = if (descIdx >= 0) c.getString(descIdx).orEmpty() else "",
            bodyText = c.getString(c.getColumnIndexOrThrow("body_text")),
            tags = c.getString(c.getColumnIndexOrThrow("tags")),
            uri = c.getString(c.getColumnIndexOrThrow("uri")),
            mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
            path = c.getString(c.getColumnIndexOrThrow("path")),
            sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            modifiedMs = c.getLong(c.getColumnIndexOrThrow("modified_ms")),
            indexedAtMs = c.getLong(c.getColumnIndexOrThrow("indexed_at_ms")),
            lat = c.getColumnIndexOrThrow("lat").let { if (c.isNull(it)) null else c.getDouble(it) },
            lng = c.getColumnIndexOrThrow("lng").let { if (c.isNull(it)) null else c.getDouble(it) },
            embedding = embBytes?.let(::bytesToFloatArray),
            embeddingDim = c.getInt(c.getColumnIndexOrThrow("embedding_dim")),
            modelSignature = c.getString(c.getColumnIndexOrThrow("model_signature")),
        )
    }

    @Synchronized
    fun insertProposedAction(action: ProposedAction): Long {
        val effectiveSyncKey = action.syncKey.ifBlank {
            computeProposalSyncKey(action.kind, action.title, action.dateTimeLabel)
        }
        val effectiveUpdatedMs = if (action.updatedAtMs > 0L) action.updatedAtMs else action.createdAtMs
        val cv = ContentValues().apply {
            put("kind", action.kind.key)
            put("title", action.title)
            put("notes", action.notes)
            put("date_time_label", action.dateTimeLabel)
            put("start_epoch_ms", action.startEpochMs)
            put("end_epoch_ms", action.endEpochMs)
            put("location", action.location)
            put("source_item_id", action.sourceItemId)
            put("source_title", action.sourceTitle)
            put("model_name", action.modelName)
            put("status", action.status.key)
            put("created_at_ms", action.createdAtMs)
            put("updated_at_ms", effectiveUpdatedMs)
            put("sync_key", effectiveSyncKey)
        }
        val id = writableDatabase.insert("proposed_actions", null, cv)
        if (id > 0L) notifyProposalsChangedLocal()
        return id
    }

    @Synchronized
    fun getProposedActions(statusFilter: ProposalStatus? = null, limit: Int = 100): List<ProposedAction> {
        val list = mutableListOf<ProposedAction>()
        val sql = if (statusFilter != null) {
            "SELECT * FROM proposed_actions WHERE status = ? ORDER BY created_at_ms DESC LIMIT ?"
        } else {
            "SELECT * FROM proposed_actions ORDER BY created_at_ms DESC LIMIT ?"
        }
        val args = if (statusFilter != null) {
            arrayOf(statusFilter.key, limit.toString())
        } else {
            arrayOf(limit.toString())
        }
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                list.add(cursorToProposedAction(c))
            }
        }
        return list
    }

    private fun cursorToProposedAction(c: Cursor): ProposedAction {
        val kind = ProposedActionKind.fromKey(c.getString(c.getColumnIndexOrThrow("kind")))
        val title = c.getString(c.getColumnIndexOrThrow("title"))
        val dtLabel = c.getString(c.getColumnIndexOrThrow("date_time_label"))
        val createdMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms"))
        val updatedIdx = c.getColumnIndex("updated_at_ms")
        val updatedMs = if (updatedIdx >= 0) c.getLong(updatedIdx).takeIf { it > 0L } ?: createdMs else createdMs
        val syncKeyIdx = c.getColumnIndex("sync_key")
        val syncKey = if (syncKeyIdx >= 0) c.getString(syncKeyIdx).orEmpty() else ""
        return ProposedAction(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            kind = kind,
            title = title,
            notes = c.getString(c.getColumnIndexOrThrow("notes")),
            dateTimeLabel = dtLabel,
            startEpochMs = c.getLong(c.getColumnIndexOrThrow("start_epoch_ms")),
            endEpochMs = c.getLong(c.getColumnIndexOrThrow("end_epoch_ms")),
            location = c.getString(c.getColumnIndexOrThrow("location")),
            sourceItemId = c.getString(c.getColumnIndexOrThrow("source_item_id")),
            sourceTitle = c.getString(c.getColumnIndexOrThrow("source_title")),
            modelName = c.getString(c.getColumnIndexOrThrow("model_name")),
            status = ProposalStatus.fromKey(c.getString(c.getColumnIndexOrThrow("status"))),
            createdAtMs = createdMs,
            updatedAtMs = updatedMs,
            syncKey = syncKey.ifBlank { computeProposalSyncKey(kind, title, dtLabel) },
        )
    }

    @Synchronized
    fun hasProposalForSourceAndTitle(
        sourceItemId: String,
        title: String,
        kind: ProposedActionKind? = null,
        dateTimeLabel: String = "",
    ): Boolean {
        val cleanSource = sourceItemId.trim()
        val normTitle = normalizeForMatch(title)
        val candidateSyncKey = kind?.let { computeProposalSyncKey(it, title, dateTimeLabel) }.orEmpty()

        if (candidateSyncKey.isNotBlank()) {
            readableDatabase.rawQuery(
                "SELECT 1 FROM proposal_tombstones WHERE sync_key = ? LIMIT 1",
                arrayOf(candidateSyncKey),
            ).use { c ->
                if (c.moveToFirst()) return true
            }
        }

        readableDatabase.rawQuery(
            "SELECT source_item_id, title, sync_key FROM proposed_actions ORDER BY created_at_ms DESC LIMIT 250",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val existingSource = c.getString(0).orEmpty().trim()
                val existingTitle = c.getString(1).orEmpty()
                val existingSyncKey = c.getString(2).orEmpty()
                if (cleanSource.isNotBlank() && existingSource == cleanSource) return true
                if (candidateSyncKey.isNotBlank() && existingSyncKey == candidateSyncKey) return true
                if (normTitle.length >= 4 && normalizeForMatch(existingTitle) == normTitle) return true
            }
        }
        return false
    }

    @Synchronized
    fun updateProposalStatus(
        id: Long,
        status: ProposalStatus,
        updatedAtMs: Long = System.currentTimeMillis(),
    ) {
        val cv = ContentValues().apply {
            put("status", status.key)
            put("updated_at_ms", updatedAtMs)
        }
        val rows = writableDatabase.update("proposed_actions", cv, "id = ?", arrayOf(id.toString()))
        if (rows > 0) notifyProposalsChangedLocal()
    }

    /**
     * Cross-app action sync: marks matching PENDING proposals as APPROVED when the user
     * already executed the action inside a companion app (e.g. My Collection).
     */
    @Synchronized
    fun markProposalCompleted(
        sourceItemId: String,
        kind: ProposedActionKind? = null,
        titleHint: String = "",
    ): Int {
        val pending = getProposedActions(statusFilter = ProposalStatus.PENDING, limit = 100)
        if (pending.isEmpty()) return 0

        val cleanSource = sourceItemId.trim()
        val normHint = normalizeForMatch(titleHint)
        var updated = 0

        for (p in pending) {
            if (kind != null && p.kind != kind) continue
            val sourceMatches = cleanSource.isNotBlank() &&
                (p.sourceItemId == cleanSource || stripPeerPrefix(p.sourceItemId) == stripPeerPrefix(cleanSource))
            val titleMatches = if (normHint.length >= 4) {
                val pTitle = normalizeForMatch(p.title)
                val pSourceTitle = normalizeForMatch(p.sourceTitle)
                (pTitle.length >= 4 && (pTitle == normHint || pTitle.contains(normHint) || normHint.contains(pTitle))) ||
                    (pSourceTitle.length >= 4 && (pSourceTitle == normHint || pSourceTitle.contains(normHint) || normHint.contains(pSourceTitle)))
            } else {
                false
            }
            if (sourceMatches || titleMatches) {
                updateProposalStatus(p.id, ProposalStatus.APPROVED)
                updated++
            }
        }
        return updated
    }

    private fun normalizeForMatch(raw: String): String = normalizeProposalTitle(raw)

    @Synchronized
    fun deleteProposedAction(id: Long, deletedAtMs: Long = System.currentTimeMillis()) {
        val db = writableDatabase
        db.beginTransaction()
        var changed = false
        try {
            var syncKey = ""
            db.rawQuery(
                "SELECT kind, title, date_time_label, sync_key FROM proposed_actions WHERE id = ? LIMIT 1",
                arrayOf(id.toString()),
            ).use { c ->
                if (c.moveToFirst()) {
                    val existingKey = c.getString(3).orEmpty()
                    syncKey = existingKey.ifBlank {
                        computeProposalSyncKey(
                            ProposedActionKind.fromKey(c.getString(0)),
                            c.getString(1).orEmpty(),
                            c.getString(2).orEmpty(),
                        )
                    }
                }
            }
            if (syncKey.isNotBlank()) {
                val tcv = ContentValues().apply {
                    put("sync_key", syncKey)
                    put("deleted_at_ms", deletedAtMs)
                }
                db.insertWithOnConflict("proposal_tombstones", null, tcv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            changed = db.delete("proposed_actions", "id = ?", arrayOf(id.toString())) > 0
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (changed) notifyProposalsChangedLocal()
    }

    data class ProposalSyncImportResult(
        val received: Int,
        val inserted: Int,
        val updated: Int,
        val deleted: Int,
    )

    private fun buildProposalsSyncArraysLocked(
        db: SQLiteDatabase,
        limit: Int = 150,
    ): Pair<org.json.JSONArray, org.json.JSONArray> {
        val proposalsArr = org.json.JSONArray()
        db.rawQuery(
            "SELECT * FROM proposed_actions ORDER BY updated_at_ms DESC, created_at_ms DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 250).toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val p = cursorToProposedAction(c)
                proposalsArr.put(
                    org.json.JSONObject().apply {
                        put("sync_key", p.syncKey)
                        put("kind", p.kind.key)
                        put("title", p.title)
                        put("notes", p.notes)
                        put("date_time_label", p.dateTimeLabel)
                        put("start_epoch_ms", p.startEpochMs)
                        put("end_epoch_ms", p.endEpochMs)
                        put("location", p.location)
                        put("source_item_id", p.sourceItemId)
                        put("source_title", p.sourceTitle)
                        put("model_name", p.modelName)
                        put("status", p.status.key)
                        put("created_at_ms", p.createdAtMs)
                        put("updated_at_ms", p.updatedAtMs)
                    },
                )
            }
        }

        val cutoff = System.currentTimeMillis() - 60L * 24L * 3600L * 1000L
        val tombstonesArr = org.json.JSONArray()
        db.rawQuery(
            "SELECT sync_key, deleted_at_ms FROM proposal_tombstones WHERE deleted_at_ms >= ? ORDER BY deleted_at_ms DESC LIMIT 200",
            arrayOf(cutoff.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                tombstonesArr.put(
                    org.json.JSONObject()
                        .put("sync_key", c.getString(0))
                        .put("deleted_at_ms", c.getLong(1)),
                )
            }
        }
        return proposalsArr to tombstonesArr
    }

    /**
     * Exports all local proposals (Pending, Approved, Dismissed) and deletion tombstones
     * for real-time end-to-end encrypted cross-device sync via Better Ecosystem Services.
     */
    @Synchronized
    fun exportProposalsSyncJson(limit: Int = 150): Pair<String, Int> {
        val (proposalsArr, tombstonesArr) = buildProposalsSyncArraysLocked(readableDatabase, limit)
        val root = org.json.JSONObject()
            .put("version", 1)
            .put("exported_at_ms", System.currentTimeMillis())
            .put("proposals", proposalsArr)
            .put("tombstones", tombstonesArr)
        return root.toString() to (proposalsArr.length() + tombstonesArr.length())
    }

    /**
     * Imports proposals and tombstones from a paired device, applying conflict-free status sync
     * so dismissing, confirming, or removing an action on one device propagates to all paired devices.
     */
    @Synchronized
    fun importProposalsSyncJson(
        peerId: String,
        peerName: String,
        rawJson: String,
    ): ProposalSyncImportResult {
        val root = runCatching { org.json.JSONObject(rawJson) }.getOrNull()
            ?: return ProposalSyncImportResult(0, 0, 0, 0)
        val propArr = root.optJSONArray("proposals")
        val tombArr = root.optJSONArray("tombstones")
        if ((propArr == null || propArr.length() == 0) && (tombArr == null || tombArr.length() == 0)) {
            return ProposalSyncImportResult(0, 0, 0, 0)
        }
        val peerTag = peerId.replace(Regex("[^A-Za-z0-9]"), "").take(8).ifBlank { "remote" }
        val cleanPeer = peerName.trim().ifBlank { "Paired device" }
        val db = writableDatabase
        val result: ProposalSyncImportResult
        db.beginTransaction()
        try {
            result = mergeSyncedProposalsLocked(
                db = db,
                peerTag = peerTag,
                cleanPeer = cleanPeer,
                propArr = propArr,
                tombArr = tombArr,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (result.inserted > 0 || result.updated > 0 || result.deleted > 0) {
            notifyProposalsChangedLocal()
        }
        return result
    }

    private fun mergeSyncedProposalsLocked(
        db: SQLiteDatabase,
        peerTag: String,
        cleanPeer: String,
        propArr: org.json.JSONArray?,
        tombArr: org.json.JSONArray?,
    ): ProposalSyncImportResult {
        var inserted = 0
        var updated = 0
        var deleted = 0

        // Load current tombstones
        val tombstones = HashMap<String, Long>()
        db.rawQuery("SELECT sync_key, deleted_at_ms FROM proposal_tombstones", null).use { c ->
            while (c.moveToNext()) tombstones[c.getString(0)] = c.getLong(1)
        }

        // Load existing proposals for matching
        val existing = mutableListOf<ProposedAction>()
        db.rawQuery("SELECT * FROM proposed_actions ORDER BY updated_at_ms DESC LIMIT 400", null).use { c ->
            while (c.moveToNext()) existing += cursorToProposedAction(c)
        }

        // 1. Apply incoming tombstones (deletions)
        if (tombArr != null) {
            for (i in 0 until tombArr.length()) {
                val t = tombArr.optJSONObject(i) ?: continue
                val key = t.optString("sync_key").trim()
                val delMs = t.optLong("deleted_at_ms", 0L)
                if (key.isBlank() || delMs <= 0L) continue
                val prevDel = tombstones[key] ?: 0L
                if (delMs > prevDel) {
                    val cv = ContentValues().apply {
                        put("sync_key", key)
                        put("deleted_at_ms", delMs)
                    }
                    db.insertWithOnConflict("proposal_tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    tombstones[key] = delMs
                }
                val matchingRows = existing.filter { it.syncKey == key && it.updatedAtMs <= delMs }
                for (row in matchingRows) {
                    if (db.delete("proposed_actions", "id = ?", arrayOf(row.id.toString())) > 0) {
                        deleted++
                        existing.remove(row)
                    }
                }
            }
        }

        // 2. Apply incoming proposals & status updates
        val received = propArr?.length() ?: 0
        if (propArr != null) {
            for (i in 0 until propArr.length()) {
                val p = propArr.optJSONObject(i) ?: continue
                val pTitle = p.optString("title").trim()
                if (pTitle.length < 3) continue
                val kind = ProposedActionKind.fromKey(p.optString("kind"))
                val dtLabel = p.optString("date_time_label").trim()
                val syncKey = p.optString("sync_key").trim().ifBlank {
                    computeProposalSyncKey(kind, pTitle, dtLabel)
                }
                val incomingStatus = ProposalStatus.fromKey(p.optString("status", ProposalStatus.PENDING.key))
                val createdMs = p.optLong("created_at_ms", System.currentTimeMillis())
                val incomingUpdatedMs = p.optLong("updated_at_ms", createdMs).takeIf { it > 0L } ?: createdMs

                val tombMs = tombstones[syncKey]
                if (tombMs != null && tombMs >= incomingUpdatedMs) {
                    continue
                }

                val rawSrc = p.optString("source_item_id").trim()
                val canonicalIncomingSrc = stripPeerPrefix(rawSrc)
                val normIncomingTitle = normalizeProposalTitle(pTitle)
                val incomingDateDay = dtLabel.take(10).takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty()

                val matchIdx = existing.indexOfFirst { local ->
                    if (local.syncKey == syncKey) return@indexOfFirst true
                    if (canonicalIncomingSrc.isNotBlank() &&
                        stripPeerPrefix(local.sourceItemId) == canonicalIncomingSrc &&
                        normalizeProposalTitle(local.title) == normIncomingTitle
                    ) {
                        return@indexOfFirst true
                    }
                    if (local.kind == kind &&
                        normIncomingTitle.length >= 4 &&
                        normalizeProposalTitle(local.title) == normIncomingTitle
                    ) {
                        val localDateDay = local.dateTimeLabel.trim().take(10)
                            .takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty()
                        if (localDateDay.isBlank() || incomingDateDay.isBlank() || localDateDay == incomingDateDay) {
                            return@indexOfFirst true
                        }
                    }
                    false
                }

                if (matchIdx >= 0) {
                    val local = existing[matchIdx]
                    val (resolvedStatus, resolvedUpdatedMs) = resolveSyncedProposalStatus(
                        localStatus = local.status,
                        localUpdatedMs = local.updatedAtMs,
                        incomingStatus = incomingStatus,
                        incomingUpdatedMs = incomingUpdatedMs,
                    )
                    val needsUpdate = resolvedStatus != local.status ||
                        resolvedUpdatedMs > local.updatedAtMs ||
                        local.syncKey != syncKey
                    if (needsUpdate) {
                        val cv = ContentValues().apply {
                            put("status", resolvedStatus.key)
                            put("updated_at_ms", resolvedUpdatedMs)
                            if (local.syncKey.isBlank()) put("sync_key", syncKey)
                        }
                        db.update("proposed_actions", cv, "id = ?", arrayOf(local.id.toString()))
                        existing[matchIdx] = local.copy(
                            status = resolvedStatus,
                            updatedAtMs = resolvedUpdatedMs,
                            syncKey = local.syncKey.ifBlank { syncKey },
                        )
                        if (resolvedStatus != local.status) updated++
                    }
                } else {
                    val storedSrc = when {
                        rawSrc.isBlank() -> ""
                        rawSrc.startsWith("peer:") -> rawSrc
                        else -> "peer:$peerTag:$rawSrc"
                    }
                    val cv = ContentValues().apply {
                        put("kind", kind.key)
                        put("title", pTitle)
                        put("notes", p.optString("notes"))
                        put("date_time_label", dtLabel)
                        put("start_epoch_ms", p.optLong("start_epoch_ms", 0L))
                        put("end_epoch_ms", p.optLong("end_epoch_ms", 0L))
                        put("location", p.optString("location"))
                        put("source_item_id", storedSrc)
                        put("source_title", p.optString("source_title").ifBlank { cleanPeer })
                        put("model_name", p.optString("model_name").ifBlank { "Synced from $cleanPeer" })
                        put("status", incomingStatus.key)
                        put("created_at_ms", createdMs)
                        put("updated_at_ms", incomingUpdatedMs)
                        put("sync_key", syncKey)
                    }
                    val newId = db.insert("proposed_actions", null, cv)
                    if (newId > 0L) {
                        existing += ProposedAction(
                            id = newId,
                            kind = kind,
                            title = pTitle,
                            notes = p.optString("notes"),
                            dateTimeLabel = dtLabel,
                            startEpochMs = p.optLong("start_epoch_ms", 0L),
                            endEpochMs = p.optLong("end_epoch_ms", 0L),
                            location = p.optString("location"),
                            sourceItemId = storedSrc,
                            sourceTitle = p.optString("source_title").ifBlank { cleanPeer },
                            modelName = p.optString("model_name").ifBlank { "Synced from $cleanPeer" },
                            status = incomingStatus,
                            createdAtMs = createdMs,
                            updatedAtMs = incomingUpdatedMs,
                            syncKey = syncKey,
                        )
                        inserted++
                    }
                }
            }
        }
        return ProposalSyncImportResult(
            received = received,
            inserted = inserted,
            updated = updated,
            deleted = deleted,
        )
    }

    // --- Cross-Device Nighttime Scanned Index Sync (via Better Ecosystem Services) ---

    data class IndexSyncImportResult(
        val receivedItems: Int,
        val upsertedItems: Int,
        val proposalsImported: Int,
    )

    fun countPendingRawWork(): Int {
        val pendingEmb = countPendingEmbeddings()
        val pendingFaces = (countTotalFaceScanMedia() - countFaceScannedMedia()).coerceAtLeast(0)
        return pendingEmb + pendingFaces
    }

    /**
     * Exports a chunk of locally scanned & analyzed items (metadata, descriptions, OCR/text,
     * NPU embeddings, and pending action proposals) for encrypted overnight sync to paired devices.
     * Excludes items previously imported from other peers (`peer:%`) to prevent echo loops.
     */
    fun exportIndexSyncJson(
        sinceMs: Long = 0L,
        limit: Int = 25,
        offset: Int = 0,
    ): Pair<String, Int> {
        val itemsArr = org.json.JSONArray()
        readableDatabase.rawQuery(
            """
            SELECT * FROM indexed_items
            WHERE id NOT LIKE 'peer:%'
              AND indexed_at_ms >= ?
            ORDER BY indexed_at_ms DESC, timestamp_ms DESC
            LIMIT ? OFFSET ?
            """.trimIndent(),
            arrayOf(sinceMs.toString(), limit.coerceIn(1, 60).toString(), offset.coerceAtLeast(0).toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val item = cursorToItem(c, includeEmbedding = true)
                val obj = org.json.JSONObject().apply {
                    put("id", item.id)
                    put("type", item.type.key)
                    put("title", item.title.take(180))
                    put("subtitle", item.subtitle.take(180))
                    put("short_description", item.shortDescription.take(260))
                    put("body_text", item.bodyText.take(1200))
                    put("tags", item.tags.take(300))
                    put("mime_type", item.mimeType)
                    put("path", item.path.take(260))
                    put("size_bytes", item.sizeBytes)
                    put("timestamp_ms", item.timestampMs)
                    put("modified_ms", item.modifiedMs)
                    put("indexed_at_ms", item.indexedAtMs)
                    if (item.lat != null && item.lng != null) {
                        put("lat", item.lat)
                        put("lng", item.lng)
                    }
                    if (item.embedding != null && item.embedding.isNotEmpty()) {
                        put("embedding_dim", item.embeddingDim)
                        put("model_signature", item.modelSignature)
                        put(
                            "embedding_b64",
                            android.util.Base64.encodeToString(
                                floatArrayToBytes(item.embedding),
                                android.util.Base64.NO_WRAP,
                            ),
                        )
                    }
                }
                itemsArr.put(obj)
            }
        }

        val (proposalsArr, tombstonesArr) = if (offset == 0) {
            buildProposalsSyncArraysLocked(readableDatabase, limit = 100)
        } else {
            org.json.JSONArray() to org.json.JSONArray()
        }

        val hasMore = itemsArr.length() >= limit.coerceIn(1, 60)
        val root = org.json.JSONObject()
            .put("version", 1)
            .put("exported_at_ms", System.currentTimeMillis())
            .put("offset", offset)
            .put("has_more", hasMore)
            .put("items", itemsArr)
            .put("proposals", proposalsArr)
            .put("tombstones", tombstonesArr)
        return root.toString() to itemsArr.length()
    }

    /**
     * Imports a chunk of scanned/analyzed items and action proposals from a paired device.
     * Remote item IDs are namespaced under `peer:<peerTag>:` so they never collide with local
     * MediaStore/File IDs and are never pruned by local scans.
     */
    fun importIndexSyncJson(
        peerId: String,
        peerName: String,
        rawJson: String,
    ): IndexSyncImportResult {
        val root = runCatching { org.json.JSONObject(rawJson) }.getOrNull()
            ?: return IndexSyncImportResult(0, 0, 0)
        val arr = root.optJSONArray("items") ?: org.json.JSONArray()
        val peerTag = peerId.replace(Regex("[^A-Za-z0-9]"), "").take(8).ifBlank { "remote" }
        val cleanPeer = peerName.trim().ifBlank { "Paired device" }

        var upserted = 0
        var proposalsImported = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val origId = obj.optString("id").trim()
                if (origId.isEmpty() || origId.startsWith("peer:")) continue
                val type = IndexedType.fromKey(obj.optString("type")) ?: IndexedType.FILE
                val title = obj.optString("title").trim()
                if (title.isEmpty()) continue

                val embB64 = obj.optString("embedding_b64")
                val embDim = obj.optInt("embedding_dim", 0)
                val embVec = if (embB64.isNotBlank() && embDim > 0) {
                    runCatching {
                        bytesToFloatArray(android.util.Base64.decode(embB64, android.util.Base64.DEFAULT))
                    }.getOrNull()?.takeIf { it.size == embDim }
                } else {
                    null
                }

                val rawSub = obj.optString("subtitle").trim()
                val subtitle = if (rawSub.contains(cleanPeer, ignoreCase = true)) {
                    rawSub
                } else if (rawSub.isBlank()) {
                    cleanPeer
                } else {
                    "$cleanPeer • $rawSub"
                }
                val rawTags = obj.optString("tags").trim()
                val deviceTag = "device:$cleanPeer"
                val tags = if (rawTags.contains(deviceTag, ignoreCase = true)) rawTags else "$rawTags $deviceTag".trim()

                upsertItem(
                    IndexedItem(
                        id = "peer:$peerTag:$origId",
                        type = type,
                        title = title,
                        subtitle = subtitle,
                        shortDescription = obj.optString("short_description"),
                        bodyText = obj.optString("body_text"),
                        tags = tags,
                        uri = "",
                        mimeType = obj.optString("mime_type"),
                        path = obj.optString("path"),
                        sizeBytes = obj.optLong("size_bytes", 0L),
                        timestampMs = obj.optLong("timestamp_ms", 0L),
                        modifiedMs = obj.optLong("modified_ms", 0L),
                        indexedAtMs = obj.optLong("indexed_at_ms", System.currentTimeMillis()),
                        lat = if (obj.has("lat")) obj.optDouble("lat") else null,
                        lng = if (obj.has("lng")) obj.optDouble("lng") else null,
                        embedding = embVec,
                        embeddingDim = if (embVec != null) embDim else 0,
                        modelSignature = if (embVec != null) obj.optString("model_signature") else "",
                    ),
                )
                upserted++
            }

            val propArr = root.optJSONArray("proposals")
            val tombArr = root.optJSONArray("tombstones")
            val propMerge = mergeSyncedProposalsLocked(
                db = db,
                peerTag = peerTag,
                cleanPeer = cleanPeer,
                propArr = propArr,
                tombArr = tombArr,
            )
            proposalsImported = propMerge.inserted + propMerge.updated + propMerge.deleted
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        if (proposalsImported > 0) {
            notifyProposalsChangedLocal()
        }

        return IndexSyncImportResult(
            receivedItems = arr.length(),
            upsertedItems = upserted,
            proposalsImported = proposalsImported,
        )
    }

    @Synchronized
    fun checkpointForBackup() {
        runCatching {
            writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
    }

    companion object {
        const val DB_NAME = "system_intelligence_index.db"
        private const val DB_VERSION = 12

        private val _proposalsChangedVersion = MutableStateFlow(0L)
        val proposalsChangedVersion: StateFlow<Long> = _proposalsChangedVersion.asStateFlow()

        private fun notifyProposalsChangedLocal() {
            _proposalsChangedVersion.value = _proposalsChangedVersion.value + 1L
        }

        fun normalizeProposalTitle(raw: String): String =
            raw.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        fun stripPeerPrefix(sourceItemId: String): String {
            var cur = sourceItemId.trim()
            while (cur.startsWith("peer:")) {
                val afterPeer = cur.substring(5)
                val idx = afterPeer.indexOf(':')
                if (idx < 0) break
                cur = afterPeer.substring(idx + 1)
            }
            return cur
        }

        fun computeProposalSyncKey(
            kind: ProposedActionKind,
            title: String,
            dateTimeLabel: String = "",
        ): String {
            val normTitle = normalizeProposalTitle(title)
            val dateDay = dateTimeLabel.trim().take(10)
                .takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty()
            return buildString {
                append(kind.key)
                append('|')
                append(normTitle)
                if (dateDay.isNotBlank()) {
                    append('|')
                    append(dateDay)
                }
            }
        }

        /**
         * Conflict-free resolution for synced proposal statuses:
         * - Any confirmed/dismissed (non-PENDING) decision beats PENDING regardless of clock skew.
         * - Between two non-PENDING decisions (APPROVED vs REJECTED), Last-Write-Wins by updatedAtMs
         *   (with APPROVED breaking exact timestamp ties deterministically).
         */
        fun resolveSyncedProposalStatus(
            localStatus: ProposalStatus,
            localUpdatedMs: Long,
            incomingStatus: ProposalStatus,
            incomingUpdatedMs: Long,
        ): Pair<ProposalStatus, Long> {
            return when {
                localStatus == ProposalStatus.PENDING && incomingStatus != ProposalStatus.PENDING -> {
                    incomingStatus to maxOf(localUpdatedMs, incomingUpdatedMs)
                }
                localStatus != ProposalStatus.PENDING && incomingStatus == ProposalStatus.PENDING -> {
                    localStatus to localUpdatedMs
                }
                localStatus == incomingStatus -> {
                    localStatus to maxOf(localUpdatedMs, incomingUpdatedMs)
                }
                incomingUpdatedMs > localUpdatedMs -> {
                    incomingStatus to incomingUpdatedMs
                }
                incomingUpdatedMs < localUpdatedMs -> {
                    localStatus to localUpdatedMs
                }
                else -> {
                    val winner = if (localStatus == ProposalStatus.APPROVED || incomingStatus == ProposalStatus.APPROVED) {
                        ProposalStatus.APPROVED
                    } else {
                        incomingStatus
                    }
                    winner to maxOf(localUpdatedMs, incomingUpdatedMs)
                }
            }
        }

        @Volatile
        private var instance: IndexDatabase? = null

        fun getInstance(context: Context): IndexDatabase =
            instance ?: synchronized(this) {
                instance ?: IndexDatabase(context).also { instance = it }
            }

        fun replaceDatabaseFile(context: Context, restoredDbFile: java.io.File) {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
                val appCtx = context.applicationContext
                val target = appCtx.getDatabasePath(DB_NAME)
                target.parentFile?.mkdirs()
                java.io.File("${target.absolutePath}-wal").delete()
                java.io.File("${target.absolutePath}-shm").delete()
                java.io.File("${target.absolutePath}-journal").delete()
                restoredDbFile.copyTo(target, overwrite = true)
            }
        }

        fun floatArrayToBytes(values: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in values) buf.putFloat(v)
            return buf.array()
        }

        fun bytesToFloatArray(bytes: ByteArray): FloatArray {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = bytes.size / 4
            return FloatArray(count) { buf.getFloat() }
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
            if (a.size != b.size || a.isEmpty()) return 0.0
            var dot = 0.0
            var normA = 0.0
            var normB = 0.0
            for (i in a.indices) {
                val av = a[i].toDouble()
                val bv = b[i].toDouble()
                dot += av * bv
                normA += av * av
                normB += bv * bv
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom > 0.0) dot / denom else 0.0
        }

        fun blendDescriptors(
            vecA: FloatArray?,
            countA: Int,
            vecB: FloatArray?,
            countB: Int,
        ): FloatArray? {
            if (vecA == null || vecA.isEmpty()) return vecB
            if (vecB == null || vecB.isEmpty()) return vecA
            if (vecA.size != vecB.size) {
                return if (vecA.size >= vecB.size) vecA else vecB
            }
            val wA = countA.coerceAtLeast(1).toFloat()
            val wB = countB.coerceAtLeast(1).toFloat()
            val out = FloatArray(vecA.size)
            var sumSq = 0.0
            for (i in out.indices) {
                val v = (vecA[i] * wA) + (vecB[i] * wB)
                out[i] = v
                sumSq += v.toDouble() * v.toDouble()
            }
            val norm = sqrt(sumSq).toFloat()
            if (norm > 1e-6f) {
                for (i in out.indices) out[i] /= norm
            }
            return out
        }

        fun filterPeople(
            people: List<PersonCluster>,
            includeSingleDayUnnamed: Boolean = false,
            includeHidden: Boolean = false,
        ): List<PersonCluster> = people.filter { person ->
            (includeHidden || !person.isHidden) &&
                (includeSingleDayUnnamed || person.isNamed || person.distinctDays >= 2)
        }

        fun buildFtsQuery(raw: String): String {
            val tokens = raw.lowercase()
                .split(Regex("[^\\p{L}\\p{Nd}]+"))
                .filter { it.isNotBlank() }
                .take(8)
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}
