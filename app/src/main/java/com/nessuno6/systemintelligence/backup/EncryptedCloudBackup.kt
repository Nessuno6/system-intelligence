package com.nessuno6.systemintelligence.backup

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.npu.EncryptedGeminiKeyStore
import com.nessuno6.systemintelligence.npu.GeminiApiKeyEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

sealed class DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome()
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthOutcome()
    data class Error(val message: String) : DriveAuthOutcome()
}

data class RemoteDriveBackupInfo(
    val fileId: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedTime: String,
)

data class CloudBackupResult(
    val indexedItemsCount: Int,
    val peopleCount: Int,
    val myCollectionItemsCount: Int,
    val encryptedBytes: Long,
    val remoteFileId: String,
    val createdAtMs: Long,
)

data class CloudRestoreResult(
    val restoredDb: Boolean,
    val restoredFaces: Int,
    val restoredKeys: Int,
    val restoredMyCollectionItems: Int,
)

data class CloudBackupStorageBreakdown(
    val indexDbBytes: Long = 0L,
    val facesBytes: Long = 0L,
    val facesCount: Int = 0,
    val myCollectionMediaBytes: Long = 0L,
    val myCollectionItemsCount: Int = 0,
) {
    val totalLocalBytes: Long
        get() = indexDbBytes + facesBytes + myCollectionMediaBytes
}

/**
 * Stores the user's E2E backup passphrase encrypted at rest in Android Keystore so nightly
 * charging backups to Google Drive run unattended, while keeping cross-device restore portable.
 */
class BackupPassphraseStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasPassphrase(): Boolean = !prefs.getString(KEY_PASSPHRASE, null).isNullOrBlank()

    fun savePassphrase(passphrase: String) {
        val clean = passphrase.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_PASSPHRASE).apply()
            return
        }
        prefs.edit().putString(KEY_PASSPHRASE, encrypt(clean)).apply()
    }

    fun loadPassphrase(): String? {
        val raw = prefs.getString(KEY_PASSPHRASE, null) ?: return null
        return runCatching { decrypt(raw) }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val out = ByteArray(1 + iv.size + ciphertext.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ciphertext, 0, out, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = raw[0].toInt() and 0xFF
        val iv = raw.copyOfRange(1, 1 + ivLen)
        val ciphertext = raw.copyOfRange(1 + ivLen, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "si_cloud_backup_passphrase_aes_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "si_cloud_backup_vault"
        private const val KEY_PASSPHRASE = "encrypted_passphrase_v1"
    }
}

/**
 * Pure-JVM AES-256-GCM container codec for System Intelligence's encrypted Google Drive vault.
 *
 * Format:
 * - Magic: `"SIBK"` (4 bytes)
 * - Version: `1` (1 byte)
 * - Salt: 16 bytes (PBKDF2WithHmacSHA256, 120,000 iterations → 256-bit AES key)
 * - IV: 12 bytes (AES/GCM/NoPadding, 128-bit auth tag)
 * - Ciphertext bytes (streaming-friendly; GCM tag authenticates the entire stream)
 */
object EncryptedBackupCodec {

    private val MAGIC = byteArrayOf('S'.code.toByte(), 'I'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val VERSION: Byte = 1
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val HEADER_LEN = 4 + 1 + SALT_LEN + IV_LEN // 33 bytes
    private const val PBKDF2_ITERATIONS = 120_000

    fun encryptFile(plainFile: File, encryptedOutFile: File, passphrase: String) {
        require(passphrase.length >= 6) { "Passphrase must be at least 6 characters" }
        val rng = SecureRandom()
        val salt = ByteArray(SALT_LEN).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { rng.nextBytes(it) }
        val key = deriveAesKey(passphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))

        FileOutputStream(encryptedOutFile).use { rawOut ->
            val bufOut = BufferedOutputStream(rawOut, 64 * 1024)
            bufOut.write(MAGIC)
            bufOut.write(VERSION.toInt())
            bufOut.write(salt)
            bufOut.write(iv)
            bufOut.flush()
            CipherOutputStream(bufOut, cipher).use { cos ->
                BufferedInputStream(FileInputStream(plainFile), 64 * 1024).use { ins ->
                    ins.copyTo(cos, 64 * 1024)
                }
            }
        }
    }

    fun decryptFile(encryptedFile: File, plainOutFile: File, passphrase: String) {
        require(passphrase.isNotBlank()) { "Enter your backup passphrase" }
        require(encryptedFile.length() > HEADER_LEN + 16) { "Invalid or truncated encrypted backup" }
        try {
            BufferedInputStream(FileInputStream(encryptedFile), 64 * 1024).use { ins ->
                val header = ByteArray(HEADER_LEN)
                var read = 0
                while (read < HEADER_LEN) {
                    val n = ins.read(header, read, HEADER_LEN - read)
                    if (n <= 0) error("Truncated backup header")
                    read += n
                }
                for (i in 0..3) {
                    require(header[i] == MAGIC[i]) { "Not a valid System Intelligence encrypted backup" }
                }
                require(header[4] == VERSION) { "Unsupported backup version: ${header[4]}" }
                val salt = header.copyOfRange(5, 5 + SALT_LEN)
                val iv = header.copyOfRange(5 + SALT_LEN, HEADER_LEN)
                val key = deriveAesKey(passphrase, salt)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))

                CipherInputStream(ins, cipher).use { cis ->
                    BufferedOutputStream(FileOutputStream(plainOutFile), 64 * 1024).use { out ->
                        cis.copyTo(out, 64 * 1024)
                    }
                }
            }
        } catch (e: Exception) {
            plainOutFile.delete()
            if (e is AEADBadTagException || e.cause is AEADBadTagException) {
                throw IllegalArgumentException("Incorrect backup passphrase or corrupted backup")
            }
            throw e
        }
    }

    private fun deriveAesKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }
}

/**
 * WhatsApp-style Google Sign-In (`drive.appdata`) + direct Google Drive REST API v3 client.
 * Stores the encrypted vault inside Google Drive's hidden `appDataFolder` — invisible in My Drive,
 * accessible only by this app, and automatically synced across devices signed into the same Google account.
 */
object GoogleDriveAppDataClient {

    private const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
    private const val VAULT_FILE_NAME = "system_intelligence_vault.sibak"

    suspend fun authorize(context: Context): DriveAuthOutcome = withContext(Dispatchers.IO) {
        runCatching {
            val req = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(SCOPE_DRIVE_APPDATA)))
                .build()
            val res = Identity.getAuthorizationClient(context.applicationContext).authorize(req).await()
            if (res.hasResolution() && res.pendingIntent != null) {
                DriveAuthOutcome.NeedsConsent(res.pendingIntent!!)
            } else {
                val token = res.accessToken
                if (!token.isNullOrBlank()) {
                    IndexPreferences(context).cloudBackupSignedIn = true
                    DriveAuthOutcome.Authorized(token)
                } else {
                    DriveAuthOutcome.Error("Google authorization did not return an access token")
                }
            }
        }.getOrElse { err ->
            val msg = err.message.orEmpty()
            val friendly = if (msg.contains("10:") || msg.contains("DEVELOPER_ERROR", ignoreCase = true)) {
                "Register an Android OAuth 2.0 Client ID for com.nessuno6.systemintelligence (with your signing SHA-1) and enable Google Drive API in Google Cloud Console."
            } else {
                msg.ifBlank { "Google Sign-In failed" }
            }
            DriveAuthOutcome.Error(friendly)
        }
    }

    fun parseConsentResult(context: Context, data: Intent?): Result<String> = runCatching {
        val res = Identity.getAuthorizationClient(context.applicationContext).getAuthorizationResultFromIntent(data)
        val token = res.accessToken
        require(!token.isNullOrBlank()) { "Google Sign-In was cancelled or returned no token" }
        IndexPreferences(context).cloudBackupSignedIn = true
        token
    }

    suspend fun findLatestBackup(accessToken: String): Result<RemoteDriveBackupInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val q = URLEncoder.encode("name='$VAULT_FILE_NAME' and trashed=false", "UTF-8")
            val fields = URLEncoder.encode("files(id,name,size,modifiedTime)", "UTF-8")
            val url = URL("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$q&orderBy=modifiedTime%20desc&pageSize=1&fields=$fields")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("Google Drive lookup failed (HTTP $code): ${body.take(180)}")
            }
            val files = JSONObject(body).optJSONArray("files") ?: return@runCatching null
            if (files.length() == 0) return@runCatching null
            val f = files.getJSONObject(0)
            RemoteDriveBackupInfo(
                fileId = f.optString("id"),
                name = f.optString("name", VAULT_FILE_NAME),
                sizeBytes = f.optString("size", "0").toLongOrNull() ?: 0L,
                modifiedTime = f.optString("modifiedTime"),
            )
        }
    }

    suspend fun uploadEncryptedVault(
        accessToken: String,
        existingFileId: String?,
        encryptedFile: File,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val isUpdate = !existingFileId.isNullOrBlank()
            val initUrl = if (isUpdate) {
                URL("https://www.googleapis.com/upload/drive/v3/files/$existingFileId?uploadType=resumable")
            } else {
                URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable")
            }
            val metadataJson = if (isUpdate) {
                JSONObject().put("name", VAULT_FILE_NAME).toString()
            } else {
                JSONObject()
                    .put("name", VAULT_FILE_NAME)
                    .put("parents", JSONArray().put("appDataFolder"))
                    .toString()
            }

            val initConn = (initUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = if (isUpdate) "PATCH" else "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("X-Upload-Content-Type", "application/octet-stream")
                setRequestProperty("X-Upload-Content-Length", encryptedFile.length().toString())
            }
            initConn.outputStream.use { it.write(metadataJson.toByteArray(Charsets.UTF_8)) }
            val initCode = initConn.responseCode
            if (initCode !in 200..299) {
                val err = initConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                error("Drive upload session failed (HTTP $initCode): ${err.take(180)}")
            }
            val uploadUri = initConn.getHeaderField("Location")
                ?: error("Drive did not return resumable upload Location")

            val putConn = (URL(uploadUri).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 180_000
                setFixedLengthStreamingMode(encryptedFile.length())
                setRequestProperty("Content-Type", "application/octet-stream")
            }
            BufferedOutputStream(putConn.outputStream, 64 * 1024).use { out ->
                BufferedInputStream(FileInputStream(encryptedFile), 64 * 1024).use { ins ->
                    ins.copyTo(out, 64 * 1024)
                }
            }
            val putCode = putConn.responseCode
            val putBody = (if (putCode in 200..299) putConn.inputStream else putConn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (putCode !in 200..299) {
                error("Drive upload failed (HTTP $putCode): ${putBody.take(180)}")
            }
            JSONObject(putBody).optString("id").ifBlank { existingFileId.orEmpty() }
        }
    }

    suspend fun downloadEncryptedVault(
        accessToken: String,
        fileId: String,
        destFile: File,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 180_000
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                error("Drive download failed (HTTP $code): ${err.take(180)}")
            }
            BufferedOutputStream(FileOutputStream(destFile), 64 * 1024).use { out ->
                BufferedInputStream(conn.inputStream, 64 * 1024).use { ins ->
                    ins.copyTo(out, 64 * 1024)
                }
            }
            destFile
        }
    }
}

/**
 * Full-ecosystem encrypted backup & restore manager inside System Intelligence.
 * Backs up EVERY element of intelligence:
 * - Full SQLite index (indexed photos/videos/files/apps/contacts/notifications/calendar, OCR, Float32 embeddings)
 * - People clusters, relationships, face descriptors & cropped face avatars
 * - Proposed actions, connected app permissions & indexing history
 * - All System Intelligence preferences & Gemini API keys (re-encrypted inside the E2E vault)
 * - All My Collection items, collections, tombstones & media attachments (when My Collection is installed)
 */
object EncryptedCloudBackupManager {

    private const val WORK_NAME = "si_encrypted_gdrive_appdata_backup"
    private const val MC_SYNC_AUTHORITY = "com.nessuno6.mycollection.sync"
    private val ktJson = Json { ignoreUnknownKeys = true }

    fun scheduleNightlyBackup(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!enabled) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<EncryptedCloudBackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    suspend fun runFullBackup(
        context: Context,
        accessToken: String,
        passphrase: String,
    ): Result<CloudBackupResult> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val db = IndexDatabase.getInstance(appCtx)
            val prefs = IndexPreferences(appCtx)
            val stats = db.getStats(prefs)
            val peopleCount = db.getPeople(includeSingleDayUnnamed = true, includeHidden = true).size

            val workDir = File(appCtx.cacheDir, "cloud_backup_tmp").apply { mkdirs() }
            val plainZip = File(workDir, "plain_${System.currentTimeMillis()}.zip")
            val encryptedFile = File(workDir, "vault_${System.currentTimeMillis()}.sibak")

            var mcItemCount = 0
            try {
                // 1. Checkpoint SQLite WAL so index.db contains 100% of committed data
                db.checkpointForBackup()
                val dbFile = appCtx.getDatabasePath(IndexDatabase.DB_NAME)

                ZipOutputStream(BufferedOutputStream(FileOutputStream(plainZip), 64 * 1024)).use { zos ->
                    // 1a. Full System Intelligence SQLite DB
                    if (dbFile.exists() && dbFile.length() > 0L) {
                        zos.putNextEntry(ZipEntry("si/index.db"))
                        FileInputStream(dbFile).use { it.copyTo(zos, 64 * 1024) }
                        zos.closeEntry()
                    }

                    // 1b. Cropped face avatars
                    val facesDir = File(appCtx.filesDir, "faces")
                    if (facesDir.isDirectory) {
                        facesDir.listFiles()?.filter { it.isFile && it.length() > 0L }?.forEach { faceFile ->
                            zos.putNextEntry(ZipEntry("si/faces/${faceFile.name}"))
                            FileInputStream(faceFile).use { it.copyTo(zos, 32 * 1024) }
                            zos.closeEntry()
                        }
                    }

                    // 1c. All System Intelligence preferences
                    zos.putNextEntry(ZipEntry("si/preferences.json"))
                    zos.write(prefs.exportAllToJson().toString().toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    // 1d. Gemini API keys (decrypted into the E2E-encrypted archive)
                    val keys = EncryptedGeminiKeyStore(appCtx).loadKeys()
                    zos.putNextEntry(ZipEntry("si/gemini_keys.json"))
                    zos.write(ktJson.encodeToString(keys).toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    // 1e. My Collection items, collections, tombstones & media via CollectionSyncProvider
                    mcItemCount = exportMyCollectionIntoZip(appCtx, zos)
                }

                // 2. Encrypt the complete snapshot with AES-256-GCM
                EncryptedBackupCodec.encryptFile(plainZip, encryptedFile, passphrase)

                // 3. Upload to Google Drive hidden appDataFolder
                val existingId = prefs.cloudBackupRemoteFileId.takeIf { it.isNotBlank() }
                    ?: GoogleDriveAppDataClient.findLatestBackup(accessToken).getOrNull()?.fileId
                val uploadedId = GoogleDriveAppDataClient.uploadEncryptedVault(
                    accessToken = accessToken,
                    existingFileId = existingId,
                    encryptedFile = encryptedFile,
                ).getOrThrow()

                val now = System.currentTimeMillis()
                val sizeLabel = formatBytes(encryptedFile.length())
                val summary = buildString {
                    append("${stats.totalItems} indexed")
                    if (peopleCount > 0) append(" · $peopleCount people")
                    if (mcItemCount > 0) append(" · $mcItemCount collection items")
                    append(" · $sizeLabel")
                }
                prefs.cloudBackupRemoteFileId = uploadedId
                prefs.cloudBackupRemoteBytes = encryptedFile.length()
                prefs.cloudBackupLastMs = now
                prefs.cloudBackupSummary = summary
                prefs.cloudBackupSignedIn = true

                CloudBackupResult(
                    indexedItemsCount = stats.totalItems,
                    peopleCount = peopleCount,
                    myCollectionItemsCount = mcItemCount,
                    encryptedBytes = encryptedFile.length(),
                    remoteFileId = uploadedId,
                    createdAtMs = now,
                )
            } finally {
                plainZip.delete()
                encryptedFile.delete()
            }
        }
    }

    suspend fun runFullRestore(
        context: Context,
        accessToken: String,
        passphrase: String,
    ): Result<CloudRestoreResult> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val remote = GoogleDriveAppDataClient.findLatestBackup(accessToken).getOrThrow()
                ?: error("No encrypted System Intelligence backup found in Google Drive")

            val workDir = File(appCtx.cacheDir, "cloud_restore_tmp").apply { mkdirs() }
            val encryptedFile = File(workDir, "dl_${System.currentTimeMillis()}.sibak")
            val plainZip = File(workDir, "plain_${System.currentTimeMillis()}.zip")
            val restoredDbTemp = File(workDir, "restored_index.db")

            var restoredDb = false
            var restoredFaces = 0
            var restoredKeys = 0
            var restoredMcItems = 0

            val mcCollections = mutableListOf<String>()
            val mcItems = mutableListOf<String>()
            val mcTombstones = mutableListOf<JSONObject>()
            val mcMediaMeta = mutableMapOf<String, JSONObject>()
            val mcMediaFiles = mutableMapOf<String, File>()

            try {
                GoogleDriveAppDataClient.downloadEncryptedVault(accessToken, remote.fileId, encryptedFile).getOrThrow()
                EncryptedBackupCodec.decryptFile(encryptedFile, plainZip, passphrase)

                val facesDir = File(appCtx.filesDir, "faces").apply { mkdirs() }
                val mcTempMediaDir = File(workDir, "mc_media").apply { mkdirs() }

                ZipInputStream(BufferedInputStream(FileInputStream(plainZip), 64 * 1024)).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val name = entry.name
                        if (name.contains("..")) {
                            zis.closeEntry()
                            continue
                        }
                        when {
                            name == "si/index.db" -> {
                                FileOutputStream(restoredDbTemp).use { zis.copyTo(it, 64 * 1024) }
                                IndexDatabase.replaceDatabaseFile(appCtx, restoredDbTemp)
                                restoredDb = true
                            }
                            name.startsWith("si/faces/") -> {
                                val fileName = name.removePrefix("si/faces/").substringAfterLast('/')
                                if (fileName.isNotBlank()) {
                                    FileOutputStream(File(facesDir, fileName)).use { zis.copyTo(it, 32 * 1024) }
                                    restoredFaces++
                                }
                            }
                            name == "si/preferences.json" -> {
                                val text = zis.readBytes().toString(Charsets.UTF_8)
                                runCatching { IndexPreferences(appCtx).importAllFromJson(JSONObject(text)) }
                            }
                            name == "si/gemini_keys.json" -> {
                                val text = zis.readBytes().toString(Charsets.UTF_8)
                                val keys = runCatching { ktJson.decodeFromString<List<GeminiApiKeyEntry>>(text) }
                                    .getOrDefault(emptyList())
                                if (keys.isNotEmpty()) {
                                    EncryptedGeminiKeyStore(appCtx).saveKeys(keys)
                                    restoredKeys = keys.size
                                }
                            }
                            name == "mycollection/manifest.json" -> {
                                val obj = runCatching { JSONObject(zis.readBytes().toString(Charsets.UTF_8)) }.getOrNull()
                                val tombs = obj?.optJSONArray("tombstones")
                                if (tombs != null) {
                                    for (i in 0 until tombs.length()) {
                                        tombs.optJSONObject(i)?.let { mcTombstones.add(it) }
                                    }
                                }
                            }
                            name.startsWith("mycollection/collections/") && name.endsWith(".json") -> {
                                mcCollections.add(zis.readBytes().toString(Charsets.UTF_8))
                            }
                            name.startsWith("mycollection/items/") && name.endsWith(".json") -> {
                                val raw = zis.readBytes().toString(Charsets.UTF_8)
                                mcItems.add(raw)
                                runCatching { JSONObject(raw) }.getOrNull()?.let { obj ->
                                    val id = obj.optString("id")
                                    if (id.isNotBlank()) mcMediaMeta[id] = obj
                                }
                            }
                            name.startsWith("mycollection/media/") -> {
                                val fname = name.removePrefix("mycollection/media/").substringAfterLast('/')
                                val itemId = fname.substringBeforeLast('.')
                                if (itemId.isNotBlank()) {
                                    val f = File(mcTempMediaDir, fname)
                                    FileOutputStream(f).use { zis.copyTo(it, 64 * 1024) }
                                    mcMediaFiles[itemId] = f
                                }
                            }
                        }
                        zis.closeEntry()
                    }
                }

                // Push My Collection collections, items, tombstones, and media back into My Collection
                restoredMcItems = importMyCollectionFromBackup(
                    context = appCtx,
                    collections = mcCollections,
                    items = mcItems,
                    tombstones = mcTombstones,
                    mediaMeta = mcMediaMeta,
                    mediaFiles = mcMediaFiles,
                )

                val prefs = IndexPreferences(appCtx)
                prefs.cloudBackupRemoteFileId = remote.fileId
                if (remote.sizeBytes > 0L) prefs.cloudBackupRemoteBytes = remote.sizeBytes
                prefs.cloudBackupSignedIn = true

                CloudRestoreResult(
                    restoredDb = restoredDb,
                    restoredFaces = restoredFaces,
                    restoredKeys = restoredKeys,
                    restoredMyCollectionItems = restoredMcItems,
                )
            } finally {
                encryptedFile.delete()
                plainZip.delete()
                restoredDbTemp.delete()
                File(workDir, "mc_media").deleteRecursively()
            }
        }
    }

    private fun exportMyCollectionIntoZip(context: Context, zos: ZipOutputStream): Int {
        val syncUri = Uri.parse("content://$MC_SYNC_AUTHORITY")
        val manifestBundle = runCatching {
            context.contentResolver.call(syncUri, "get_sync_manifest", null, null)
        }.getOrNull() ?: return 0
        if (!manifestBundle.getBoolean("ok", false)) return 0

        val manifestStr = manifestBundle.getString("json").orEmpty()
        if (manifestStr.isBlank()) return 0
        val manifest = runCatching { JSONObject(manifestStr) }.getOrNull() ?: return 0

        zos.putNextEntry(ZipEntry("mycollection/manifest.json"))
        zos.write(manifestStr.toByteArray(Charsets.UTF_8))
        zos.closeEntry()

        val cols = manifest.optJSONArray("collections")
        if (cols != null) {
            for (i in 0 until cols.length()) {
                val id = cols.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isBlank()) continue
                val res = runCatching { context.contentResolver.call(syncUri, "export_collection", id, null) }.getOrNull()
                val jsonStr = res?.takeIf { it.getBoolean("ok", false) }?.getString("json").orEmpty()
                if (jsonStr.isNotBlank()) {
                    zos.putNextEntry(ZipEntry("mycollection/collections/$id.json"))
                    zos.write(jsonStr.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }

        var exportedItems = 0
        val items = manifest.optJSONArray("items")
        if (items != null) {
            for (i in 0 until items.length()) {
                val id = items.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isBlank()) continue
                val res = runCatching { context.contentResolver.call(syncUri, "export_item", id, null) }.getOrNull()
                val jsonStr = res?.takeIf { it.getBoolean("ok", false) }?.getString("json").orEmpty()
                if (jsonStr.isNotBlank()) {
                    zos.putNextEntry(ZipEntry("mycollection/items/$id.json"))
                    zos.write(jsonStr.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    exportedItems++

                    if (res!!.getBoolean("has_media", false)) {
                        val ext = res.getString("media_ext").orEmpty().ifBlank { "bin" }
                        zos.putNextEntry(ZipEntry("mycollection/media/$id.$ext"))
                        var offset = 0L
                        while (true) {
                            val chunkExtras = Bundle().apply {
                                putLong("offset", offset)
                                putInt("length", 128 * 1024)
                            }
                            val chunk = runCatching {
                                context.contentResolver.call(syncUri, "read_media_chunk", id, chunkExtras)
                            }.getOrNull() ?: break
                            if (!chunk.getBoolean("ok", false)) break
                            val b64 = chunk.getString("data_b64").orEmpty()
                            if (b64.isNotBlank()) {
                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                zos.write(bytes)
                                offset += bytes.size
                            }
                            if (chunk.getBoolean("eof", true)) break
                        }
                        zos.closeEntry()
                    }
                }
            }
        }
        return exportedItems
    }

    private fun importMyCollectionFromBackup(
        context: Context,
        collections: List<String>,
        items: List<String>,
        tombstones: List<JSONObject>,
        mediaMeta: Map<String, JSONObject>,
        mediaFiles: Map<String, File>,
    ): Int {
        val syncUri = Uri.parse("content://$MC_SYNC_AUTHORITY")
        // Quick probe to check if My Collection is installed & reachable
        val probe = runCatching { context.contentResolver.call(syncUri, "get_sync_manifest", null, null) }.getOrNull()
        if (probe == null || !probe.getBoolean("ok", false)) return 0

        collections.forEach { colJson ->
            runCatching { context.contentResolver.call(syncUri, "import_collection", colJson, null) }
        }

        var importedCount = 0
        items.forEach { itemJson ->
            val res = runCatching { context.contentResolver.call(syncUri, "import_item", itemJson, null) }.getOrNull()
            if (res?.getBoolean("ok", false) == true) {
                importedCount++
            }
        }

        mediaFiles.forEach { (itemId, file) ->
            if (!file.isFile || file.length() <= 0L) return@forEach
            val meta = mediaMeta[itemId]
            val sha = meta?.optString("mediaSha256").orEmpty()
            val ext = file.extension.ifBlank { meta?.optString("mediaExt").orEmpty().ifBlank { "bin" } }
            val mime = meta?.optString("mimeType").orEmpty()
            val buf = ByteArray(128 * 1024)
            FileInputStream(file).use { ins ->
                var chunkIndex = 0
                var remaining = file.length()
                while (remaining > 0L) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    remaining -= n
                    val slice = if (n == buf.size) buf else buf.copyOf(n)
                    val extras = Bundle().apply {
                        putInt("chunk_index", chunkIndex)
                        putBoolean("is_last", remaining <= 0L)
                        putString("data_b64", Base64.encodeToString(slice, Base64.NO_WRAP))
                        putString("sha256", sha)
                        putString("ext", ext)
                        putString("mime_type", mime)
                    }
                    runCatching { context.contentResolver.call(syncUri, "write_media_chunk", itemId, extras) }
                    chunkIndex++
                }
            }
        }

        tombstones.forEach { t ->
            val extras = Bundle().apply {
                putString("entity_type", t.optString("entityType"))
                putString("entity_id", t.optString("entityId"))
                putLong("deleted_at_ms", t.optLong("deletedAtMs", 0L))
            }
            runCatching { context.contentResolver.call(syncUri, "apply_tombstone", null, extras) }
        }
        return importedCount
    }

    suspend fun inspectLocalStorageBreakdown(context: Context): CloudBackupStorageBreakdown = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val dbFile = appCtx.getDatabasePath(IndexDatabase.DB_NAME)
        val walFile = File("${dbFile.absolutePath}-wal")
        val indexDbBytes = (if (dbFile.isFile) dbFile.length() else 0L) +
            (if (walFile.isFile) walFile.length() else 0L)

        val facesDir = File(appCtx.filesDir, "faces")
        val faceFiles = if (facesDir.isDirectory) facesDir.listFiles()?.filter { it.isFile }.orEmpty() else emptyList()
        val facesBytes = faceFiles.sumOf { it.length() }

        var mcMediaBytes = 0L
        var mcItemsCount = 0
        runCatching {
            val syncUri = Uri.parse("content://$MC_SYNC_AUTHORITY")
            val bundle = appCtx.contentResolver.call(syncUri, "get_sync_manifest", null, null)
            if (bundle?.getBoolean("ok", false) == true) {
                val manifest = JSONObject(bundle.getString("json").orEmpty())
                val items = manifest.optJSONArray("items")
                if (items != null) {
                    mcItemsCount = items.length()
                    for (i in 0 until items.length()) {
                        mcMediaBytes += items.optJSONObject(i)?.optLong("mediaSize", 0L) ?: 0L
                    }
                }
            }
        }

        CloudBackupStorageBreakdown(
            indexDbBytes = indexDbBytes,
            facesBytes = facesBytes,
            facesCount = faceFiles.size,
            myCollectionMediaBytes = mcMediaBytes,
            myCollectionItemsCount = mcItemsCount,
        )
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}

class EncryptedCloudBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = IndexPreferences(applicationContext)
        if (!prefs.cloudBackupEnabled || !prefs.cloudBackupSignedIn) return Result.success()
        if (com.nessuno6.systemintelligence.worker.NighttimeScheduler.isDeviceInUse(applicationContext)) {
            return Result.retry()
        }
        val passphrase = BackupPassphraseStore(applicationContext).loadPassphrase()
        if (passphrase.isNullOrBlank()) return Result.success()

        return when (val auth = GoogleDriveAppDataClient.authorize(applicationContext)) {
            is DriveAuthOutcome.Authorized -> {
                EncryptedCloudBackupManager.runFullBackup(applicationContext, auth.accessToken, passphrase)
                    .fold(
                        onSuccess = { Result.success() },
                        onFailure = { Result.retry() },
                    )
            }
            is DriveAuthOutcome.NeedsConsent -> Result.success()
            is DriveAuthOutcome.Error -> Result.retry()
        }
    }
}
