package com.nessuno6.systemintelligence.npu

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.sqrt

/**
 * Dedicated on-device face identity recognition engine using MobileFaceNet (`mobilefacenet.tflite`)
 * running via LiteRT 2.3.0 CompiledModel API (GPU with automatic CPU fallback).
 *
 * Contract:
 * - Input: [1, 112, 112, 3] Float32 RGB normalized to (channel - 128f) / 128f
 * - Output: [1, 192] Float32 L2-normalized facial identity embedding
 */
class MobileFaceNetEngine(context: Context) : AutoCloseable {

    private val appCtx = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "litert-mobilefacenet").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var helper: LiteRtFaceHelper? = null
    private var activeBackend: String = "Uninitialized"

    val backendLabel: String
        get() = activeBackend

    suspend fun ensureReady(): Boolean = withContext(dispatcher) {
        if (helper != null) return@withContext true
        helper = try {
            activeBackend = "MobileFaceNet (LiteRT GPU)"
            LiteRtFaceHelper(appCtx, Accelerator.GPU)
        } catch (t: Throwable) {
            Log.w(TAG, "LiteRT GPU unavailable for MobileFaceNet, falling back to CPU", t)
            try {
                activeBackend = "MobileFaceNet (LiteRT CPU)"
                LiteRtFaceHelper(appCtx, Accelerator.CPU)
            } catch (cpuErr: Throwable) {
                Log.e(TAG, "Failed to initialize MobileFaceNet on CPU", cpuErr)
                activeBackend = "Unavailable"
                null
            }
        }
        helper != null
    }

    /**
     * Computes a 192-dim L2-normalized facial identity embedding for a 112x112 face crop.
     */
    suspend fun embedFace(alignedFace: Bitmap): FloatArray? = withContext(dispatcher) {
        val h = helper ?: return@withContext null
        val prepared = ensureArgb112(alignedFace)
        try {
            val input = bitmapToFloatArray(prepared)
            val raw = h.infer(input)
            l2Normalize(raw)
        } finally {
            if (prepared !== alignedFace && !prepared.isRecycled) {
                prepared.recycle()
            }
        }
    }

    override fun close() {
        runCatching {
            executor.submit {
                helper?.close()
                helper = null
            }.get()
        }
        executor.shutdown()
    }

    private class LiteRtFaceHelper(context: Context, accelerator: Accelerator) : AutoCloseable {
        private val model = CompiledModel.create(
            context.assets,
            MODEL_ASSET,
            CompiledModel.Options(accelerator),
            sharedEnvironment,
        )
        private val inputs = mutableListOf<TensorBuffer>()
        private val outputs = mutableListOf<TensorBuffer>()

        init {
            try {
                inputs += model.createInputBuffers()
                outputs += model.createOutputBuffers()
                // Mandatory warm-up inference on the confined thread
                infer(FloatArray(INPUT_ELEMENTS))
            } catch (e: Exception) {
                close()
                throw e
            }
        }

        fun infer(input: FloatArray): FloatArray {
            inputs[0].writeFloat(input)
            model.run(inputs, outputs)
            return outputs[0].readFloat()
        }

        override fun close() {
            (inputs + outputs).forEach { runCatching { it.close() } }
            runCatching { model.close() }
        }
    }

    companion object {
        private const val TAG = "MobileFaceNetEngine"
        private const val MODEL_ASSET = "mobilefacenet.tflite"
        const val INPUT_DIM = 112
        private const val INPUT_ELEMENTS = INPUT_DIM * INPUT_DIM * 3
        private val sharedEnvironment by lazy { Environment.create() }

        private fun ensureArgb112(src: Bitmap): Bitmap {
            val software = if (src.config != Bitmap.Config.ARGB_8888) {
                src.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                src
            }
            if (software.width == INPUT_DIM && software.height == INPUT_DIM) {
                return software
            }
            val scaled = Bitmap.createScaledBitmap(software, INPUT_DIM, INPUT_DIM, true)
            if (software !== src && software !== scaled && !software.isRecycled) {
                software.recycle()
            }
            return scaled
        }

        private fun bitmapToFloatArray(bitmap: Bitmap): FloatArray {
            val pixels = IntArray(INPUT_DIM * INPUT_DIM)
            bitmap.getPixels(pixels, 0, INPUT_DIM, 0, 0, INPUT_DIM, INPUT_DIM)
            val out = FloatArray(INPUT_ELEMENTS)
            var idx = 0
            for (p in pixels) {
                val r = ((p shr 16) and 0xFF).toFloat()
                val g = ((p shr 8) and 0xFF).toFloat()
                val b = (p and 0xFF).toFloat()
                out[idx++] = (r - 128f) / 128f
                out[idx++] = (g - 128f) / 128f
                out[idx++] = (b - 128f) / 128f
            }
            return out
        }

        fun l2Normalize(vec: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vec) sumSq += v.toDouble() * v.toDouble()
            val norm = sqrt(sumSq).toFloat().coerceAtLeast(1e-6f)
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }
    }
}
