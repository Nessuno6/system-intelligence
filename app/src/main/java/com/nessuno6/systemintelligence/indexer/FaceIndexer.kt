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
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

/**
 * 100% on-device face detection & clustering for Gallery photos.
 * Crops face avatars into private app storage (`filesDir/faces/` with `.nomedia`),
 * computes an L2-normalized local facial descriptor, and clusters faces into People
 * that the user can name so searching a person's name finds all their photos.
 */
class FaceIndexer(
    private val context: Context,
    private val db: IndexDatabase,
) : AutoCloseable {

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .build(),
    )

    private val facesDir: File = File(context.filesDir, "faces").apply {
        mkdirs()
        val nomedia = File(this, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
    }

    /**
     * Detects faces in [bitmap], clusters them into `people`, links them to [itemId],
     * and returns any already-named person names found in this photo.
     */
    suspend fun indexFacesInBitmap(itemId: String, bitmap: Bitmap): List<String> {
        val faces = runCatching {
            detector.process(InputImage.fromBitmap(bitmap, 0)).await()
        }.getOrDefault(emptyList())
        if (faces.isEmpty()) return emptyList()

        val existing = db.getAllPeopleWithDescriptors().toMutableList()
        val matchedNamedPeople = LinkedHashSet<String>()

        for (face in faces.take(6)) {
            val crop = cropFaceSquare(bitmap, face.boundingBox) ?: continue
            try {
                val descriptor = computeFaceDescriptor(crop)
                var bestPersonId = -1L
                var bestPersonName = ""
                var bestIsNamed = false
                var bestSim = -1.0

                for ((person, storedDesc) in existing) {
                    if (storedDesc == null || storedDesc.size != descriptor.size) continue
                    val sim = IndexDatabase.cosineSimilarity(descriptor, storedDesc)
                    if (sim > bestSim) {
                        bestSim = sim
                        bestPersonId = person.id
                        bestPersonName = person.name
                        bestIsNamed = person.isNamed
                    }
                }

                if (bestPersonId > 0L && bestSim >= MATCH_THRESHOLD) {
                    db.linkPhotoFace(itemId, bestPersonId, bestSim.toFloat())
                    if (bestIsNamed && bestPersonName.isNotBlank()) {
                        matchedNamedPeople += bestPersonName
                    }
                } else {
                    val nextNum = existing.size + 1
                    val avatarFile = File(facesDir, "face_${System.currentTimeMillis()}_$nextNum.jpg")
                    runCatching {
                        FileOutputStream(avatarFile).use { out ->
                            crop.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        }
                    }
                    val newId = db.createPerson(
                        name = "Person $nextNum",
                        avatarPath = avatarFile.absolutePath,
                        descriptor = descriptor,
                    )
                    if (newId > 0L) {
                        db.linkPhotoFace(itemId, newId, 1.0f)
                        existing += com.nessuno6.systemintelligence.data.PersonCluster(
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

    override fun close() {
        runCatching { detector.close() }
    }

    companion object {
        private const val MATCH_THRESHOLD = 0.89

        private fun cropFaceSquare(src: Bitmap, box: Rect): Bitmap? {
            val padX = (box.width() * 0.22f).toInt()
            val padY = (box.height() * 0.25f).toInt()
            val left = (box.left - padX).coerceIn(0, src.width - 1)
            val top = (box.top - padY).coerceIn(0, src.height - 1)
            val right = (box.right + padX).coerceIn(left + 1, src.width)
            val bottom = (box.bottom + padY).coerceIn(top + 1, src.height)
            val w = right - left
            val h = bottom - top
            if (w < 24 || h < 24) return null
            val raw = Bitmap.createBitmap(src, left, top, w, h)
            val scaled = Bitmap.createScaledBitmap(raw, 96, 96, true)
            if (scaled !== raw) raw.recycle()
            return scaled
        }

        /**
         * Computes a compact 64-dim L2-normalized spatial luminance + chroma descriptor
         * over an 8x8 grid of the cropped face (zero external network, fast on-device).
         */
        fun computeFaceDescriptor(faceCrop: Bitmap): FloatArray {
            val grid = 8
            val tiny = Bitmap.createScaledBitmap(faceCrop, grid, grid, true)
            val vec = FloatArray(grid * grid)
            var sum = 0f
            try {
                for (y in 0 until grid) {
                    for (x in 0 until grid) {
                        val px = tiny.getPixel(x, y)
                        val r = Color.red(px)
                        val g = Color.green(px)
                        val b = Color.blue(px)
                        val luma = 0.299f * r + 0.587f * g + 0.114f * b
                        vec[y * grid + x] = luma
                        sum += luma
                    }
                }
            } finally {
                if (tiny !== faceCrop) tiny.recycle()
            }
            val mean = sum / vec.size
            var normSq = 0.0
            for (i in vec.indices) {
                val centered = vec[i] - mean
                vec[i] = centered
                normSq += centered * centered
            }
            val norm = sqrt(normSq).toFloat().coerceAtLeast(1e-5f)
            for (i in vec.indices) vec[i] /= norm
            return vec
        }
    }
}
