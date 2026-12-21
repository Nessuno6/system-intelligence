package com.nessuno6.systemintelligence.indexer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.npu.NpuInfo
import com.nessuno6.systemintelligence.npu.NpuVendor
import kotlin.math.roundToLong

data class DeviceInventory(
    val totalPhotos: Int = 0,
    val totalVideos: Int = 0,
    val totalFiles: Int = 0,
    val totalAppsContacts: Int = 0,
    val totalCalendar: Int = 0,
    val alreadyIndexedPhotos: Int = 0,
    val alreadyIndexedVideos: Int = 0,
    val alreadyIndexedFiles: Int = 0,
    val alreadyIndexedOther: Int = 0,
    val pendingEmbeddingsExisting: Int = 0,
) {
    val totalDeviceItems: Int
        get() = totalPhotos + totalVideos + totalFiles + totalAppsContacts + totalCalendar
}

data class IndexEstimate(
    val inventory: DeviceInventory = DeviceInventory(),
    val remainingItemsToScan: Int = 0,
    val pendingEmbeddingsTotal: Int = 0,
    val remainingTimeMs: Long = 0L,
    val fullIndexTimeMs: Long = 0L,
    val msPerPhoto: Float = 120f,
    val msPerFile: Float = 25f,
    val msPerEmbedding: Float = 45f,
    val calibratedFromRealData: Boolean = false,
)

/**
 * Estimates total & remaining indexing time from real device MediaStore/file/app counts
 * combined with measured per-item throughput (EMA) learned from actual runs on this device.
 */
object IndexEstimator {

    fun estimate(
        context: Context,
        db: IndexDatabase,
        prefs: IndexPreferences,
        npuInfo: NpuInfo,
    ): IndexEstimate {
        val inventory = scanDeviceInventory(context, db, prefs)
        return computeEstimate(
            inventory = inventory,
            npuVendor = npuInfo.vendor,
            enableOcr = prefs.enablePhotoOcr,
            enableNpuEmbeddings = prefs.enableNpuEmbeddings,
            measuredMsPerPhotoOcr = prefs.measuredMsPerPhotoOcr,
            measuredMsPerPhotoNoOcr = prefs.measuredMsPerPhotoNoOcr,
            measuredMsPerFile = prefs.measuredMsPerFile,
            measuredMsPerEmbedding = prefs.measuredMsPerEmbedding,
            measuredSamples = prefs.measuredSampleCount,
        )
    }

    fun computeEstimate(
        inventory: DeviceInventory,
        npuVendor: NpuVendor,
        enableOcr: Boolean,
        enableNpuEmbeddings: Boolean,
        measuredMsPerPhotoOcr: Float = -1f,
        measuredMsPerPhotoNoOcr: Float = -1f,
        measuredMsPerFile: Float = -1f,
        measuredMsPerEmbedding: Float = -1f,
        measuredSamples: Int = 0,
    ): IndexEstimate {
        // SoC-calibrated baselines when no real run has completed yet
        val defaultPhotoMs = when {
            !enableOcr -> 14f
            npuVendor == NpuVendor.QUALCOMM || npuVendor == NpuVendor.MEDIATEK -> 110f
            else -> 165f
        }
        val defaultFileMs = 22f
        val defaultEmbedMs = when (npuVendor) {
            NpuVendor.QUALCOMM -> 38f
            NpuVendor.MEDIATEK -> 44f
            NpuVendor.GOOGLE_TENSOR, NpuVendor.SAMSUNG_EXYNOS -> 52f
            NpuVendor.GENERIC -> 135f
        }

        val msPerPhoto = if (enableOcr) {
            if (measuredMsPerPhotoOcr > 0f) measuredMsPerPhotoOcr else defaultPhotoMs
        } else {
            if (measuredMsPerPhotoNoOcr > 0f) measuredMsPerPhotoNoOcr else defaultPhotoMs
        }
        val msPerFile = if (measuredMsPerFile > 0f) measuredMsPerFile else defaultFileMs
        val msPerEmbed = if (measuredMsPerEmbedding > 0f) measuredMsPerEmbedding else defaultEmbedMs

        val remPhotos = (inventory.totalPhotos - inventory.alreadyIndexedPhotos).coerceAtLeast(0)
        val remVideos = (inventory.totalVideos - inventory.alreadyIndexedVideos).coerceAtLeast(0)
        val remFiles = (inventory.totalFiles - inventory.alreadyIndexedFiles).coerceAtLeast(0)
        val totalOther = inventory.totalAppsContacts + inventory.totalCalendar
        val remOther = (totalOther - inventory.alreadyIndexedOther).coerceAtLeast(0)

        val remainingScan = remPhotos + remVideos + remFiles + remOther
        val pendingEmbeds = if (enableNpuEmbeddings) {
            inventory.pendingEmbeddingsExisting + remainingScan
        } else {
            0
        }

        val remainingMs = (
            remPhotos * msPerPhoto +
                remVideos * 8f +
                remFiles * msPerFile +
                remOther * 4f +
                pendingEmbeds * msPerEmbed
            ).roundToLong()

        val fullEmbedCount = if (enableNpuEmbeddings) inventory.totalDeviceItems else 0
        val fullMs = (
            inventory.totalPhotos * msPerPhoto +
                inventory.totalVideos * 8f +
                inventory.totalFiles * msPerFile +
                totalOther * 4f +
                fullEmbedCount * msPerEmbed
            ).roundToLong()

        return IndexEstimate(
            inventory = inventory,
            remainingItemsToScan = remainingScan,
            pendingEmbeddingsTotal = pendingEmbeds,
            remainingTimeMs = remainingMs,
            fullIndexTimeMs = fullMs,
            msPerPhoto = msPerPhoto,
            msPerFile = msPerFile,
            msPerEmbedding = msPerEmbed,
            calibratedFromRealData = measuredSamples > 0,
        )
    }

    private fun scanDeviceInventory(
        context: Context,
        db: IndexDatabase,
        prefs: IndexPreferences,
    ): DeviceInventory {
        val stats = db.getStats(prefs)
        val counts = stats.countsByType

        val hasImgPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val hasVidPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

        val totalPhotos = if (prefs.indexPhotosVideos && hasImgPerm) {
            queryCount(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        } else {
            0
        }
        val totalVideos = if (prefs.indexPhotosVideos && hasVidPerm) {
            queryCount(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        } else {
            0
        }
        val totalFiles = if (prefs.indexFilesDocs) {
            val sel =
                "${MediaStore.Files.FileColumns.SIZE} > 0 AND " +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE} AND " +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}"
            queryCount(context, MediaStore.Files.getContentUri("external"), sel)
        } else {
            0
        }

        val totalApps = if (prefs.indexAppsContacts) {
            runCatching {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                context.packageManager.queryIntentActivities(intent, 0).mapNotNull { it.activityInfo?.packageName }.distinct().size
            }.getOrDefault(0)
        } else {
            0
        }

        val totalContacts = if (prefs.indexAppsContacts &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        ) {
            queryCount(context, ContactsContract.Contacts.CONTENT_URI)
        } else {
            0
        }

        val totalCalendar = if (prefs.indexNotificationsCalendar &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        ) {
            val now = System.currentTimeMillis()
            val start = now - 180L * 24L * 3600L * 1000L
            val end = now + 365L * 24L * 3600L * 1000L
            queryCount(
                context,
                CalendarContract.Events.CONTENT_URI,
                "${CalendarContract.Events.DTSTART} >= $start AND ${CalendarContract.Events.DTSTART} <= $end",
            )
        } else {
            0
        }

        return DeviceInventory(
            totalPhotos = totalPhotos,
            totalVideos = totalVideos,
            totalFiles = totalFiles,
            totalAppsContacts = totalApps + totalContacts,
            totalCalendar = totalCalendar,
            alreadyIndexedPhotos = counts[IndexedType.PHOTO] ?: 0,
            alreadyIndexedVideos = counts[IndexedType.VIDEO] ?: 0,
            alreadyIndexedFiles = counts[IndexedType.FILE] ?: 0,
            alreadyIndexedOther = (counts[IndexedType.APP] ?: 0) +
                (counts[IndexedType.CONTACT] ?: 0) +
                (counts[IndexedType.CALENDAR] ?: 0),
            pendingEmbeddingsExisting = db.countPendingEmbeddings(),
        )
    }

    private fun queryCount(context: Context, uri: Uri, selection: String? = null): Int {
        return runCatching {
            context.contentResolver.query(uri, arrayOf("_id"), selection, null, null)?.use { it.count } ?: 0
        }.getOrDefault(0)
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "Up to date"
        val totalSec = (ms / 1000L).coerceAtLeast(1L)
        return when {
            totalSec < 10 -> "< 10 sec"
            totalSec < 60 -> "$totalSec sec"
            totalSec < 3600 -> {
                val m = totalSec / 60
                val s = totalSec % 60
                if (s >= 5) "${m}m ${s}s" else "${m} min"
            }
            else -> {
                val h = totalSec / 3600
                val m = (totalSec % 3600) / 60
                if (m > 0) "${h}h ${m}m" else "${h}h"
            }
        }
    }
}
