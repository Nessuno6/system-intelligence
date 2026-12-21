package com.nessuno6.systemintelligence.npu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * High-precision on-device face identity engine powered by InsightFace ArcFace IResNet-50
 * (`w600k_r50.onnx`, trained on WebFace600K, 512-dim L2-normalized embedding) via ONNX Runtime.
 *
 * Includes exact 5-point similarity landmark alignment to InsightFace's canonical 112x112 template.
 */
class ArcFaceEngine(context: Context) : AutoCloseable {

    private val appCtx = context.applicationContext
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName: String = "input.1"
    var backendLabel: String = "ArcFace R50 (Not downloaded)"
        private set

    fun isModelDownloaded(): Boolean = isDownloaded(appCtx)

    suspend fun ensureReady(): Boolean = withContext(Dispatchers.IO) {
        if (session != null) return@withContext true
        val modelFile = modelFile(appCtx)
        if (!modelFile.exists() || modelFile.length() < MIN_VALID_BYTES) {
            backendLabel = "ArcFace R50 (Not downloaded)"
            return@withContext false
        }
        try {
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                runCatching { addNnapi() }
            }
            val ortSession = try {
                backendLabel = "ArcFace R50 512d (ONNX NNAPI)"
                ortEnv.createSession(modelFile.absolutePath, opts)
            } catch (nnapiErr: Throwable) {
                Log.w(TAG, "NNAPI failed for ArcFace, falling back to XNNPACK CPU", nnapiErr)
                opts.close()
                val cpuOpts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                backendLabel = "ArcFace R50 512d (ONNX CPU)"
                ortEnv.createSession(modelFile.absolutePath, cpuOpts)
            }
            env = ortEnv
            session = ortSession
            inputName = ortSession.inputNames.firstOrNull() ?: "input.1"
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize ArcFace R50 session", t)
            backendLabel = "ArcFace R50 (Init error)"
            false
        }
    }

    /**
     * Runs ArcFace IResNet-50 on a 112x112 aligned RGB face crop and returns a 512-dim L2-normalized embedding.
     */
    suspend fun embedAlignedFace(aligned112: Bitmap): FloatArray? = withContext(Dispatchers.IO) {
        val ortEnv = env ?: return@withContext null
        val ortSession = session ?: return@withContext null

        val argb = if (aligned112.config != Bitmap.Config.ARGB_8888 ||
            aligned112.width != INPUT_DIM ||
            aligned112.height != INPUT_DIM
        ) {
            val tmp = if (aligned112.config != Bitmap.Config.ARGB_8888) {
                aligned112.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                aligned112
            }
            val scaled = Bitmap.createScaledBitmap(tmp, INPUT_DIM, INPUT_DIM, true)
            if (tmp !== aligned112 && tmp !== scaled && !tmp.isRecycled) tmp.recycle()
            scaled
        } else {
            aligned112
        }

        try {
            val pixels = IntArray(INPUT_DIM * INPUT_DIM)
            argb.getPixels(pixels, 0, INPUT_DIM, 0, 0, INPUT_DIM, INPUT_DIM)

            // NCHW float32 RGB normalized: (x - 127.5f) / 127.5f
            val plane = INPUT_DIM * INPUT_DIM
            val nchw = FloatArray(3 * plane)
            for (i in 0 until plane) {
                val p = pixels[i]
                val r = ((p shr 16) and 0xFF).toFloat()
                val g = ((p shr 8) and 0xFF).toFloat()
                val b = (p and 0xFF).toFloat()
                nchw[i] = (r - 127.5f) / 127.5f
                nchw[plane + i] = (g - 127.5f) / 127.5f
                nchw[2 * plane + i] = (b - 127.5f) / 127.5f
            }

            val shape = longArrayOf(1L, 3L, INPUT_DIM.toLong(), INPUT_DIM.toLong())
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), shape).use { tensor ->
                ortSession.run(mapOf(inputName to tensor)).use { results ->
                    val raw = results[0].value
                    val vec = when (raw) {
                        is Array<*> -> (raw.firstOrNull() as? FloatArray)
                        is FloatArray -> raw
                        else -> null
                    } ?: return@withContext null
                    l2Normalize(vec)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ArcFace inference failed", t)
            null
        } finally {
            if (argb !== aligned112 && !argb.isRecycled) argb.recycle()
        }
    }

    override fun close() {
        runCatching { session?.close() }
        session = null
    }

    companion object {
        private const val TAG = "ArcFaceEngine"
        const val INPUT_DIM = 112
        const val MODEL_SIZE_MB = 166
        private const val MIN_VALID_BYTES = 50L * 1024L * 1024L

        private val MIRROR_URLS = listOf(
            "https://huggingface.co/maze/faceX/resolve/main/w600k_r50.onnx",
            "https://huggingface.co/Aitrepreneur/insightface/resolve/main/models/buffalo_l/w600k_r50.onnx",
            "https://huggingface.co/karanjakhar/insightface_weights/resolve/main/w600k_r50.onnx",
        )

        // Canonical 5-point InsightFace ArcFace 112x112 reference coordinates
        private val ARC_DST_X = floatArrayOf(38.2946f, 73.5318f, 56.0252f, 41.5493f, 70.7299f)
        private val ARC_DST_Y = floatArrayOf(51.6963f, 51.5014f, 71.7366f, 92.3655f, 92.2041f)

        fun modelFile(context: Context): File {
            val dir = File(context.applicationContext.filesDir, "models").apply { mkdirs() }
            return File(dir, "w600k_r50.onnx")
        }

        fun isDownloaded(context: Context): Boolean {
            val f = modelFile(context)
            return f.exists() && f.length() >= MIN_VALID_BYTES
        }

        suspend fun downloadModel(
            context: Context,
            onProgress: (Float?, String) -> Unit,
        ): Boolean = withContext(Dispatchers.IO) {
            if (isDownloaded(context)) return@withContext true
            val dest = modelFile(context)
            val tmp = File(dest.parentFile, "w600k_r50.onnx.tmp")

            for ((idx, urlStr) in MIRROR_URLS.withIndex()) {
                try {
                    onProgress(null, "Connecting to ArcFace R50 mirror ${idx + 1}...")
                    val conn = openFollowingRedirects(urlStr)
                    val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: (MODEL_SIZE_MB * 1024L * 1024L)
                    conn.inputStream.use { input ->
                        FileOutputStream(tmp).use { output ->
                            val buf = ByteArray(32 * 1024)
                            var downloaded = 0L
                            var lastReport = 0L
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 150L) {
                                    lastReport = now
                                    val p = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0.01f, 0.99f)
                                    val mb = downloaded / (1024 * 1024)
                                    onProgress(p, "Downloading ArcFace R50 ($mb / $MODEL_SIZE_MB MB)...")
                                }
                            }
                            output.flush()
                        }
                    }
                    if (tmp.length() >= MIN_VALID_BYTES) {
                        if (dest.exists()) dest.delete()
                        if (tmp.renameTo(dest)) {
                            onProgress(1f, "ArcFace R50 ready")
                            return@withContext true
                        }
                    }
                    tmp.delete()
                } catch (t: Throwable) {
                    Log.w(TAG, "ArcFace mirror $idx failed: ${t.message}")
                    tmp.delete()
                }
            }
            false
        }

        private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
            var current = initialUrl
            repeat(6) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "SystemIntelligence/2.0")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("Redirect without Location")
                    conn.disconnect()
                    current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                } else if (code in 200..299) {
                    return conn
                } else {
                    conn.disconnect()
                    throw IllegalStateException("HTTP $code")
                }
            }
            throw IllegalStateException("Too many redirects")
        }

        /**
         * Aligns a detected face to InsightFace's exact 112x112 5-point canonical template
         * using a closed-form 2D similarity transform (Umeyama least-squares: scale + rotation + translation).
         */
        fun alignFace5Point(src: Bitmap, face: Face): Bitmap? {
            val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
            val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
            val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
            val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
            val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position

            if (leftEye != null && rightEye != null && nose != null && mouthLeft != null && mouthRight != null) {
                val srcX = floatArrayOf(leftEye.x, rightEye.x, nose.x, mouthLeft.x, mouthRight.x)
                val srcY = floatArrayOf(leftEye.y, rightEye.y, nose.y, mouthLeft.y, mouthRight.y)
                val matrix = computeSimilarityMatrix(srcX, srcY, ARC_DST_X, ARC_DST_Y)
                if (matrix != null) {
                    val out = Bitmap.createBitmap(INPUT_DIM, INPUT_DIM, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(out)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    canvas.drawBitmap(src, matrix, paint)
                    return out
                }
            }

            // Fallback: eye-aligned tight crop if any of the 5 landmarks were occluded
            val box = face.boundingBox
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
            val rotated = if (leftEye != null && rightEye != null) {
                val angle = Math.toDegrees(atan2((rightEye.y - leftEye.y).toDouble(), (rightEye.x - leftEye.x).toDouble())).toFloat()
                if (kotlin.math.abs(angle) in 2f..40f) {
                    val m = Matrix().apply { postRotate(-angle, raw.width / 2f, raw.height / 2f) }
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
                } else raw
            } else raw

            val scaled = Bitmap.createScaledBitmap(rotated, INPUT_DIM, INPUT_DIM, true)
            if (scaled !== rotated && !rotated.isRecycled) rotated.recycle()
            return scaled
        }

        /**
         * Closed-form 2D similarity transform (s*cos, -s*sin, tx; s*sin, s*cos, ty)
         * mapping (srcX, srcY) -> (dstX, dstY) in least-squares sense.
         */
        private fun computeSimilarityMatrix(
            srcX: FloatArray,
            srcY: FloatArray,
            dstX: FloatArray,
            dstY: FloatArray,
        ): Matrix? {
            val n = srcX.size
            if (n < 3) return null
            var mx = 0.0; var my = 0.0; var ux = 0.0; var uy = 0.0
            for (i in 0 until n) {
                mx += srcX[i]; my += srcY[i]
                ux += dstX[i]; uy += dstY[i]
            }
            mx /= n; my /= n; ux /= n; uy /= n

            var denom = 0.0
            var aNum = 0.0
            var bNum = 0.0
            for (i in 0 until n) {
                val sx = srcX[i] - mx
                val sy = srcY[i] - my
                val dx = dstX[i] - ux
                val dy = dstY[i] - uy
                denom += sx * sx + sy * sy
                aNum += sx * dx + sy * dy
                bNum += sx * dy - sy * dx
            }
            if (denom < 1e-4) return null
            val a = (aNum / denom).toFloat()
            val b = (bNum / denom).toFloat()
            val tx = (ux - (a * mx - b * my)).toFloat()
            val ty = (uy - (b * mx + a * my)).toFloat()

            return Matrix().apply {
                setValues(
                    floatArrayOf(
                        a, -b, tx,
                        b, a, ty,
                        0f, 0f, 1f,
                    ),
                )
            }
        }

        fun l2Normalize(vec: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vec) sumSq += v.toDouble() * v.toDouble()
            val norm = sqrt(sumSq).toFloat().coerceAtLeast(1e-6f)
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }
    }
}
