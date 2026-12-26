package com.nessuno6.systemintelligence.npu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class WhisperUiState(
    val downloaded: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val statusMessage: String = "",
)

data class WhisperTranscriptionResult(
    val text: String,
    val languageCode: String,
)

/**
 * Lightweight on-device multilingual speech-to-text engine backed by OpenAI Whisper Base (INT8 ONNX)
 * running on ONNX Runtime Android.
 *
 * - Total footprint: ~74 MB on disk (22 MB encoder + 51 MB decoder + 1 MB vocab)
 * - Auto-detects Italian (<|it|>) or English (<|en|>) cleanly without language-pack errors
 * - Immediately closes ONNX sessions after transcription so idle RAM stays 0 MB
 */
object WhisperOnDeviceTranscriber {

    private const val TAG = "WhisperTranscriber"
    private const val REPO_BASE = "https://huggingface.co/onnx-community/whisper-base/resolve/main"

    // Note: encoder_model_int8.onnx uses ConvInteger(10) which ONNX Runtime Android ARM64 does
    // not implement (ORT_NOT_IMPLEMENTED). Standard FP32 encoder_model.onnx (~79 MB) uses standard
    // Conv and runs natively, paired with decoder_model_int8.onnx (~51 MB, MatMul-only).
    private const val FILE_ENCODER = "encoder_model.onnx"
    private const val LEGACY_INT8_ENCODER = "encoder_model_int8.onnx"
    private const val FILE_DECODER = "decoder_model_int8.onnx"
    private const val FILE_VOCAB = "vocab.json"

    private const val URL_ENCODER = "$REPO_BASE/onnx/$FILE_ENCODER"
    private const val URL_DECODER = "$REPO_BASE/onnx/$FILE_DECODER"
    private const val URL_VOCAB = "$REPO_BASE/$FILE_VOCAB"

    private const val MIN_ENCODER_BYTES = 70_000_000L
    private const val MIN_DECODER_BYTES = 45_000_000L
    private const val MIN_VOCAB_BYTES = 500_000L

    // OpenAI Whisper Base audio & token constants (verified from config.json / generation_config.json)
    private const val SAMPLE_RATE = 16_000
    private const val N_FFT = 400
    private const val N_BINS = N_FFT / 2 + 1 // 201
    private const val HOP_LENGTH = 160
    private const val N_MELS = 80
    private const val CHUNK_SECONDS = 30
    private const val CHUNK_SAMPLES = SAMPLE_RATE * CHUNK_SECONDS // 480,000
    private const val N_FRAMES = 3000

    private const val VOCAB_SIZE = 51_865
    private const val TOKEN_EOT = 50_257L
    private const val TOKEN_SOT = 50_258L
    private const val TOKEN_LANG_EN = 50_259L
    private const val TOKEN_LANG_IT = 50_274L
    private const val TOKEN_TRANSCRIBE = 50_359L
    private const val TOKEN_NO_TIMESTAMPS = 50_363L
    private const val TOKEN_SPECIAL_START = 50_257L
    private const val MAX_DECODE_TOKENS = 200

    // Official OpenAI whisper-base generation_config.json token suppression sets
    private val BEGIN_SUPPRESS_TOKENS = intArrayOf(220, 50_257)
    private val SUPPRESS_TOKENS = booleanArrayOf().let {
        val mask = BooleanArray(VOCAB_SIZE)
        val suppressed = intArrayOf(
            1, 2, 7, 8, 9, 10, 14, 25, 26, 27, 28, 29, 31, 58, 59, 60, 61, 62, 63,
            90, 91, 92, 93, 359, 503, 522, 542, 873, 893, 902, 918, 922, 931, 1350,
            1853, 1982, 2460, 2627, 3246, 3253, 3268, 3536, 3846, 3961, 4183, 4667,
            6585, 6647, 7273, 9061, 9383, 10428, 10929, 11938, 12033, 12331, 12562,
            13793, 14157, 14635, 15265, 15618, 16553, 16604, 18362, 18956, 20075,
            21675, 22520, 26130, 26161, 26435, 28279, 29464, 31650, 32302, 32470,
            36865, 42863, 47425, 49870, 50254,
        )
        for (id in suppressed) {
            if (id in mask.indices) mask[id] = true
        }
        mask
    }

    private val mutex = Mutex()
    private val _state = MutableStateFlow(WhisperUiState())
    val state: StateFlow<WhisperUiState> = _state.asStateFlow()

    @Volatile
    private var cachedVocab: Array<String?>? = null

    private fun modelDir(context: Context): File =
        File(context.applicationContext.filesDir, "whisper").apply { mkdirs() }

    fun isModelDownloaded(context: Context): Boolean {
        val dir = modelDir(context)
        val enc = File(dir, FILE_ENCODER)
        val dec = File(dir, FILE_DECODER)
        val voc = File(dir, FILE_VOCAB)
        return enc.exists() && enc.length() >= MIN_ENCODER_BYTES &&
            dec.exists() && dec.length() >= MIN_DECODER_BYTES &&
            voc.exists() && voc.length() >= MIN_VOCAB_BYTES
    }

    fun refreshState(context: Context) {
        val ready = isModelDownloaded(context)
        _state.update { it.copy(downloaded = ready) }
    }

    fun deleteModel(context: Context) {
        runCatching {
            modelDir(context).deleteRecursively()
            cachedVocab = null
        }
        _state.update {
            WhisperUiState(downloaded = false, statusMessage = "Model removed")
        }
    }

    suspend fun ensureDownloaded(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        if (isModelDownloaded(context)) {
            _state.update { it.copy(downloaded = true, isDownloading = false, downloadProgress = 1f) }
            return@withContext Result.success(Unit)
        }
        mutex.withLock {
            if (isModelDownloaded(context)) {
                _state.update { it.copy(downloaded = true, isDownloading = false, downloadProgress = 1f) }
                return@withLock Result.success(Unit)
            }
            val dir = modelDir(context)
            // Remove legacy incompatible INT8 encoder if present from older versions
            runCatching { File(dir, LEGACY_INT8_ENCODER).takeIf { it.exists() }?.delete() }
            _state.update {
                it.copy(isDownloading = true, downloadProgress = 0.02f, statusMessage = "Downloading Whisper Base (130 MB)…")
            }
            val files = listOf(
                Triple(URL_VOCAB, File(dir, FILE_VOCAB) to MIN_VOCAB_BYTES, 0.02f to 0.05f),
                Triple(URL_ENCODER, File(dir, FILE_ENCODER) to MIN_ENCODER_BYTES, 0.05f to 0.65f),
                Triple(URL_DECODER, File(dir, FILE_DECODER) to MIN_DECODER_BYTES, 0.65f to 1.0f),
            )
            runCatching {
                for ((url, targetWithMin, range) in files) {
                    val (target, minBytes) = targetWithMin
                    if (target.exists() && target.length() >= minBytes) continue
                    downloadFile(url, target) { frac ->
                        val totalP = range.first + (range.second - range.first) * frac
                        _state.update { it.copy(downloadProgress = totalP.coerceIn(0.02f, 0.99f)) }
                    }
                }
                if (!isModelDownloaded(context)) {
                    throw IllegalStateException("Downloaded Whisper files are incomplete")
                }
                _state.update {
                    it.copy(downloaded = true, isDownloading = false, downloadProgress = 1f, statusMessage = "Ready")
                }
            }.onFailure { err ->
                Log.e(TAG, "Whisper download failed", err)
                _state.update {
                    it.copy(
                        downloaded = isModelDownloaded(context),
                        isDownloading = false,
                        downloadProgress = 0f,
                        statusMessage = err.message ?: "Download failed",
                    )
                }
            }
        }
    }

    /**
     * Decodes [audioUri] to 16 kHz mono PCM, runs on-device Whisper Base INT8 (auto-detecting
     * Italian or English), and closes the ONNX sessions immediately afterward.
     */
    suspend fun transcribeUri(
        context: Context,
        audioUri: Uri,
    ): Result<WhisperTranscriptionResult> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val dl = ensureDownloaded(appCtx)
        if (dl.isFailure) {
            return@withContext Result.failure(dl.exceptionOrNull() ?: IllegalStateException("Whisper model unavailable"))
        }

        val pcm = runCatching { decodeAudioUriTo16kMono(appCtx, audioUri) }
            .getOrElse { err ->
                Log.e(TAG, "Audio decode failed for $audioUri", err)
                return@withContext Result.failure(err)
            }
        if (pcm.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Recorded audio is empty"))
        }
        var peakAbs = 0f
        for (sample in pcm) {
            val a = kotlin.math.abs(sample)
            if (a > peakAbs) peakAbs = a
        }
        val durationSec = pcm.size.toFloat() / SAMPLE_RATE.toFloat()
        Log.i(TAG, "Decoded audio: ${pcm.size} samples (${"%.2f".format(durationSec)}s), peak=$peakAbs")
        if (peakAbs < 0.0025f) {
            Log.w(TAG, "Audio clip is effectively silent (peak=$peakAbs); skipping Whisper")
            return@withContext Result.failure(
                IllegalStateException("Recorded audio is silent — check microphone access"),
            )
        }

        mutex.withLock {
            runCatching {
                val dir = modelDir(appCtx)
                val vocab = loadVocab(File(dir, FILE_VOCAB))
                val env = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setIntraOpNumThreads(4)
                }
                val encoder = env.createSession(File(dir, FILE_ENCODER).absolutePath, opts)
                val decoder = env.createSession(File(dir, FILE_DECODER).absolutePath, opts)
                try {
                    val chunks = mutableListOf<String>()
                    var detectedLang = "en"
                    var offset = 0
                    while (offset < pcm.size) {
                        val end = min(offset + CHUNK_SAMPLES, pcm.size)
                        val slice = pcm.copyOfRange(offset, end)
                        val (chunkText, lang) = transcribeChunk(env, encoder, decoder, vocab, slice)
                        if (offset == 0) detectedLang = lang
                        if (chunkText.isNotBlank()) chunks.add(chunkText.trim())
                        offset = end
                    }
                    val fullText = chunks.joinToString(" ").replace(Regex("\\s+"), " ").trim()
                    WhisperTranscriptionResult(text = fullText, languageCode = detectedLang)
                } finally {
                    runCatching { encoder.close() }
                    runCatching { decoder.close() }
                    runCatching { opts.close() }
                }
            }
        }
    }

    private fun transcribeChunk(
        env: OrtEnvironment,
        encoder: OrtSession,
        decoder: OrtSession,
        vocab: Array<String?>,
        pcm16k: FloatArray,
    ): Pair<String, String> {
        val mel = computeLogMelSpectrogram(pcm16k)
        val inputTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(mel),
            longArrayOf(1L, N_MELS.toLong(), N_FRAMES.toLong()),
        )
        val encoderInputName = encoder.inputNames.firstOrNull() ?: "input_features"
        val encOutputs = inputTensor.use { tensor ->
            encoder.run(mapOf(encoderInputName to tensor))
        }

        val hiddenTensor = encOutputs.use { res ->
            val raw = res[0].value as Array<Array<FloatArray>>
            val seq = raw[0].size
            val dim = raw[0][0].size
            val flat = FloatArray(seq * dim)
            var idx = 0
            for (t in 0 until seq) {
                System.arraycopy(raw[0][t], 0, flat, idx, dim)
                idx += dim
            }
            OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), longArrayOf(1L, seq.toLong(), dim.toLong()))
        }

        return hiddenTensor.use { hidden ->
            // Step 1: Detect Italian vs English from the first decoder step after <|startoftranscript|>
            val langLogits = runDecoderLastStep(env, decoder, longArrayOf(TOKEN_SOT), hidden)
            val enScore = langLogits[TOKEN_LANG_EN.toInt()]
            val itScore = langLogits[TOKEN_LANG_IT.toInt()]
            val langToken = if (itScore > enScore) TOKEN_LANG_IT else TOKEN_LANG_EN
            val langCode = if (langToken == TOKEN_LANG_IT) "it" else "en"
            Log.i(TAG, "Whisper lang detect: it=$itScore en=$enScore -> $langCode")

            // Step 2: Greedy autoregressive decoding
            val tokens = ArrayList<Long>(64).apply {
                add(TOKEN_SOT)
                add(langToken)
                add(TOKEN_TRANSCRIBE)
                add(TOKEN_NO_TIMESTAMPS)
            }
            val generatedIds = ArrayList<Int>(64)

            for (step in 0 until MAX_DECODE_TOKENS) {
                val logits = runDecoderLastStep(env, decoder, tokens.toLongArray(), hidden)
                var bestId = TOKEN_EOT.toInt()
                var bestVal = Float.NEGATIVE_INFINITY

                // Apply official Whisper token suppression + begin_suppress_tokens on step 0
                val suppressStart = step == 0
                for (id in 0..TOKEN_EOT.toInt()) {
                    if (SUPPRESS_TOKENS[id]) continue
                    if (suppressStart && (id == BEGIN_SUPPRESS_TOKENS[0] || id == BEGIN_SUPPRESS_TOKENS[1])) continue
                    val v = logits[id]
                    if (v > bestVal) {
                        bestVal = v
                        bestId = id
                    }
                }
                if (bestId == TOKEN_EOT.toInt()) break

                // Guard against 1-gram, 2-gram, and 3-gram decoder repetition loops
                val n = generatedIds.size
                val repeat1 = n >= 3 &&
                    generatedIds[n - 1] == bestId &&
                    generatedIds[n - 2] == bestId &&
                    generatedIds[n - 3] == bestId
                val repeat2 = n >= 5 &&
                    generatedIds[n - 2] == bestId &&
                    generatedIds[n - 4] == bestId &&
                    generatedIds[n - 1] == generatedIds[n - 3]
                val repeat3 = n >= 7 &&
                    generatedIds[n - 3] == bestId &&
                    generatedIds[n - 6] == bestId &&
                    generatedIds[n - 1] == generatedIds[n - 4] &&
                    generatedIds[n - 2] == generatedIds[n - 5]
                if (repeat1 || repeat2 || repeat3) {
                    Log.w(TAG, "Stopped Whisper repetition loop at step=$step")
                    break
                }
                tokens.add(bestId.toLong())
                if (bestId < TOKEN_SPECIAL_START) {
                    generatedIds.add(bestId)
                }
            }

            val decoded = decodeWhisperTokens(generatedIds, vocab)
            Log.i(TAG, "Whisper chunk decoded (${generatedIds.size} tokens, lang=$langCode): ${decoded.take(80)}")
            decoded to langCode
        }
    }

    private fun runDecoderLastStep(
        env: OrtEnvironment,
        decoder: OrtSession,
        inputIds: LongArray,
        encoderHiddenStates: OnnxTensor,
    ): FloatArray {
        val idsTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(inputIds),
            longArrayOf(1L, inputIds.size.toLong()),
        )
        return idsTensor.use { ids ->
            val inputs = HashMap<String, OnnxTensor>(2)
            for (name in decoder.inputNames) {
                when {
                    name.contains("input_ids", ignoreCase = true) -> inputs[name] = ids
                    name.contains("encoder", ignoreCase = true) -> inputs[name] = encoderHiddenStates
                }
            }
            if (inputs.size < 2) {
                inputs["input_ids"] = ids
                inputs["encoder_hidden_states"] = encoderHiddenStates
            }
            decoder.run(inputs).use { out ->
                val logits3d = out[0].value as Array<Array<FloatArray>>
                val lastIdx = logits3d[0].lastIndex
                logits3d[0][lastIdx].copyOf()
            }
        }
    }

    // ─── Audio Decoding (MediaExtractor + MediaCodec -> 16 kHz mono float PCM) ───

    private fun decodeAudioUriTo16kMono(context: Context, uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) {
                throw IllegalStateException("No audio track found in recording")
            }
            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            val codec = MediaCodec.createDecoderByType(mime)
            val pcmShorts = ArrayList<Short>(SAMPLE_RATE * 10)
            try {
                codec.configure(trackFormat, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false

                while (!sawOutputEos) {
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            if (info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)!!
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                                val shortCount = info.size / 2
                                if (channelCount <= 1) {
                                    for (i in 0 until shortCount) {
                                        pcmShorts.add(slice.short)
                                    }
                                } else {
                                    val frames = shortCount / channelCount
                                    for (f in 0 until frames) {
                                        var sum = 0
                                        for (ch in 0 until channelCount) {
                                            sum += slice.short.toInt()
                                        }
                                        pcmShorts.add((sum / channelCount).toShort())
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }

            if (pcmShorts.isEmpty()) return FloatArray(0)
            val monoFloat = FloatArray(pcmShorts.size) { i -> pcmShorts[i] / 32768f }
            return if (sampleRate == SAMPLE_RATE) {
                monoFloat
            } else {
                resampleLinear(monoFloat, sampleRate, SAMPLE_RATE)
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (input.size / ratio).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val lastIdx = input.lastIndex
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = (pos - idx0).toFloat()
            out[i] = input[idx0] * (1f - frac) + input[idx1] * frac
        }
        return out
    }

    // ─── Exact OpenAI Whisper 80-bin Log-Mel Spectrogram (N_FFT=400, HOP=160) ───

    private val hannWindow: FloatArray by lazy {
        FloatArray(N_FFT) { n -> (0.5 * (1.0 - cos(2.0 * PI * n / N_FFT))).toFloat() }
    }

    private val dftCosTable: FloatArray by lazy {
        FloatArray(N_BINS * N_FFT) { idx ->
            val k = idx / N_FFT
            val n = idx % N_FFT
            cos(2.0 * PI * k * n / N_FFT).toFloat()
        }
    }

    private val dftSinTable: FloatArray by lazy {
        FloatArray(N_BINS * N_FFT) { idx ->
            val k = idx / N_FFT
            val n = idx % N_FFT
            sin(2.0 * PI * k * n / N_FFT).toFloat()
        }
    }

    private class MelFilterRow(val startBin: Int, val weights: FloatArray)

    private val melFilters: Array<MelFilterRow> by lazy { buildSlaneyMelFilters() }

    private fun hzToMelSlaney(hz: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (hz >= minLogHz) {
            minLogMel + ln(hz / minLogHz) / logStep
        } else {
            hz / fSp
        }
    }

    private fun melToHzSlaney(mel: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (mel >= minLogMel) {
            minLogHz * kotlin.math.exp(logStep * (mel - minLogMel))
        } else {
            mel * fSp
        }
    }

    private fun buildSlaneyMelFilters(): Array<MelFilterRow> {
        val fMin = 0.0
        val fMax = SAMPLE_RATE / 2.0
        val melMin = hzToMelSlaney(fMin)
        val melMax = hzToMelSlaney(fMax)
        val melPoints = DoubleArray(N_MELS + 2) { i ->
            melMin + (melMax - melMin) * i / (N_MELS + 1)
        }
        val hzPoints = DoubleArray(N_MELS + 2) { i -> melToHzSlaney(melPoints[i]) }
        val fftFreqs = DoubleArray(N_BINS) { k -> k * SAMPLE_RATE.toDouble() / N_FFT }

        return Array(N_MELS) { m ->
            val fLeft = hzPoints[m]
            val fCenter = hzPoints[m + 1]
            val fRight = hzPoints[m + 2]
            val enorm = 2.0 / (fRight - fLeft)

            var first = -1
            var last = -1
            val full = FloatArray(N_BINS)
            for (k in 0 until N_BINS) {
                val f = fftFreqs[k]
                val lower = (f - fLeft) / (fCenter - fLeft)
                val upper = (fRight - f) / (fRight - fCenter)
                val w = max(0.0, min(lower, upper)) * enorm
                if (w > 0.0) {
                    if (first < 0) first = k
                    last = k
                    full[k] = w.toFloat()
                }
            }
            if (first < 0) {
                MelFilterRow(0, FloatArray(0))
            } else {
                MelFilterRow(first, full.copyOfRange(first, last + 1))
            }
        }
    }

    private fun computeLogMelSpectrogram(pcm16k: FloatArray): FloatArray {
        val pad = N_FFT / 2 // 200
        val activeSamples = min(pcm16k.size, CHUNK_SAMPLES)
        val activeFrames = min(((activeSamples + HOP_LENGTH - 1) / HOP_LENGTH) + 2, N_FRAMES)

        val padded = FloatArray(activeSamples + pad * 2)
        // Reflect pad left
        for (i in 0 until pad) {
            val src = min(pad - i, activeSamples - 1).coerceAtLeast(0)
            padded[i] = pcm16k[src]
        }
        System.arraycopy(pcm16k, 0, padded, pad, activeSamples)
        // Zero-pad right beyond actual audio (matching 30s zero-padding in Whisper)

        val melOut = FloatArray(N_MELS * N_FRAMES) { -10f } // log10(1e-10) = -10.0
        val win = hannWindow
        val cosT = dftCosTable
        val sinT = dftSinTable
        val filters = melFilters

        val windowed = FloatArray(N_FFT)
        val power = FloatArray(N_BINS)
        var maxLog = -10f

        for (frame in 0 until activeFrames) {
            val start = frame * HOP_LENGTH
            for (n in 0 until N_FFT) {
                val sIdx = start + n
                windowed[n] = if (sIdx < padded.size) padded[sIdx] * win[n] else 0f
            }
            // Exact 400-point real DFT magnitude squared
            for (k in 0 until N_BINS) {
                val base = k * N_FFT
                var re = 0f
                var im = 0f
                for (n in 0 until N_FFT) {
                    val x = windowed[n]
                    re += x * cosT[base + n]
                    im -= x * sinT[base + n]
                }
                power[k] = re * re + im * im
            }
            for (m in 0 until N_MELS) {
                val row = filters[m]
                var energy = 0f
                val wArr = row.weights
                val b0 = row.startBin
                for (i in wArr.indices) {
                    energy += power[b0 + i] * wArr[i]
                }
                val logVal = log10(max(energy, 1e-10f))
                melOut[m * N_FRAMES + frame] = logVal
                if (logVal > maxLog) maxLog = logVal
            }
        }

        val floor = maxLog - 8.0f
        for (i in melOut.indices) {
            val clamped = max(melOut[i], floor)
            melOut[i] = (clamped + 4.0f) / 4.0f
        }
        return melOut
    }

    // ─── GPT-2 / Whisper Byte-Level BPE Token Decoding ──────────────────────────

    private val unicodeToByte: Map<Char, Byte> by lazy {
        val direct = ArrayList<Int>(256)
        for (b in 33..126) direct.add(b)
        for (b in 161..172) direct.add(b)
        for (b in 174..255) direct.add(b)
        val directSet = direct.toHashSet()
        val map = HashMap<Char, Byte>(256)
        for (b in direct) {
            map[b.toChar()] = b.toByte()
        }
        var extra = 0
        for (b in 0..255) {
            if (b !in directSet) {
                map[(256 + extra).toChar()] = b.toByte()
                extra++
            }
        }
        map
    }

    private fun loadVocab(vocabFile: File): Array<String?> {
        cachedVocab?.let { return it }
        val json = JSONObject(vocabFile.readText(Charsets.UTF_8))
        val arr = arrayOfNulls<String>(VOCAB_SIZE)
        val keys = json.keys()
        while (keys.hasNext()) {
            val tokenStr = keys.next()
            val id = json.optInt(tokenStr, -1)
            if (id in 0 until VOCAB_SIZE) {
                arr[id] = tokenStr
            }
        }
        cachedVocab = arr
        return arr
    }

    private fun decodeWhisperTokens(ids: List<Int>, vocab: Array<String?>): String {
        val sb = StringBuilder()
        for (id in ids) {
            if (id in vocab.indices) {
                vocab[id]?.let { sb.append(it) }
            }
        }
        val rawStr = sb.toString()
        val byteMap = unicodeToByte
        val bytes = ByteArray(rawStr.length)
        var outLen = 0
        for (ch in rawStr) {
            val b = byteMap[ch]
            if (b != null) {
                bytes[outLen++] = b
            }
        }
        return String(bytes, 0, outLen, Charsets.UTF_8).trim()
    }

    private fun downloadFile(urlStr: String, target: File, onProgress: (Float) -> Unit) {
        val tmp = File(target.parentFile, "${target.name}.part")
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "SystemIntelligence-Android")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code downloading ${target.name}")
            }
            val total = conn.contentLengthLong
            var copied = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        copied += read
                        if (total > 0L) {
                            onProgress((copied.toDouble() / total.toDouble()).toFloat())
                        }
                    }
                    output.flush()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            onProgress(1f)
        } finally {
            conn.disconnect()
            if (tmp.exists() && !target.exists()) tmp.delete()
        }
    }
}
