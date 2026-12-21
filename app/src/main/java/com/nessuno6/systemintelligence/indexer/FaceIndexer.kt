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
import com.nessuno6.systemintelligence.npu.ArcFaceEngine
import com.nessuno6.systemintelligence.npu.MobileFaceNetEngine
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.FileOutputStream

/**
 * High-precision on-device face recognition & clustering for Gallery photos:
 * - ML Kit Face Detection in PERFORMANCE_MODE_ACCURATE + LANDMARK_MODE_ALL
 * - Exact 5-point Umeyama similarity alignment to InsightFace's 112x112 template
 * - Primary: ArcFace IResNet-50 (`w600k_r50.onnx`, 512-dim, WebFace600K) via ONNX Runtime
 * - Fallback: MobileFaceNet (192-dim) only before ArcFace is downloaded
 */
class FaceIndexer(
    private val context: Context,
    private val db: IndexDatabase,
    private val arcFace: ArcFaceEngine? = null,
    private val fallbackFaceNet: MobileFaceNetEngine? = null,
) : AutoCloseable {

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.06f)
            .build(),
    )

    private val facesDir: File = File(context.filesDir, "faces").apply {
        mkdirs()
        val nomedia = File(this, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
    }

    suspend fun indexFacesInBitmap(itemId: String, bitmap: Bitmap): List<String> {
        val useArcFace = arcFace?.ensureReady() == true
        val useFallback = !useArcFace && (fallbackFaceNet?.ensureReady() == true)
        if (!useArcFace && !useFallback) return emptyList()

        val matchThreshold = if (useArcFace) ARCFACE_MATCH_THRESHOLD else MOBILEFACENET_MATCH_THRESHOLD

        val faces = runCatching {
            detector.process(InputImage.fromBitmap(bitmap, 0)).await()
        }.getOrDefault(emptyList())
        if (faces.isEmpty()) return emptyList()

        val existing = db.getAllPeopleWithDescriptors().toMutableList()
        val matchedNamedPeople = LinkedHashSet<String>()

        for (face in faces.take(8)) {
            if (face.boundingBox.width() < 48 || face.boundingBox.height() < 48) continue
            if (kotlin.math.abs(face.headEulerAngleY) > 42f) continue

            val aligned = ArcFaceEngine.alignFace5Point(bitmap, face) ?: continue
            val qualityScore = computeFaceQualityScore(face)
            try {
                val embedding = if (useArcFace) {
                    arcFace?.embedAlignedFace(aligned)
                } else {
                    fallbackFaceNet?.embedFace(aligned)
                } ?: continue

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

                if (bestIdx >= 0 && bestSim >= matchThreshold) {
                    val (person, oldCentroid) = existing[bestIdx]
                    // Upgrade avatar if missing/0-byte OR this photo is higher quality & not user-locked
                    val existingFile = person.avatarPath.takeIf { it.isNotBlank() }?.let(::File)
                    val isBroken = existingFile == null || !existingFile.exists() || existingFile.length() == 0L
                    var updatedAvatarPath = person.avatarPath
                    var updatedScore = person.avatarScore
                    if (isBroken || (!person.avatarLocked && qualityScore > person.avatarScore + 2f)) {
                        val portrait = cropHighResPortrait(bitmap, face.boundingBox)
                        if (portrait != null) {
                            try {
                                val upgraded = File(facesDir, "portrait_${System.currentTimeMillis()}_p${person.id}.jpg")
                                if (saveCropJpeg(portrait, upgraded)) {
                                    db.updatePersonAvatarPath(person.id, upgraded.absolutePath, avatarScore = qualityScore)
                                    updatedAvatarPath = upgraded.absolutePath
                                    updatedScore = qualityScore
                                }
                            } finally {
                                if (!portrait.isRecycled) portrait.recycle()
                            }
                        }
                    }

                    // Update running centroid for stronger multi-angle recognition
                    if (oldCentroid != null) {
                        val updated = blendAndNormalize(oldCentroid, embedding, person.photoCount)
                        db.updatePersonDescriptor(person.id, updated)
                        existing[bestIdx] = person.copy(
                            photoCount = person.photoCount + 1,
                            avatarPath = updatedAvatarPath,
                            avatarScore = updatedScore,
                        ) to updated
                    }

                    db.linkPhotoFace(itemId, person.id, bestSim.toFloat())
                    if (person.isNamed && person.name.isNotBlank()) {
                        matchedNamedPeople += person.name
                    }
                } else {
                    val nextNum = existing.size + 1
                    val avatarFile = File(facesDir, "portrait_${System.currentTimeMillis()}_$nextNum.jpg")
                    val portrait = cropHighResPortrait(bitmap, face.boundingBox)
                    if (portrait != null) {
                        try {
                            saveCropJpeg(portrait, avatarFile)
                        } finally {
                            if (!portrait.isRecycled) portrait.recycle()
                        }
                    } else {
                        saveCropJpeg(aligned, avatarFile)
                    }
                    val newId = db.createPerson(
                        name = "Person $nextNum",
                        avatarPath = avatarFile.absolutePath,
                        descriptor = embedding,
                        avatarScore = qualityScore,
                    )
                    if (newId > 0L) {
                        db.linkPhotoFace(itemId, newId, 1.0f)
                        existing += PersonCluster(
                            id = newId,
                            name = "Person $nextNum",
                            avatarPath = avatarFile.absolutePath,
                            photoCount = 1,
                            isNamed = false,
                            avatarScore = qualityScore,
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
                    val crop = cropHighResPortrait(bmp, firstFace.boundingBox) ?: continue
                    val score = computeFaceQualityScore(firstFace)
                    try {
                        val healed = File(facesDir, "portrait_${System.currentTimeMillis()}_p${person.id}.jpg")
                        if (saveCropJpeg(crop, healed)) {
                            db.updatePersonAvatarPath(person.id, healed.absolutePath, avatarScore = score)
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

    /**
     * Manually sets a high-resolution 512x512 portrait cropped from [photoUriStr] as the
     * locked cover photo for [personId] so automatic scans never overwrite the user's choice.
     */
    suspend fun setCustomCoverFromUri(personId: Long, photoUriStr: String): Boolean {
        val uri = runCatching { android.net.Uri.parse(photoUriStr) }.getOrNull() ?: return false
        val bmp = runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth / sample > 1536 || bounds.outHeight / sample > 1536) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull() ?: return false

        try {
            val faces = runCatching {
                detector.process(InputImage.fromBitmap(bmp, 0)).await()
            }.getOrDefault(emptyList())
            val bestFace = faces.maxByOrNull { computeFaceQualityScore(it) }
            val portrait = if (bestFace != null) {
                cropHighResPortrait(bmp, bestFace.boundingBox)
            } else {
                cropCenterSquare(bmp, PORTRAIT_SIZE_PX)
            } ?: return false
            try {
                val outFile = File(facesDir, "custom_${System.currentTimeMillis()}_p$personId.jpg")
                if (saveCropJpeg(portrait, outFile)) {
                    db.updatePersonAvatarPath(personId, outFile.absolutePath, avatarScore = 100f, locked = true)
                    return true
                }
            } finally {
                if (!portrait.isRecycled) portrait.recycle()
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
        return false
    }

    private fun saveCropJpeg(crop: Bitmap, target: File): Boolean {
        if (crop.isRecycled) return false
        return runCatching {
            FileOutputStream(target).use { out ->
                val ok = crop.compress(Bitmap.CompressFormat.JPEG, 95, out)
                out.flush()
                ok && target.length() > 0L
            }
        }.getOrDefault(false)
    }

    override fun close() {
        runCatching { detector.close() }
    }

    companion object {
        private const val PORTRAIT_SIZE_PX = 512
        // InsightFace ArcFace ResNet-50 (WebFace600K) 512-dim cosine threshold
        private const val ARCFACE_MATCH_THRESHOLD = 0.46
        // MobileFaceNet 192-dim fallback cosine threshold
        private const val MOBILEFACENET_MATCH_THRESHOLD = 0.62

        /**
         * Scores how good-looking and high-res a detected face is (0..100):
         * rewards large pixel resolution, looking straight ahead, eyes open, and smiling.
         */
        fun computeFaceQualityScore(face: Face): Float {
            val area = face.boundingBox.width().toFloat() * face.boundingBox.height().toFloat()
            val resScore = (kotlin.math.sqrt(area) / 420f).coerceIn(0f, 1f) * 40f

            val yawPenalty = (kotlin.math.abs(face.headEulerAngleY) / 35f).coerceIn(0f, 1f)
            val rollPenalty = (kotlin.math.abs(face.headEulerAngleZ) / 30f).coerceIn(0f, 1f)
            val poseScore = (1f - (yawPenalty * 0.7f + rollPenalty * 0.3f)).coerceIn(0f, 1f) * 25f

            val leftEye = face.leftEyeOpenProbability ?: 0.5f
            val rightEye = face.rightEyeOpenProbability ?: 0.5f
            val eyesScore = ((leftEye + rightEye) * 0.5f).coerceIn(0f, 1f) * 20f

            val smileScore = (face.smilingProbability ?: 0.35f).coerceIn(0f, 1f) * 15f
            return resScore + poseScore + eyesScore + smileScore
        }

        /**
         * Crops a clean square portrait with generous framing (35% margin) up to 512x512px
         * so person avatars look crisp and well-framed instead of tightly clipped.
         */
        private fun cropHighResPortrait(src: Bitmap, box: Rect): Bitmap? {
            val side = (maxOf(box.width(), box.height()) * 1.72f).toInt().coerceAtLeast(64)
            val cx = box.centerX()
            val cy = box.centerY() - (box.height() * 0.06f).toInt()
            val half = side / 2
            val left = (cx - half).coerceIn(0, (src.width - 1).coerceAtLeast(0))
            val top = (cy - half).coerceIn(0, (src.height - 1).coerceAtLeast(0))
            val right = (left + side).coerceAtMost(src.width)
            val bottom = (top + side).coerceAtMost(src.height)
            val w = right - left
            val h = bottom - top
            if (w < 32 || h < 32) return null

            val raw = Bitmap.createBitmap(src, left, top, w, h)
            val targetSize = minOf(PORTRAIT_SIZE_PX, maxOf(w, h))
            val scaled = Bitmap.createScaledBitmap(raw, targetSize, targetSize, true)
            if (scaled !== raw && !raw.isRecycled) raw.recycle()
            return scaled
        }

        private fun cropCenterSquare(src: Bitmap, maxPx: Int): Bitmap {
            val size = minOf(src.width, src.height)
            val left = (src.width - size) / 2
            val top = (src.height - size) / 2
            val raw = Bitmap.createBitmap(src, left, top, size, size)
            val target = minOf(maxPx, size)
            val scaled = Bitmap.createScaledBitmap(raw, target, target, true)
            if (scaled !== raw && !raw.isRecycled) raw.recycle()
            return scaled
        }

        private fun blendAndNormalize(oldCentroid: FloatArray, newVec: FloatArray, oldCount: Int): FloatArray {
            val weightOld = oldCount.coerceIn(1, 20).toFloat()
            val blended = FloatArray(oldCentroid.size) { i ->
                (oldCentroid[i] * weightOld + newVec[i]) / (weightOld + 1f)
            }
            return ArcFaceEngine.l2Normalize(blended)
        }
    }
}
