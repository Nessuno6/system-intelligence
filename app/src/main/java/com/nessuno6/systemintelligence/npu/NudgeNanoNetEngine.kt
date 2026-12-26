package com.nessuno6.systemintelligence.npu

import android.content.Context
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Central host for the custom-trained **OpenNudge Nano-Net v2** (16-class INT8 neural classifier)
 * inside System Intelligence. Serves authorized client apps (such as OpenNudge Keyboard) via
 * `IndexedFilesProvider` (`classify_nudge`) in <1 ms on CPU with zero duplicate model storage.
 */
object NudgeNanoNetEngine {

    const val ASSET_NAME = "opennudge_nanonet_v2.bin"
    const val MODEL_NAME = "OpenNudge Nano-Net v2 (System Intelligence)"
    const val NUM_CLASSES = 16

    private const val EXPECTED_MAGIC = 0x324E4E4F // "ONN2" little-endian
    private val WORD_REGEX = Regex("[a-z0-9àèéìòóù']+")
    private val TIME_REGEX = Regex("""\b(\d{1,2}:\d{2}|\d{1,2}\s*(am|pm)|alle\s+\d{1,2})\b""")
    private val DIGIT_REGEX = Regex("""\d""")
    private val MATH_REGEX = Regex("""(\d+\s*[/÷x*+-]\s*\d+|\b(eur|usd|gbp|chf|euro|dollari|divided|diviso|split)\b)""")

    data class ClassificationResult(
        val scores: FloatArray,
        val latencyMicros: Long,
        val paramCount: Int,
        val sizeBytes: Int,
    )

    private class Weights(
        val numBuckets: Int,
        val hidden1: Int,
        val hidden2: Int,
        val numClasses: Int,
        val scales1: FloatArray,
        val b1: FloatArray,
        val qW1: ByteArray,
        val scales2: FloatArray,
        val b2: FloatArray,
        val qW2: ByteArray,
        val scales3: FloatArray,
        val b3: FloatArray,
        val qW3: ByteArray,
        val sizeBytes: Int,
    ) {
        val paramCount: Int =
            numBuckets * hidden1 + hidden1 +
                hidden1 * hidden2 + hidden2 +
                hidden2 * numClasses + numClasses
    }

    @Volatile
    private var weights: Weights? = null

    fun ensureLoaded(context: Context): Boolean {
        if (weights != null) return true
        return synchronized(this) {
            if (weights != null) return@synchronized true
            runCatching {
                context.applicationContext.assets.open(ASSET_NAME).use { loadFromStream(it) }
            }.getOrDefault(false)
        }
    }

    private fun loadFromStream(stream: InputStream): Boolean {
        val raw = stream.readBytes()
        if (raw.size < 24) return false
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.int != EXPECTED_MAGIC || buf.int != 2) return false
        val numBuckets = buf.int
        val hidden1 = buf.int
        val hidden2 = buf.int
        val numClasses = buf.int
        if (numBuckets <= 0 || hidden1 <= 0 || hidden2 <= 0 || numClasses != NUM_CLASSES) return false

        fun readFloats(n: Int): FloatArray = FloatArray(n) { buf.float }
        fun readBytes(n: Int): ByteArray = ByteArray(n).also { buf.get(it) }

        val scales1 = readFloats(hidden1)
        val b1 = readFloats(hidden1)
        val qW1 = readBytes(numBuckets * hidden1)

        val scales2 = readFloats(hidden2)
        val b2 = readFloats(hidden2)
        val qW2 = readBytes(hidden1 * hidden2)

        val scales3 = readFloats(numClasses)
        val b3 = readFloats(numClasses)
        val qW3 = readBytes(hidden2 * numClasses)

        weights = Weights(
            numBuckets = numBuckets,
            hidden1 = hidden1,
            hidden2 = hidden2,
            numClasses = numClasses,
            scales1 = scales1,
            b1 = b1,
            qW1 = qW1,
            scales2 = scales2,
            b2 = b2,
            qW2 = qW2,
            scales3 = scales3,
            b3 = b3,
            qW3 = qW3,
            sizeBytes = raw.size,
        )
        return true
    }

    fun classify(context: Context, text: String): ClassificationResult? {
        if (!ensureLoaded(context)) return null
        val w = weights ?: return null
        val t0 = System.nanoTime()
        val features = extractHashedFeatures(text, w.numBuckets)
        if (features.isEmpty()) {
            return ClassificationResult(FloatArray(w.numClasses), 1L, w.paramCount, w.sizeBytes)
        }

        val h1 = FloatArray(w.hidden1)
        for ((bucket, value) in features) {
            val rowOffset = bucket * w.hidden1
            for (j in 0 until w.hidden1) {
                h1[j] += value * w.qW1[rowOffset + j].toFloat()
            }
        }
        for (j in 0 until w.hidden1) {
            val v = h1[j] * w.scales1[j] + w.b1[j]
            h1[j] = if (v > 0f) v else 0f
        }

        val h2 = FloatArray(w.hidden2)
        for (i in 0 until w.hidden1) {
            val act = h1[i]
            if (act == 0f) continue
            val rowOffset = i * w.hidden2
            for (j in 0 until w.hidden2) {
                h2[j] += act * w.qW2[rowOffset + j].toFloat()
            }
        }
        for (j in 0 until w.hidden2) {
            val v = h2[j] * w.scales2[j] + w.b2[j]
            h2[j] = if (v > 0f) v else 0f
        }

        val out = FloatArray(w.numClasses)
        for (i in 0 until w.hidden2) {
            val act = h2[i]
            if (act == 0f) continue
            val rowOffset = i * w.numClasses
            for (j in 0 until w.numClasses) {
                out[j] += act * w.qW3[rowOffset + j].toFloat()
            }
        }
        for (j in 0 until w.numClasses) {
            val logit = (out[j] * w.scales3[j] + w.b3[j]).coerceIn(-30f, 30f)
            out[j] = (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat()
        }

        val micros = ((System.nanoTime() - t0) / 1_000L).coerceAtLeast(1L)
        return ClassificationResult(out, micros, w.paramCount, w.sizeBytes)
    }

    private fun fnv1a32(text: String): Int {
        var h = 0x811C9DC5.toInt()
        for (b in text.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toInt() and 0xFF)
            h *= 0x01000193
        }
        return h
    }

    private fun extractHashedFeatures(text: String, numBuckets: Int): HashMap<Int, Float> {
        val clean = text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        val counts = HashMap<Int, Float>(128)
        if (clean.isEmpty()) return counts

        val mask = numBuckets - 1
        fun addFeat(feat: String, weight: Float) {
            val h = fnv1a32(feat)
            val idx = h and mask
            val sign = if ((h ushr 31) == 0) 1f else -1f
            counts[idx] = (counts[idx] ?: 0f) + sign * weight
        }

        val words = WORD_REGEX.findAll(clean).map { it.value }.toList()
        for (i in words.indices) {
            addFeat("w:${words[i]}", 1.45f)
            if (i + 1 < words.size) addFeat("b:${words[i]}_${words[i + 1]}", 1.25f)
        }

        val capped = if (clean.length > 220) clean.substring(0, 220) else clean
        val padded = "^$capped$"
        val n = padded.length
        for (i in 0 until n - 2) addFeat("c3:${padded.substring(i, i + 3)}", 0.55f)
        for (i in 0 until n - 3) addFeat("c4:${padded.substring(i, i + 4)}", 0.65f)

        if (clean.contains('?')) addFeat("s:qmark", 1.4f)
        if (TIME_REGEX.containsMatchIn(clean)) addFeat("s:time", 1.5f)
        if (DIGIT_REGEX.containsMatchIn(clean)) addFeat("s:digit", 0.9f)
        if (MATH_REGEX.containsMatchIn(clean)) addFeat("s:math", 1.5f)
        if (clean.contains('@')) addFeat("s:at", 1.1f)
        if (words.size <= 4) addFeat("s:short", 0.8f) else if (words.size >= 14) addFeat("s:long", 0.6f)

        var normSq = 0.0
        for (v in counts.values) normSq += v.toDouble() * v.toDouble()
        val norm = sqrt(normSq).toFloat()
        if (norm > 1e-8f) {
            val inv = 1f / norm
            for (entry in counts.entries) entry.setValue(entry.value * inv)
        }
        return counts
    }
}
