package com.nessuno6.systemintelligence.indexer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * High-accuracy 100% on-device face detection & clustering for Gallery photos.
 * Uses ML Kit Face Detection in PERFORMANCE_MODE_ACCURATE + LANDMARK_MODE_ALL,
 * prefers deep NPU multimodal embeddings via [NpuEmbeddingEngine] when available,
 * and falls back to a 192-dim RGB + edge-gradient facial descriptor.
 */
class FaceIndexer(
    private val context: Context,
    private val db: IndexDatabase,
    private val npuEngine: NpuEmbeddingEngine? = null,
) : AutoCloseable {

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(0.06f)
            .build(),
    )

    private val facesDir: File = File(context.filesDir, "faces").apply {
        mkdirs()
        val nomedia = File(this, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
    }

    suspend fun indexFacesInBitmap(itemId: String, bitmap: Bitmap): List<String> {
        val faces = runCatching {
            detector.process(InputImage.fromBitmap(bitmap, 0)).await()
        }.getOrDefault(emptyList())
        if (faces.isEmpty()) return emptyList()

        val existing = db.getAllPeopleWithDescriptors().toMutableList()
        val matchedNamedPeople = LinkedHashSet<String>()

        for (face in faces.take(8)) {
            val crop = cropFaceSquare(bitmap, face.boundingBox) ?: continue
            try {
                // Pass a dedicated copy to NPU ImagePart because ImagePart.close() recycles its bitmap!
                val npuVec = if (npuEngine != null) {
                    val npuCopy = crop.copy(Bitmap.Config.ARGB_8888, false)
                    try {
                        npuEngine.embedFaceCrop(npuCopy)
                    } finally {
                        if (!npuCopy.isRecycled) npuCopy.recycle()
                    }
                } else {
                    null
                }
                val descriptor = npuVec ?: computeRichFaceDescriptor(crop)
                val threshold = if (npuVec != null) NPU_MATCH_THRESHOLD else LOCAL_MATCH_THRESHOLD

                var bestPersonId = -1L
                var bestPersonName = ""
                var bestIsNamed = false
                var bestAvatarPath = ""
                var bestSim = -1.0

                for ((person, storedDesc) in existing) {
                    if (storedDesc == null || storedDesc.size != descriptor.size) continue
                    val sim = IndexDatabase.cosineSimilarity(descriptor, storedDesc)
                    if (sim > bestSim) {
                        bestSim = sim
                        bestPersonId = person.id
                        bestPersonName = person.name
                        bestIsNamed = person.isNamed
                        bestAvatarPath = person.avatarPath
                    }
                }

                if (bestPersonId > 0L && bestSim >= threshold) {
                    // Self-heal missing or 0-byte avatars automatically
                    val existingFile = bestAvatarPath.takeIf { it.isNotBlank() }?.let(::File)
                    if (existingFile == null || !existingFile.exists() || existingFile.length() == 0L) {
                        val healed = File(facesDir, "face_${System.currentTimeMillis()}_p$bestPersonId.jpg")
                        if (saveCropJpeg(crop, healed)) {
                            db.updatePersonAvatarPath(bestPersonId, healed.absolutePath)
                        }
                    }
                    db.linkPhotoFace(itemId, bestPersonId, bestSim.toFloat())
                    if (bestIsNamed && bestPersonName.isNotBlank()) {
                        matchedNamedPeople += bestPersonName
                    }
                } else {
                    val nextNum = existing.size + 1
                    val avatarFile = File(facesDir, "face_${System.currentTimeMillis()}_$nextNum.jpg")
                    saveCropJpeg(crop, avatarFile)
                    val newId = db.createPerson(
                        name = "Person $nextNum",
                        avatarPath = avatarFile.absolutePath,
                        descriptor = descriptor,
                    )
                    if (newId > 0L) {
                        db.linkPhotoFace(itemId, newId, 1.0f)
                        existing += PersonCluster(
                            id = newId,
                            name = "Person $nextNum",
                            avatarPath = avatarFile.absolutePath,
                            photoCount = 1,
                            isNamed = false,
                        ) to descriptor
                    }
                }
            } finally {
                crop.recycle()
            }
        }
        return matchedNamedPeople.toList()
    }

    /**
     * Repairs any existing person cluster whose avatar JPEG is missing or 0 bytes
     * by re-cropping a face from one of their linked photos.
     */
    suspend fun repairEmptyAvatars() {
        val broken = db.getPeople().filter { p ->
            val f = p.avatarPath.takeIf { it.isNotBlank() }?.let(::File)
            f == null || !f.exists() || f.length() == 0L
        }
        if (broken.isEmpty()) return
        for (person in broken) {
            val photos = db.getPhotosForPerson(person.id, limit = 3)
            for (photo in photos) {
                val uri = runCatching { android.net.Uri.parse(photo.uri) }.getOrNull() ?: continue
                val bmp = runCatching {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
                    }
                    var sample = 1
                    while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) sample *= 2
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, opts)
                    }
                }.getOrNull() ?: continue
                try {
                    val faces = runCatching {
                        detector.process(InputImage.fromBitmap(bmp, 0)).await()
                    }.getOrDefault(emptyList())
                    val firstFace = faces.firstOrNull() ?: continue
                    val crop = cropFaceSquare(bmp, firstFace.boundingBox) ?: continue
                    try {
                        val healed = File(facesDir, "face_${System.currentTimeMillis()}_p${person.id}.jpg")
                        if (saveCropJpeg(crop, healed)) {
                            db.updatePersonAvatarPath(person.id, healed.absolutePath)
                            break
                        }
                    } finally {
                        if (!crop.isRecycled) crop.recycle()
                    }
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    private fun saveCropJpeg(crop: Bitmap, target: File): Boolean {
        if (crop.isRecycled) return false
        return runCatching {
            FileOutputStream(target).use { out ->
                val ok = crop.compress(Bitmap.CompressFormat.JPEG, 88, out)
                out.flush()
                ok && target.length() > 0L
            }
        }.getOrDefault(false)
    }

    override fun close() {
        runCatching { detector.close() }
    }

    companion object {
        private const val NPU_MATCH_THRESHOLD = 0.85
        private const val LOCAL_MATCH_THRESHOLD = 0.90

        private fun cropFaceSquare(src: Bitmap, box: Rect): Bitmap? {
            val padX = (box.width() * 0.24f).toInt()
            val padY = (box.height() * 0.28f).toInt()
            val left = (box.left - padX).coerceIn(0, src.width - 1)
            val top = (box.top - padY).coerceIn(0, src.height - 1)
            val right = (box.right + padX).coerceIn(left + 1, src.width)
            val bottom = (box.bottom + padY).coerceIn(top + 1, src.height)
            val w = right - left
            val h = bottom - top
            if (w < 28 || h < 28) return null
            val raw = Bitmap.createBitmap(src, left, top, w, h)
            val scaled = Bitmap.createScaledBitmap(raw, 128, 128, true)
            if (scaled !== raw) raw.recycle()
            return scaled
        }

        /**
         * 192-dim L2-normalized spatial luminance + chroma + edge-gradient descriptor
         * over an 8x8 grid (3 channels per cell: centered luma, chroma R-B, local edge magnitude).
         */
        fun computeRichFaceDescriptor(faceCrop: Bitmap): FloatArray {
            val grid = 8
            val tiny = Bitmap.createScaledBitmap(faceCrop, grid, grid, true)
            val lumaGrid = FloatArray(grid * grid)
            val chromaGrid = FloatArray(grid * grid)
            var lumaSum = 0f
            try {
                for (y in 0 until grid) {
                    for (x in 0 until grid) {
                        val px = tiny.getPixel(x, y)
                        val r = Color.red(px).toFloat()
                        val g = Color.green(px).toFloat()
                        val b = Color.blue(px).toFloat()
                        val luma = 0.299f * r + 0.587f * g + 0.114f * b
                        lumaGrid[y * grid + x] = luma
                        chromaGrid[y * grid + x] = (r - b) * 0.5f
                        lumaSum += luma
                    }
                }
            } finally {
                if (tiny !== faceCrop) tiny.recycle()
            }

            val mean = lumaSum / lumaGrid.size
            val vec = FloatArray(grid * grid * 3)
            var normSq = 0.0
            for (y in 0 until grid) {
                for (x in 0 until grid) {
                    val idx = y * grid + x
                    val lCentered = lumaGrid[idx] - mean
                    val right = lumaGrid[y * grid + (x + 1).coerceAtMost(grid - 1)]
                    val down = lumaGrid[(y + 1).coerceAtMost(grid - 1) * grid + x]
                    val edge = abs(lumaGrid[idx] - right) + abs(lumaGrid[idx] - down)

                    val base = idx * 3
                    vec[base] = lCentered
                    vec[base + 1] = chromaGrid[idx]
                    vec[base + 2] = edge
                    normSq += lCentered * lCentered + chromaGrid[idx] * chromaGrid[idx] + edge * edge
                }
            }
            val norm = sqrt(normSq).toFloat().coerceAtLeast(1e-5f)
            for (i in vec.indices) vec[i] /= norm
            return vec
        }
    }
}
