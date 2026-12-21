package com.nessuno6.systemintelligence.indexer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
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

    suspend fun indexFacesInBitmap(
        itemId: String,
        bitmap: Bitmap,
        frameTimeUs: Long = 0L,
    ): List<String> {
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
                        val portrait = cropHighResPortrait(bitmap, face)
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

                    db.linkPhotoFace(itemId, person.id, bestSim.toFloat(), frameTimeUs)
                    if (person.isNamed && person.name.isNotBlank()) {
                        matchedNamedPeople += person.name
                    }
                } else {
                    val nextNum = existing.size + 1
                    val avatarFile = File(facesDir, "portrait_${System.currentTimeMillis()}_$nextNum.jpg")
                    val portrait = cropHighResPortrait(bitmap, face)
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
                        db.linkPhotoFace(itemId, newId, 1.0f, frameTimeUs)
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
        val broken = db.getAllPeopleWithDescriptors().filter { (p, _) ->
            val f = p.avatarPath.takeIf { it.isNotBlank() }?.let(::File)
            f == null || !f.exists() || f.length() == 0L
        }
        if (broken.isEmpty()) return
        for ((person, desc) in broken) {
            recropPersonAvatarUpright(person, desc, preserveLock = person.avatarLocked)
        }
    }

    /**
     * Re-crops visible recurring people's avatars (named or multi-day, never 1-day strangers)
     * using EXIF uprighting and exact identity matching. Checks [shouldContinue] between each
     * person so it immediately yields if unplugged or stopped.
     */
    suspend fun repairAllAvatarsUpright(shouldContinue: () -> Boolean = { true }): Int {
        val visibleIds = db.getPeople(includeSingleDayUnnamed = false, includeHidden = false)
            .mapTo(HashSet()) { it.id }
        val targets = db.getAllPeopleWithDescriptors().filter { (p, _) -> p.id in visibleIds }
        var repaired = 0
        for ((person, storedDesc) in targets) {
            if (!shouldContinue()) break
            if (recropPersonAvatarUpright(person, storedDesc, preserveLock = person.avatarLocked, maxPhotos = 2)) {
                repaired++
            }
        }
        return repaired
    }

    private suspend fun matchTargetFaceInBitmap(
        bmp: Bitmap,
        faces: List<Face>,
        storedDesc: FloatArray?,
    ): Face? {
        if (faces.isEmpty()) return null
        if (storedDesc == null || storedDesc.isEmpty()) {
            return if (faces.size == 1) faces.first() else null
        }
        val useArcFace = storedDesc.size >= 512 && arcFace?.ensureReady() == true
        val useFallback = !useArcFace && storedDesc.size < 512 && fallbackFaceNet?.ensureReady() == true
        if (!useArcFace && !useFallback) {
            // Cannot verify identity in a group photo without the matching embedder
            return if (faces.size == 1) faces.first() else null
        }

        var bestFace: Face? = null
        var bestSim = if (useArcFace) 0.34 else 0.45
        for (face in faces.take(10)) {
            val aligned = ArcFaceEngine.alignFace5Point(bmp, face) ?: continue
            try {
                val emb = if (useArcFace) {
                    arcFace?.embedAlignedFace(aligned)
                } else {
                    fallbackFaceNet?.embedFace(aligned)
                } ?: continue
                if (emb.size != storedDesc.size) continue
                val sim = IndexDatabase.cosineSimilarity(emb, storedDesc)
                if (sim >= bestSim) {
                    bestSim = sim
                    bestFace = face
                }
            } finally {
                if (!aligned.isRecycled) aligned.recycle()
            }
        }
        return bestFace
    }

    /**
     * Tests 0°, 90°, 180°, 270° rotations on an existing avatar bitmap and rotates + eye-levels it
     * upright if ML Kit detects a face in one of the upright orientations.
     */
    private suspend fun straightenExistingAvatar(avatarPath: String): Bitmap? {
        val f = avatarPath.takeIf { it.isNotBlank() }?.let(::File) ?: return null
        if (!f.exists() || f.length() == 0L) return null
        val base = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return null
        try {
            var bestRot = 0
            var bestFace: Face? = null
            var bestScore = -1f
            for (deg in intArrayOf(0, 90, 270, 180)) {
                val candidate = if (deg == 0) {
                    base
                } else {
                    val m = Matrix().apply { postRotate(deg.toFloat()) }
                    Bitmap.createBitmap(base, 0, 0, base.width, base.height, m, true)
                }
                try {
                    val faces = runCatching {
                        detector.process(InputImage.fromBitmap(candidate, 0)).await()
                    }.getOrDefault(emptyList())
                    val face = faces.maxByOrNull { computeFaceQualityScore(it) }
                    if (face != null) {
                        val score = computeFaceQualityScore(face) + if (deg == 0) 3f else 0f
                        if (score > bestScore) {
                            bestScore = score
                            bestRot = deg
                            bestFace = face
                        }
                    }
                } finally {
                    if (candidate !== base && !candidate.isRecycled) candidate.recycle()
                }
            }
            val face = bestFace ?: return null
            val upright = if (bestRot == 0) {
                base.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                val m = Matrix().apply { postRotate(bestRot.toFloat()) }
                Bitmap.createBitmap(base, 0, 0, base.width, base.height, m, true)
            }
            return try {
                cropHighResPortrait(upright, face) ?: upright.copy(Bitmap.Config.ARGB_8888, false)
            } finally {
                if (!upright.isRecycled) upright.recycle()
            }
        } finally {
            if (!base.isRecycled) base.recycle()
        }
    }

    private suspend fun recropPersonAvatarUpright(
        person: PersonCluster,
        storedDesc: FloatArray?,
        preserveLock: Boolean,
        maxPhotos: Int = 3,
    ): Boolean {
        val photos = db.getPhotosForPerson(person.id, limit = maxPhotos)
        var bestBmp: Bitmap? = null
        var bestScore = -1f

        for (photo in photos) {
            val uri = runCatching { Uri.parse(photo.uri) }.getOrNull() ?: continue
            val bmp = decodeUprightBitmap(context, uri, 1280) ?: continue
            try {
                val faces = runCatching {
                    detector.process(InputImage.fromBitmap(bmp, 0)).await()
                }.getOrDefault(emptyList())
                val matchedFace = matchTargetFaceInBitmap(bmp, faces, storedDesc) ?: continue
                val score = computeFaceQualityScore(matchedFace)
                if (score > bestScore) {
                    val crop = cropHighResPortrait(bmp, matchedFace)
                    if (crop != null) {
                        bestBmp?.let { if (!it.isRecycled) it.recycle() }
                        bestBmp = crop
                        bestScore = score
                    }
                }
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }

        val finalCrop = bestBmp ?: straightenExistingAvatar(person.avatarPath) ?: return false
        return try {
            val outFile = File(facesDir, "upright_${System.currentTimeMillis()}_p${person.id}.jpg")
            if (saveCropJpeg(finalCrop, outFile)) {
                val oldPath = person.avatarPath
                db.updatePersonAvatarPath(
                    personId = person.id,
                    avatarPath = outFile.absolutePath,
                    avatarScore = bestScore.coerceAtLeast(person.avatarScore),
                    locked = preserveLock,
                )
                if (oldPath.isNotBlank() && oldPath != outFile.absolutePath) {
                    runCatching { File(oldPath).delete() }
                }
                true
            } else {
                false
            }
        } finally {
            if (!finalCrop.isRecycled) finalCrop.recycle()
        }
    }

    /**
     * Manually sets a high-resolution 512x512 upright & eye-leveled portrait cropped from [photoUriStr]
     * as the locked cover photo for [personId], matching [personId]'s stored descriptor in group photos.
     */
    suspend fun setCustomCoverFromUri(personId: Long, photoUriStr: String): Boolean {
        val uri = runCatching { Uri.parse(photoUriStr) }.getOrNull() ?: return false
        val bmp = decodeUprightBitmap(context, uri, 1536) ?: return false
        val storedDesc = db.getAllPeopleWithDescriptors().firstOrNull { it.first.id == personId }?.second

        try {
            val faces = runCatching {
                detector.process(InputImage.fromBitmap(bmp, 0)).await()
            }.getOrDefault(emptyList())
            val bestFace = matchTargetFaceInBitmap(bmp, faces, storedDesc)
                ?: faces.maxByOrNull { computeFaceQualityScore(it) }
            val portrait = if (bestFace != null) {
                cropHighResPortrait(bmp, bestFace)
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
         * Decodes a bounded bitmap from [uri] and applies its JPEG EXIF orientation matrix
         * so portrait/rotated camera photos are ALWAYS upright before face detection or display.
         */
        fun decodeUprightBitmap(context: Context, uri: Uri, maxPx: Int): Bitmap? {
            return runCatching {
                val orientation = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        ExifInterface(input).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

                var sample = 1
                while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val raw = context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                } ?: return@runCatching null

                applyExifOrientation(raw, orientation)
            }.getOrNull()
        }

        private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    m.setRotate(180f)
                    m.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    m.setRotate(90f)
                    m.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    m.setRotate(-90f)
                    m.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
                else -> return src
            }
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
            if (rotated !== src && !src.isRecycled) src.recycle()
            return rotated
        }

        /**
         * Crops a clean, eye-leveled square portrait (512x512px) with generous framing:
         * computes exact roll angle from eye landmarks (or headEulerAngleZ) and levels the head
         * to 0° so every avatar is rotationally perfect.
         */
        private fun cropHighResPortrait(src: Bitmap, face: Face): Bitmap? {
            val box = face.boundingBox
            val side = (maxOf(box.width(), box.height()) * 1.72f).coerceAtLeast(64f)
            val cx = box.exactCenterX()
            val cy = box.exactCenterY() - (box.height() * 0.06f)

            // Compute fine in-plane roll angle so eyes are perfectly horizontal
            val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
            val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
            val rollDeg = if (leftEye != null && rightEye != null) {
                // In image coordinates, viewer's left eye is usually smaller X (rightEye of subject)
                val p1 = if (leftEye.x <= rightEye.x) leftEye else rightEye
                val p2 = if (leftEye.x <= rightEye.x) rightEye else leftEye
                Math.toDegrees(kotlin.math.atan2((p2.y - p1.y).toDouble(), (p2.x - p1.x).toDouble())).toFloat()
            } else {
                -face.headEulerAngleZ
            }

            val targetSize = minOf(PORTRAIT_SIZE_PX, side.toInt().coerceAtLeast(64))
            val out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val scale = targetSize / side
            val m = Matrix().apply {
                postTranslate(-cx, -cy)
                if (kotlin.math.abs(rollDeg) in 1.5f..55f) {
                    postRotate(-rollDeg)
                }
                postScale(scale, scale)
                postTranslate(targetSize / 2f, targetSize / 2f)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(src, m, paint)
            return out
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
