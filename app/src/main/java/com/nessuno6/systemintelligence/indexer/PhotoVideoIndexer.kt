package com.nessuno6.systemintelligence.indexer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.npu.ArcFaceEngine
import com.nessuno6.systemintelligence.npu.MobileFaceNetEngine
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhotoVideoIndexer(
    private val context: Context,
    private val db: IndexDatabase,
) {
    private val hasImagesPermission: Boolean
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private val hasVideosPermission: Boolean
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private val hasMediaLocation: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    suspend fun indexAll(
        enableOcr: Boolean,
        enableFaces: Boolean = true,
        shouldContinue: () -> Boolean,
        onProgress: (String) -> Unit,
    ): Int {
        var scanned = 0
        if (hasImagesPermission) {
            scanned += indexPhotos(enableOcr, enableFaces, shouldContinue, onProgress)
        }
        if (hasVideosPermission && shouldContinue()) {
            scanned += indexVideos(shouldContinue, onProgress)
        }
        return scanned
    }

    private suspend fun indexPhotos(
        enableOcr: Boolean,
        enableFaces: Boolean,
        shouldContinue: () -> Boolean,
        onProgress: (String) -> Unit,
    ): Int {
        val existingMod = db.getModifiedMap(IndexedType.PHOTO)
        val seenIds = HashSet<String>(existingMod.size + 64)
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.MIME_TYPE)
            add(MediaStore.Images.Media.SIZE)
            add(MediaStore.Images.Media.DATE_TAKEN)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        val recognizer = if (enableOcr) TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) else null
        val arcFaceEngine = if (enableFaces) ArcFaceEngine(context) else null
        val faceNetEngine = if (enableFaces && arcFaceEngine?.isModelDownloaded() != true) MobileFaceNetEngine(context) else null
        val faceIndexer = if (enableFaces) FaceIndexer(context, db, arcFaceEngine, faceNetEngine) else null
        var scanned = 0
        var visionCount = 0
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        try {
            context.contentResolver.query(
                collection,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val takenCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val modCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val bucketCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else {
                    -1
                }

                while (c.moveToNext() && shouldContinue()) {
                    val mediaId = c.getLong(idCol)
                    val itemId = "photo:$mediaId"
                    seenIds += itemId
                    val modSec = c.getLong(modCol)
                    if (existingMod[itemId] == modSec) continue

                    val name = c.getString(nameCol).orEmpty().ifBlank { "Photo $mediaId" }
                    val mime = c.getString(mimeCol) ?: "image/*"
                    val size = c.getLong(sizeCol)
                    val taken = c.getLong(takenCol).takeIf { it > 0L } ?: (modSec * 1000L)
                    val bucket = c.getString(bucketCol).orEmpty()
                    val relPath = if (relCol >= 0) c.getString(relCol).orEmpty() else ""
                    val uri = ContentUris.withAppendedId(collection, mediaId)

                    val (lat, lng, camera) = readExif(uri)
                    var ocrText = ""
                    var peopleNames = emptyList<String>()
                    if ((recognizer != null || faceIndexer != null) && visionCount < MAX_VISION_PER_RUN) {
                        visionCount++
                        val bmp = decodeBoundedBitmap(uri)
                        if (bmp != null) {
                            try {
                                if (recognizer != null) {
                                    ocrText = runCatching {
                                        recognizer.process(InputImage.fromBitmap(bmp, 0)).await().text.trim().take(2000)
                                    }.getOrDefault("")
                                }
                                if (faceIndexer != null) {
                                    peopleNames = faceIndexer.indexFacesInBitmap(itemId, bmp)
                                    db.markPhotoFaceScanned(itemId)
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }

                    val dateLabel = dateFmt.format(Date(taken))
                    val subtitle = listOfNotNull(
                        bucket.takeIf { it.isNotBlank() },
                        dateLabel,
                        camera.takeIf { it.isNotBlank() },
                    ).joinToString(" • ")

                    val baseTags = buildList {
                        add("photo")
                        if (bucket.isNotBlank()) add(bucket)
                        if (camera.isNotBlank()) add(camera)
                        if (relPath.contains("Screenshot", ignoreCase = true) ||
                            bucket.contains("Screenshot", ignoreCase = true)
                        ) {
                            add("screenshot")
                        }
                        if (lat != null && lng != null) add("geotagged")
                        add(dateLabel)
                    }.joinToString(" ")
                    val tags = if (peopleNames.isNotEmpty()) {
                        "$baseTags | people: ${peopleNames.joinToString(", ")}"
                    } else {
                        baseTags
                    }

                    val draft = IndexedItem(
                        id = itemId,
                        type = IndexedType.PHOTO,
                        title = name,
                        subtitle = subtitle,
                        bodyText = ocrText,
                        tags = tags,
                        uri = uri.toString(),
                        mimeType = mime,
                        path = relPath + name,
                        sizeBytes = size,
                        timestampMs = taken,
                        modifiedMs = modSec,
                        lat = lat,
                        lng = lng,
                    )
                    db.upsertItem(draft.copy(shortDescription = FileDescriptionEngine.buildInstantDescription(draft)))
                    scanned++
                    if (scanned % 25 == 0) {
                        onProgress("Indexed $scanned photos...")
                    }
                }
            }
        } finally {
            recognizer?.close()
            faceIndexer?.close()
            arcFaceEngine?.close()
            faceNetEngine?.close()
        }

        if (shouldContinue()) {
            db.pruneMissingIds(IndexedType.PHOTO, seenIds)
        }
        return scanned
    }

    private fun indexVideos(
        shouldContinue: () -> Boolean,
        onProgress: (String) -> Unit,
    ): Int {
        val existingMod = db.getModifiedMap(IndexedType.VIDEO)
        val seenIds = HashSet<String>(existingMod.size + 32)
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.MIME_TYPE)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.DATE_TAKEN)
            add(MediaStore.Video.Media.DATE_MODIFIED)
            add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            add(MediaStore.Video.Media.DURATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        var scanned = 0
        context.contentResolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val takenCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
            val modCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val bucketCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                -1
            }

            while (c.moveToNext() && shouldContinue()) {
                val mediaId = c.getLong(idCol)
                val itemId = "video:$mediaId"
                seenIds += itemId
                val modSec = c.getLong(modCol)
                if (existingMod[itemId] == modSec) continue

                val name = c.getString(nameCol).orEmpty().ifBlank { "Video $mediaId" }
                val mime = c.getString(mimeCol) ?: "video/*"
                val size = c.getLong(sizeCol)
                val taken = c.getLong(takenCol).takeIf { it > 0L } ?: (modSec * 1000L)
                val bucket = c.getString(bucketCol).orEmpty()
                val durSec = c.getLong(durCol) / 1000L
                val relPath = if (relCol >= 0) c.getString(relCol).orEmpty() else ""
                val uri = ContentUris.withAppendedId(collection, mediaId)

                val durLabel = if (durSec > 0) "${durSec / 60}:${(durSec % 60).toString().padStart(2, '0')}" else ""
                val subtitle = listOfNotNull(
                    bucket.takeIf { it.isNotBlank() },
                    durLabel.takeIf { it.isNotBlank() },
                ).joinToString(" • ")

                db.upsertItem(
                    IndexedItem(
                        id = itemId,
                        type = IndexedType.VIDEO,
                        title = name,
                        subtitle = subtitle,
                        tags = "video $bucket $mime".trim(),
                        uri = uri.toString(),
                        mimeType = mime,
                        path = relPath + name,
                        sizeBytes = size,
                        timestampMs = taken,
                        modifiedMs = modSec,
                    ),
                )
                scanned++
                if (scanned % 25 == 0) onProgress("Indexed $scanned videos...")
            }
        }

        if (shouldContinue()) {
            db.pruneMissingIds(IndexedType.VIDEO, seenIds)
        }
        return scanned
    }

    private fun readExif(uri: Uri): Triple<Double?, Double?, String> {
        return runCatching {
            val targetUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMediaLocation) {
                MediaStore.setRequireOriginal(uri)
            } else {
                uri
            }
            context.contentResolver.openInputStream(targetUri)?.use { input ->
                val exif = ExifInterface(input)
                val latLong = exif.latLong
                val make = exif.getAttribute(ExifInterface.TAG_MAKE).orEmpty().trim()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL).orEmpty().trim()
                val camera = listOf(make, model).filter { it.isNotBlank() }.distinct().joinToString(" ")
                Triple(latLong?.getOrNull(0), latLong?.getOrNull(1), camera)
            } ?: Triple(null, null, "")
        }.getOrDefault(Triple(null, null, ""))
    }

    private fun decodeBoundedBitmap(uri: Uri): android.graphics.Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 1536 || bounds.outHeight / sample > 1536) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull()
    }

    companion object {
        private const val MAX_VISION_PER_RUN = 150
    }
}
