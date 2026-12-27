package com.nessuno6.systemintelligence.npu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.util.ArrayDeque
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PpOcrUiState(
    val downloaded: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val statusMessage: String = "",
)

/**
 * High-resolution on-device OCR engine powered by PP-OCRv5 Mobile ONNX (DBNet detector +
 * Latin SVTRv2 recognizer across 32 languages including English & Italian, ~12.7 MB total)
 * running on ONNX Runtime Android.
 *
 * Improvements over raw ML Kit on a downscaled 1280px bitmap:
 * - Decodes up to 2400px and vertically tiles tall mobile screenshots with overlap so small
 *   UI labels, receipts, and dense chat lists stay razor-sharp.
 * - Sorts detected text boxes into clean top-to-bottom, left-to-right reading order.
 * - Falls back seamlessly to high-resolution tiled ML Kit when offline before first download
 *   or if PP-OCRv5 finds nothing.
 * - Cleans up any stale/unused OCR model files in `filesDir/ocr/` on startup.
 */
object PpOcrV5Engine {

    private const val TAG = "PpOcrV5Engine"

    private const val FILE_DET = "ppocrv5_mobile_det.onnx"
    private const val FILE_REC = "ppocrv5_latin_rec.onnx"
    private const val FILE_DICT = "ppocrv5_latin_dict.txt"

    private const val URL_DET =
        "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx"
    private const val URL_REC =
        "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/latin/rec.onnx"
    private const val URL_DICT =
        "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/latin/dict.txt"

    private const val MIN_DET_BYTES = 4_000_000L
    private const val MIN_REC_BYTES = 6_500_000L
    private const val MIN_DICT_BYTES = 500L

    private const val DET_MAX_SIDE = 960
    private const val DET_THRESH = 0.30f
    private const val DET_BOX_THRESH = 0.50f
    private const val DET_UNCLIP_RATIO = 1.50f
    private const val DET_MAX_CANDIDATES = 240
    // PP-OCRv5 mobile recognition models are trained at fixed height 48 (inference.yml: [3, 48, 320])
    private const val REC_DEFAULT_HEIGHT = 48
    private const val REC_MIN_WIDTH = 48
    private const val REC_MAX_WIDTH = 1280
    private const val REC_MIN_CONFIDENCE = 0.45f
    private const val HIGH_RES_MAX_SIDE = 2400

    private val ACTIVE_FILES = setOf(FILE_DET, FILE_REC, FILE_DICT)

    private val downloadMutex = Mutex()
    private val inferenceMutex = Mutex()
    private val _state = MutableStateFlow(PpOcrUiState())
    val state: StateFlow<PpOcrUiState> = _state.asStateFlow()

    private data class TextBox(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val score: Float,
    ) {
        val width: Int get() = (x2 - x1).coerceAtLeast(1)
        val height: Int get() = (y2 - y1).coerceAtLeast(1)
        val centerY: Float get() = (y1 + y2) * 0.5f
    }

    private fun modelDir(context: Context): File =
        File(context.applicationContext.filesDir, "ocr").apply { mkdirs() }

    fun isModelDownloaded(context: Context): Boolean {
        val dir = modelDir(context)
        val det = File(dir, FILE_DET)
        val rec = File(dir, FILE_REC)
        val dict = File(dir, FILE_DICT)
        return det.exists() && det.length() >= MIN_DET_BYTES &&
            rec.exists() && rec.length() >= MIN_REC_BYTES &&
            dict.exists() && dict.length() >= MIN_DICT_BYTES
    }

    /** Deletes any legacy or unused OCR model files no longer referenced by this engine. */
    fun cleanupUnusedModels(context: Context) {
        runCatching {
            val dir = File(context.applicationContext.filesDir, "ocr")
            if (!dir.exists()) return
            dir.listFiles()?.forEach { f ->
                val keep = f.name in ACTIVE_FILES ||
                    (_state.value.isDownloading && f.name.endsWith(".part"))
                if (!keep) {
                    Log.i(TAG, "Deleting unused OCR file ${f.name} (${f.length() / 1024} KB)")
                    f.deleteRecursively()
                }
            }
        }
    }

    fun refreshState(context: Context) {
        cleanupUnusedModels(context)
        _state.update { it.copy(downloaded = isModelDownloaded(context)) }
    }

    fun deleteModel(context: Context) {
        runCatching {
            modelDir(context).listFiles()?.forEach { it.deleteRecursively() }
        }
        _state.update {
            PpOcrUiState(downloaded = false, isDownloading = false, downloadProgress = 0f, statusMessage = "")
        }
    }

    suspend fun ensureDownloaded(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (isModelDownloaded(appCtx)) {
            refreshState(appCtx)
            return@withContext Result.success(Unit)
        }
        downloadMutex.withLock {
            if (isModelDownloaded(appCtx)) {
                refreshState(appCtx)
                return@withContext Result.success(Unit)
            }
            _state.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = 0.02f,
                    statusMessage = "Downloading PP-OCRv5…",
                )
            }
            try {
                val dir = modelDir(appCtx)
                val files = listOf(
                    Triple(URL_DET, File(dir, FILE_DET), MIN_DET_BYTES),
                    Triple(URL_REC, File(dir, FILE_REC), MIN_REC_BYTES),
                    Triple(URL_DICT, File(dir, FILE_DICT), MIN_DICT_BYTES),
                )
                files.forEachIndexed { idx, (url, dest, minBytes) ->
                    if (!dest.exists() || dest.length() < minBytes) {
                        val baseProgress = idx.toFloat() / files.size.toFloat()
                        val span = 1f / files.size.toFloat()
                        downloadFile(url, dest, minBytes) { frac ->
                            _state.update { s ->
                                s.copy(
                                    downloadProgress = (baseProgress + frac * span).coerceIn(0.02f, 0.99f),
                                    statusMessage = "Downloading PP-OCRv5 (${idx + 1}/${files.size})…",
                                )
                            }
                        }
                    }
                }
                cleanupUnusedModels(appCtx)
                _state.update {
                    PpOcrUiState(
                        downloaded = true,
                        isDownloading = false,
                        downloadProgress = 1f,
                        statusMessage = "PP-OCRv5 ready",
                    )
                }
                Result.success(Unit)
            } catch (t: Throwable) {
                Log.w(TAG, "PP-OCRv5 download failed: ${t.message}", t)
                _state.update {
                    it.copy(
                        downloaded = isModelDownloaded(appCtx),
                        isDownloading = false,
                        downloadProgress = 0f,
                        statusMessage = t.message ?: "Download failed",
                    )
                }
                Result.failure(t)
            }
        }
    }

    /**
     * Extracts crisp high-resolution OCR text from a content URI.
     * Decodes up to 2400px, optionally downloads PP-OCRv5 (~12.7 MB) on first use when
     * [allowAutoDownload] is true, and tiles tall screenshots with overlap.
     */
    suspend fun extractTextFromUri(
        context: Context,
        uri: Uri,
        allowAutoDownload: Boolean = true,
        maxChars: Int = 5000,
    ): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (allowAutoDownload && !isModelDownloaded(appCtx)) {
            runCatching { ensureDownloaded(appCtx) }
        }
        val bmp = decodeHighResBitmap(appCtx, uri, maxSide = HIGH_RES_MAX_SIDE) ?: return@withContext ""
        try {
            extractTextFromBitmap(appCtx, bmp, maxChars = maxChars)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    /**
     * Extracts text from an already-decoded [Bitmap] using PP-OCRv5 ONNX (when downloaded)
     * with automatic vertical tiling for tall screenshots and high-res ML Kit fallback.
     */
    suspend fun extractTextFromBitmap(
        context: Context,
        bitmap: Bitmap,
        maxChars: Int = 5000,
    ): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val tiles = sliceVerticalTiles(bitmap)
        try {
            val usePpOcr = isModelDownloaded(appCtx)
            val lines = if (usePpOcr) {
                runCatching { runPpOcrOnTiles(appCtx, tiles) }
                    .onFailure { Log.w(TAG, "PP-OCRv5 inference failed, falling back to ML Kit: ${it.message}", it) }
                    .getOrNull()
                    .orEmpty()
            } else {
                emptyList()
            }
            val merged = mergeTileLines(lines)
            if (merged.isNotBlank()) {
                return@withContext merged.take(maxChars)
            }
            // Fallback: high-res tiled ML Kit (also covers offline first-launch before PP-OCRv5 downloads)
            val mlKitLines = runMlKitOnTiles(tiles)
            mergeTileLines(mlKitLines).take(maxChars)
        } finally {
            tiles.forEach { tile ->
                if (tile !== bitmap && !tile.isRecycled) tile.recycle()
            }
        }
    }

    private suspend fun runPpOcrOnTiles(context: Context, tiles: List<Bitmap>): List<String> {
        return inferenceMutex.withLock {
            val dir = modelDir(context)
            val detFile = File(dir, FILE_DET)
            val recFile = File(dir, FILE_REC)
            val dictFile = File(dir, FILE_DICT)
            val dict = dictFile.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
            if (dict.isEmpty()) return@withLock emptyList()

            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            var detSession: OrtSession? = null
            var recSession: OrtSession? = null
            try {
                detSession = env.createSession(detFile.absolutePath, opts)
                recSession = env.createSession(recFile.absolutePath, opts)

                val detInputName = detSession.inputNames.first()
                val recInputName = recSession.inputNames.first()
                val recHeight = resolveExpectedRecHeight(recSession, recInputName)

                val allLines = mutableListOf<String>()
                for (tile in tiles) {
                    val boxes = detectTextBoxes(env, detSession, detInputName, tile)
                    if (boxes.isEmpty()) continue
                    val sorted = sortReadingOrder(boxes)
                    for (box in sorted) {
                        val text = recognizeBox(env, recSession, recInputName, recHeight, dict, tile, box)
                        if (text.isNotBlank()) {
                            allLines += text
                        }
                    }
                }
                allLines
            } finally {
                runCatching { detSession?.close() }
                runCatching { recSession?.close() }
                runCatching { opts.close() }
            }
        }
    }

    private fun resolveExpectedRecHeight(session: OrtSession, inputName: String): Int {
        val info = session.inputInfo[inputName]?.info as? TensorInfo ?: return REC_DEFAULT_HEIGHT
        val shape = info.shape
        if (shape.size >= 4 && shape[2] > 0L) {
            return shape[2].toInt().coerceIn(24, 64)
        }
        return REC_DEFAULT_HEIGHT
    }

    private fun detectTextBoxes(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        src: Bitmap,
    ): List<TextBox> {
        val srcW = src.width
        val srcH = src.height
        if (srcW <= 0 || srcH <= 0) return emptyList()

        val scale = min(1f, DET_MAX_SIDE.toFloat() / max(srcW, srcH).toFloat())
        val targetW = max(32, ((srcW * scale) / 32f).roundToInt() * 32)
        val targetH = max(32, ((srcH * scale) / 32f).roundToInt() * 32)

        val resized = if (targetW == srcW && targetH == srcH) {
            src
        } else {
            Bitmap.createScaledBitmap(src, targetW, targetH, true)
        }
        try {
            val pixels = IntArray(targetW * targetH)
            resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
            val area = targetW * targetH
            val chw = FloatArray(3 * area)
            // PP-OCRv5 inference.yml: BGR order, scale 1/255, mean [0.485, 0.456, 0.406], std [0.229, 0.224, 0.225]
            val mean0 = 0.485f; val mean1 = 0.456f; val mean2 = 0.406f
            val invStd0 = 1f / 0.229f; val invStd1 = 1f / 0.224f; val invStd2 = 1f / 0.225f
            val inv255 = 1f / 255f
            for (i in 0 until area) {
                val p = pixels[i]
                val r = ((p shr 16) and 0xFF) * inv255
                val g = ((p shr 8) and 0xFF) * inv255
                val b = (p and 0xFF) * inv255
                chw[i] = (b - mean0) * invStd0
                chw[area + i] = (g - mean1) * invStd1
                chw[2 * area + i] = (r - mean2) * invStd2
            }

            val shape = longArrayOf(1L, 3L, targetH.toLong(), targetW.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), shape).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor)).use { result ->
                    val rawOut = result[0] as? OnnxTensor ?: return emptyList()
                    val outShape = rawOut.info.shape
                    val mapH = outShape[outShape.size - 2].toInt()
                    val mapW = outShape[outShape.size - 1].toInt()
                    val probBuf = rawOut.floatBuffer
                    val probs = FloatArray(mapH * mapW)
                    probBuf.get(probs)
                    return extractBoxesFromProbMap(
                        probs = probs,
                        mapW = mapW,
                        mapH = mapH,
                        srcW = srcW,
                        srcH = srcH,
                    )
                }
            }
        } finally {
            if (resized !== src && !resized.isRecycled) resized.recycle()
        }
    }

    /**
     * Extracts axis-aligned text line boxes from DBNet's probability map using 4-connected
     * component labeling + PaddleOCR DB unclip expansion.
     */
    private fun extractBoxesFromProbMap(
        probs: FloatArray,
        mapW: Int,
        mapH: Int,
        srcW: Int,
        srcH: Int,
    ): List<TextBox> {
        val visited = BooleanArray(mapW * mapH)
        val queue = ArrayDeque<Int>(256)
        val boxes = ArrayList<TextBox>(64)
        val scaleX = srcW.toFloat() / mapW.toFloat()
        val scaleY = srcH.toFloat() / mapH.toFloat()

        for (y in 0 until mapH) {
            val rowOff = y * mapW
            for (x in 0 until mapW) {
                val startIdx = rowOff + x
                if (visited[startIdx] || probs[startIdx] < DET_THRESH) continue

                visited[startIdx] = true
                queue.clear()
                queue.add(startIdx)

                var minX = x; var maxX = x
                var minY = y; var maxY = y
                var count = 0
                var probSum = 0f

                while (queue.isNotEmpty()) {
                    val idx = queue.removeFirst()
                    val cy = idx / mapW
                    val cx = idx - cy * mapW
                    count++
                    probSum += probs[idx]
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    if (cx > 0) {
                        val ni = idx - 1
                        if (!visited[ni] && probs[ni] >= DET_THRESH) {
                            visited[ni] = true
                            queue.add(ni)
                        }
                    }
                    if (cx + 1 < mapW) {
                        val ni = idx + 1
                        if (!visited[ni] && probs[ni] >= DET_THRESH) {
                            visited[ni] = true
                            queue.add(ni)
                        }
                    }
                    if (cy > 0) {
                        val ni = idx - mapW
                        if (!visited[ni] && probs[ni] >= DET_THRESH) {
                            visited[ni] = true
                            queue.add(ni)
                        }
                    }
                    if (cy + 1 < mapH) {
                        val ni = idx + mapW
                        if (!visited[ni] && probs[ni] >= DET_THRESH) {
                            visited[ni] = true
                            queue.add(ni)
                        }
                    }
                }

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (bw < 3 || bh < 3 || count < 6) continue

                val meanScore = probSum / count.toFloat()
                if (meanScore < DET_BOX_THRESH) continue

                // DBNet unclip expansion: d = area * unclip_ratio / perimeter
                val area = (bw * bh).toFloat()
                val perimeter = 2f * (bw + bh).toFloat()
                val expand = (area * DET_UNCLIP_RATIO / perimeter).coerceIn(1.5f, max(bw, bh) * 0.65f)
                val padX = expand * 1.15f
                val padY = expand * 0.95f

                val x1 = ((minX - padX) * scaleX).roundToInt().coerceIn(0, srcW - 1)
                val y1 = ((minY - padY) * scaleY).roundToInt().coerceIn(0, srcH - 1)
                val x2 = ((maxX + 1 + padX) * scaleX).roundToInt().coerceIn(x1 + 1, srcW)
                val y2 = ((maxY + 1 + padY) * scaleY).roundToInt().coerceIn(y1 + 1, srcH)

                if ((x2 - x1) >= 6 && (y2 - y1) >= 6) {
                    boxes += TextBox(x1, y1, x2, y2, meanScore)
                    if (boxes.size >= DET_MAX_CANDIDATES) break
                }
            }
            if (boxes.size >= DET_MAX_CANDIDATES) break
        }
        return boxes
    }

    private fun sortReadingOrder(boxes: List<TextBox>): List<TextBox> {
        if (boxes.size <= 1) return boxes
        val byY = boxes.sortedBy { it.centerY }
        val rows = mutableListOf<MutableList<TextBox>>()
        for (box in byY) {
            val row = rows.lastOrNull()
            if (row == null) {
                rows += mutableListOf(box)
            } else {
                val ref = row.first()
                val tolerance = min(ref.height, box.height) * 0.60f
                if (kotlin.math.abs(box.centerY - ref.centerY) <= tolerance) {
                    row += box
                } else {
                    rows += mutableListOf(box)
                }
            }
        }
        return rows.flatMap { row -> row.sortedBy { it.x1 } }
    }

    private fun recognizeBox(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        recHeight: Int,
        dict: List<String>,
        src: Bitmap,
        box: TextBox,
    ): String {
        val cropW = (box.x2 - box.x1).coerceIn(1, src.width - box.x1)
        val cropH = (box.y2 - box.y1).coerceIn(1, src.height - box.y1)
        if (cropW < 4 || cropH < 4) return ""

        val crop = Bitmap.createBitmap(src, box.x1, box.y1, cropW, cropH)
        val aspect = cropW.toFloat() / cropH.toFloat()
        val resizedW = ceil(recHeight * aspect).toInt().coerceIn(REC_MIN_WIDTH, REC_MAX_WIDTH)
        val resized = Bitmap.createScaledBitmap(crop, resizedW, recHeight, true)
        try {
            val pixels = IntArray(resizedW * recHeight)
            resized.getPixels(pixels, 0, resizedW, 0, 0, resizedW, recHeight)
            val area = resizedW * recHeight
            val chw = FloatArray(3 * area)
            val inv1275 = 1f / 127.5f
            for (i in 0 until area) {
                val p = pixels[i]
                val r = ((p shr 16) and 0xFF) * inv1275 - 1f
                val g = ((p shr 8) and 0xFF) * inv1275 - 1f
                val b = (p and 0xFF) * inv1275 - 1f
                // PaddleOCR rec uses BGR normalized to [-1, 1]
                chw[i] = b
                chw[area + i] = g
                chw[2 * area + i] = r
            }

            val shape = longArrayOf(1L, 3L, recHeight.toLong(), resizedW.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), shape).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor)).use { result ->
                    val rawOut = result[0] as? OnnxTensor ?: return ""
                    val outShape = rawOut.info.shape
                    if (outShape.size < 3) return ""
                    val seqLen = outShape[1].toInt()
                    val numClasses = outShape[2].toInt()
                    val buf = rawOut.floatBuffer
                    val scores = FloatArray(seqLen * numClasses)
                    buf.get(scores)
                    return ctcDecode(scores, seqLen, numClasses, dict)
                }
            }
        } finally {
            if (!resized.isRecycled) resized.recycle()
            if (!crop.isRecycled) crop.recycle()
        }
    }

    private fun ctcDecode(
        scores: FloatArray,
        seqLen: Int,
        numClasses: Int,
        dict: List<String>,
    ): String {
        val sb = StringBuilder()
        var prevIdx = -1
        var confSum = 0f
        var charCount = 0

        for (t in 0 until seqLen) {
            val offset = t * numClasses
            var bestIdx = 0
            var bestVal = scores[offset]
            var minVal = bestVal
            for (c in 1 until numClasses) {
                val v = scores[offset + c]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = c
                }
                if (v < minVal) minVal = v
            }
            if (bestIdx != 0 && bestIdx != prevIdx) {
                val dictIdx = bestIdx - 1
                val token = when {
                    dictIdx in dict.indices -> dict[dictIdx]
                    dictIdx == dict.size -> " "
                    else -> ""
                }
                if (token.isNotEmpty()) {
                    // Convert raw logits to probability if output is not already softmax-normalized
                    val prob = if (bestVal > 1.01f || minVal < -0.01f) {
                        var sumExp = 0.0
                        for (c in 0 until numClasses) {
                            sumExp += kotlin.math.exp((scores[offset + c] - bestVal).toDouble())
                        }
                        if (sumExp > 0.0) (1.0 / sumExp).toFloat() else 0f
                    } else {
                        bestVal.coerceIn(0f, 1f)
                    }
                    sb.append(token)
                    confSum += prob
                    charCount++
                }
            }
            prevIdx = bestIdx
        }

        if (charCount == 0) return ""
        val avgConf = confSum / charCount.toFloat()
        if (avgConf < REC_MIN_CONFIDENCE) return ""
        return sb.toString().trim()
    }

    /**
     * Splits tall mobile screenshots (aspect ratio > 1.45) into overlapping vertical tiles so
     * tiny text lines never get crushed down during detection.
     */
    private fun sliceVerticalTiles(bitmap: Bitmap): List<Bitmap> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || h <= (w * 1.45f).toInt()) {
            return listOf(bitmap)
        }
        val tileH = (w * 1.15f).roundToInt().coerceAtLeast(640).coerceAtMost(h)
        val stride = (tileH * 0.82f).roundToInt().coerceAtLeast(320)
        val tiles = mutableListOf<Bitmap>()
        var top = 0
        while (top < h) {
            val sliceH = min(tileH, h - top)
            if (sliceH < 120 && tiles.isNotEmpty()) break
            tiles += Bitmap.createBitmap(bitmap, 0, top, w, sliceH)
            if (top + sliceH >= h) break
            top += stride
            if (tiles.size >= 4) break
        }
        return if (tiles.isEmpty()) listOf(bitmap) else tiles
    }

    private suspend fun runMlKitOnTiles(tiles: List<Bitmap>): List<String> {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val out = mutableListOf<String>()
            for (tile in tiles) {
                val txt = runCatching {
                    recognizer.process(InputImage.fromBitmap(tile, 0)).await().text.trim()
                }.getOrDefault("")
                if (txt.isNotBlank()) {
                    out += txt.lines().map { it.trim() }.filter { it.isNotBlank() }
                }
            }
            out
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun mergeTileLines(lines: List<String>): String {
        if (lines.isEmpty()) return ""
        val result = ArrayList<String>(lines.size)
        for (raw in lines) {
            val clean = raw.trim()
            if (clean.isBlank()) continue
            // Deduplicate lines repeated inside the 18% tile overlap window
            val tailWindow = result.takeLast(6)
            val isDup = tailWindow.any { prev ->
                prev.equals(clean, ignoreCase = true) ||
                    (clean.length >= 8 && prev.contains(clean, ignoreCase = true))
            }
            if (!isDup) {
                result += clean
            }
        }
        return result.joinToString("\n").trim()
    }

    private fun decodeHighResBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@runCatching null
        var sample = 1
        while (w / (sample * 2) >= maxSide || h / (sample * 2) >= maxSide) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return@runCatching null
        val maxDim = max(decoded.width, decoded.height)
        if (maxDim <= maxSide) {
            decoded
        } else {
            val scale = maxSide.toFloat() / maxDim.toFloat()
            val scaled = Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            )
            if (scaled !== decoded && !decoded.isRecycled) decoded.recycle()
            scaled
        }
    }.getOrNull()

    private fun downloadFile(
        url: String,
        dest: File,
        minBytes: Long,
        onProgress: (Float) -> Unit,
    ) {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "SystemIntelligence/2.30.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("OCR model download failed (HTTP $code)")
            }
            val total = conn.contentLengthLong
            var copied = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        copied += read
                        if (total > 0L) {
                            onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            if (tmp.length() < minBytes) {
                tmp.delete()
                throw IllegalStateException("Incomplete OCR model (${dest.name})")
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                throw IllegalStateException("Unable to save ${dest.name}")
            }
            onProgress(1f)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }
}
