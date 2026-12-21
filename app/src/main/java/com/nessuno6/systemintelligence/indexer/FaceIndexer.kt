package com.nessuno6.systemintelligence.indexer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.npu.MobileFaceNetEngine
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.FileOutputStream
import kotlin.math.atan2

/**
 * Dedicated on-device face recognition & clustering for Gallery photos:
 * - ML Kit Face Detection in PERFORMANCE_MODE_ACCURATE + LANDMARK_MODE_ALL
 * - Eye-landmark horizontal alignment (de-tilting rotated heads)
 * - MobileFaceNet (`mobilefacenet.tflite`) 192-dim identity embeddings via LiteRT 2.3.0
 * - Running L2-normalized centroid clustering for high identity accuracy across lighting & angles
 */
class FaceIndexer(
    private val context: Context,
    private val db: IndexDatabase,
    private val faceNet: MobileFaceNetEngine? = null,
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
        val engine = faceNet ?: return emptyList()
        if (!engine.ensureReady()) return emptyList()

        val faces = runCatching {
            detector.process(InputImage.fromBitmap(bitmap, 0)).await()
        }.getOrDefault(emptyList())
        if (faces.isEmpty()) return emptyList()

        val existing = db.getAllPeopleWithDescriptors().toMutableList()
        val matchedNamedPeople = LinkedHashSet<String>()

        for (face in faces.take(8)) {
            // Skip tiny/blurry background faces or extreme profiles (> 42 deg yaw)
            if (face.boundingBox.width() < 48 || face.boundingBox.height() < 48) continue
            if (kotlin.math.abs(face.headEulerAngleY) > 42f) continue

            val aligned = cropAndAlignFace(bitmap, face) ?: continue
            try {
                val embedding = engine.embedFace(aligned) ?: continue

                var bestIdx = -1
                var bestSim = -1.0

                for (i in existing.indices) {
                    val storedDesc = existing[i].second ?: continue
                    if (storedDesc.size != embedding.size) continue
                    val sim = IndexDatabase.cosineSimilarity(embedding, storedDesc)
                    if (sim > bestSim) {
                        bestSim = sim
                        bestIdx = i
                    }
                }

                if (bestIdx >= 0 && bestSim >= MOBILEFACENET_MATCH_THRESHOLD) {
                    val (person, oldCentroid) = existing[bestIdx]
                    // Self-heal missing or 0-byte avatars
                    val existingFile = person.avatarPath.takeIf { it.isNotBlank() }?.let(::File)
                    if (existingFile == null || !existingFile.exists() || existingFile.length() == 0L) {
                        val healed = File(facesDir, "face_${System.currentTimeMillis()}_p${person.id}.jpg")
                        if (saveCropJpeg(aligned, healed)) {
                            db.updatePersonAvatarPath(person.id, healed.absolutePath)
                        }
                    }

                    // Update running centroid for stronger multi-angle recognition
                    if (oldCentroid != null) {
                        val updated = blendAndNormalize(oldCentroid, embedding, person.photoCount)
                        db.updatePersonDescriptor(person.id, updated)
                        existing[bestIdx] = person.copy(photoCount = person.photoCount + 1) to updated
                    }

                    db.linkPhotoFace(itemId, person.id, bestSim.toFloat())
                    if (person.isNamed && person.name.isNotBlank()) {
                        matchedNamedPeople += person.name
                    }
                } else {
                    val nextNum = existing.size + 1
                    val avatarFile = File(facesDir, "face_${System.currentTimeMillis()}_$nextNum.jpg")
                    saveCropJpeg(aligned, avatarFile)
                    val newId = db.createPerson(
                        name = "Person $nextNum",
                        avatarPath = avatarFile.absolutePath,
                        descriptor = embedding,
                    )
                    if (newId > 0L) {
                        db.linkPhotoFace(itemId, newId, 1.0f)
                        existing += PersonCluster(
                            id = newId,
                            name = "Person $nextNum",
                            avatarPath = avatarFile.absolutePath,
                            photoCount = 1,
                            isNamed = false,
                        ) to embedding
                    }
                }
            } finally {
                if (!aligned.isRecycled) aligned.recycle()
            }
        }
        return matchedNamedPeople.toList()
    }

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
                    val crop = cropAndAlignFace(bmp, firstFace) ?: continue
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
                val ok = crop.compress(Bitmap.CompressFormat.JPEG, 90, out)
                out.flush()
                ok && target.length() > 0L
            }
        }.getOrDefault(false)
    }

    override fun close() {
        runCatching { detector.close() }
    }

    companion object {
        // MobileFaceNet 192-dim L2-normalized cosine similarity threshold
        private const val MOBILEFACENET_MATCH_THRESHOLD = 0.62

        private fun blendAndNormalize(oldCentroid: FloatArray, newVec: FloatArray, oldCount: Int): FloatArray {
            val weightOld = oldCount.coerceIn(1, 20).toFloat()
            val blended = FloatArray(oldCentroid.size) { i ->
                (oldCentroid[i] * weightOld + newVec[i]) / (weightOld + 1f)
            }
            return MobileFaceNetEngine.l2Normalize(blended)
        }

        /**
         * Crops the face with tight framing and rotates it so the left and right eyes
         * sit horizontally (standard alignment expected by MobileFaceNet).
         */
        private fun cropAndAlignFace(src: Bitmap, face: Face): Bitmap? {
            val box: Rect = face.boundingBox
            val padX = (box.width() * 0.14f).toInt()
            val padY = (box.height() * 0.18f).toInt()
            val left = (box.left - padX).coerceIn(0, src.width - 1)
            val top = (box.top - padY).coerceIn(0, src.height - 1)
            val right = (box.right + padX).coerceIn(left + 1, src.width)
            val bottom = (box.bottom + padY).coerceIn(top + 1, src.height)
            val w = right - left
            val h = bottom - top
            if (w < 32 || h < 32) return null

            val raw = Bitmap.createBitmap(src, left, top, w, h)
            val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
            val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position

            val aligned = if (leftEye != null && rightEye != null) {
                val dx = rightEye.x - leftEye.x
                val dy = rightEye.y - leftEye.y
                val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                if (kotlin.math.abs(angleDeg) in 2f..40f) {
                    val m = Matrix().apply { postRotate(-angleDeg, raw.width / 2f, raw.height / 2f) }
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also {
                        if (it !== raw) raw.recycle()
                    }
                } else {
                    raw
                }
            } else {
                raw
            }

            val scaled = Bitmap.createScaledBitmap(aligned, MobileFaceNetEngine.INPUT_DIM, MobileFaceNetEngine.INPUT_DIM, true)
            if (scaled !== aligned && !aligned.isRecycled) aligned.recycle()
            return scaled
        }
    }
}
