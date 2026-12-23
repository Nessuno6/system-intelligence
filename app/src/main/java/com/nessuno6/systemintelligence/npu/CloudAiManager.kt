package com.nessuno6.systemintelligence.npu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nessuno6.systemintelligence.data.IndexPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class GeminiApiKeyEntry(
    val id: String,
    val label: String,
    val apiKey: String,
    val enabled: Boolean = true,
    val lastError: String = "",
    val lastUsedMs: Long = 0L,
) {
    fun maskedKey(): String {
        val clean = apiKey.trim()
        if (clean.length <= 10) return "••••••"
        return "${clean.take(6)}••••${clean.takeLast(4)}"
    }
}

enum class ThinkingLevel(val apiValue: String?, val label: String) {
    AUTO(null, "Auto"),
    MINIMAL("MINIMAL", "Minimal"),
    LOW("LOW", "Low"),
    MEDIUM("MEDIUM", "Medium"),
    HIGH("HIGH", "High"),
    XHIGH("XHIGH", "XHigh"),
    ;

    companion object {
        fun fromName(raw: String?): ThinkingLevel =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

enum class AiPrivacyMode(val key: String, val label: String, val shortLabel: String, val summary: String) {
    ON_DEVICE_ONLY(
        key = "ON_DEVICE_ONLY",
        label = "On-device only",
        shortLabel = "On-device",
        summary = "Never sends assistant questions or personal items to your Gemini API key",
    ),
    PRIVATE_HYBRID(
        key = "PRIVATE_HYBRID",
        label = "Private hybrid",
        shortLabel = "Private",
        summary = "Calendar, notifications & contacts stay strictly on-device; API key only sees minimal matched items",
    ),
    CLOUD_SCOPED(
        key = "CLOUD_SCOPED",
        label = "Scoped cloud",
        shortLabel = "Scoped",
        summary = "Uses your Gemini API key with strict per-source filters and minimal matched snippets only",
    ),
    ;

    companion object {
        fun fromKey(raw: String?): AiPrivacyMode =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: PRIVATE_HYBRID
    }
}

data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val tier: String,
    val group: String,
    val supportsThinking: Boolean = true,
    val supportsMinimal: Boolean = false,
    val supportsXHigh: Boolean = false,
    val defaultThinking: ThinkingLevel = ThinkingLevel.MEDIUM,
)

/**
 * Encrypts Gemini API keys at rest inside System Intelligence using an Android Keystore AES-256-GCM key.
 * Companion apps (like My Collection) never read raw keys — they request cloud inference through
 * System Intelligence's Zero-Trust ContentProvider broker.
 */
class EncryptedGeminiKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun loadKeys(): List<GeminiApiKeyEntry> {
        val raw = prefs.getString(KEY_BLOB, null) ?: return emptyList()
        return runCatching {
            val plaintext = decrypt(raw)
            json.decodeFromString<List<GeminiApiKeyEntry>>(plaintext)
        }.getOrDefault(emptyList())
    }

    fun saveKeys(keys: List<GeminiApiKeyEntry>) {
        val plaintext = json.encodeToString(keys)
        val encrypted = encrypt(plaintext)
        prefs.edit().putString(KEY_BLOB, encrypted).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plainBytes = cipher.doFinal(ciphertext)
        return String(plainBytes, Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "si_gemini_keys_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "si_secure_api_vault"
        private const val KEY_BLOB = "encrypted_gemini_keys_v1"
    }
}

/**
 * Centralized Cloud Gemini API client & broker living inside System Intelligence.
 */
class CloudGeminiBroker(private val context: Context) {

    private val keyStore = EncryptedGeminiKeyStore(context)
    private val prefs = IndexPreferences(context)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun hasEnabledKeys(): Boolean = keyStore.loadKeys().any { it.enabled && it.apiKey.isNotBlank() }

    fun activeKeyCount(): Int = keyStore.loadKeys().count { it.enabled && it.apiKey.isNotBlank() }

    suspend fun fetchAvailableModels(): Result<List<String>> = withContext(Dispatchers.IO) {
        val activeKey = keyStore.loadKeys().firstOrNull { it.enabled && it.apiKey.isNotBlank() }?.apiKey?.trim()
            ?: return@withContext Result.failure(IllegalStateException("Add a Gemini API key first"))
        runCatching {
            val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("x-goog-api-key", activeKey)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val modelsArray = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray
                ?: return@runCatching emptyList()
            modelsArray.mapNotNull { el ->
                val obj = el.jsonObject
                val methods = obj["supportedGenerationMethods"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .orEmpty()
                if ("generateContent" !in methods) return@mapNotNull null
                val rawName = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                rawName.removePrefix("models/").takeIf {
                    it.isNotBlank() &&
                        (it.startsWith("gemini-") || it.startsWith("gemma-")) &&
                        !it.contains("embedding") &&
                        !it.contains("aqa") &&
                        !it.contains("tts")
                }
            }.distinct().sortedDescending()
        }
    }

    suspend fun testApiKey(apiKey: String, model: String = prefs.geminiModel): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanKey = apiKey.trim()
                val cleanModel = model.trim()
                val testThinking = if (supportsMinimalThinking(cleanModel)) {
                    ThinkingLevel.MINIMAL
                } else {
                    ThinkingLevel.LOW
                }
                val payload = buildJsonObject {
                    put(
                        "contents",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put(
                                        "parts",
                                        buildJsonArray {
                                            add(buildJsonObject { put("text", "Reply with OK.") })
                                        },
                                    )
                                },
                            )
                        },
                    )
                    put(
                        "generationConfig",
                        buildGenerationConfig(
                            model = cleanModel,
                            thinking = testThinking,
                            temperature = 0.0,
                            maxOutputTokens = 1024,
                        ),
                    )
                }
                val text = executeRawRequest(cleanKey, cleanModel, payload.toString())
                text.ifBlank { "Connected" }
            }
        }

    /**
     * Executes a cloud Gemini prompt (with optional image or audio URI granted by an approved companion app)
     * using System Intelligence's encrypted key vault, active model, and per-model thinking level.
     */
    suspend fun generateContent(
        prompt: String,
        temperature: Double = 0.25,
        responseMimeType: String? = null,
        maxOutputTokens: Int? = null,
        mediaUri: String? = null,
        mediaKind: String? = null, // "image" | "audio"
        audioMimeType: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val parts = mutableListOf<JsonObject>()

        if (!mediaUri.isNullOrBlank()) {
            when (mediaKind?.lowercase()) {
                "image" -> loadResizedImageBase64(mediaUri)?.let { b64 ->
                    parts.add(
                        buildJsonObject {
                            put(
                                "inline_data",
                                buildJsonObject {
                                    put("mime_type", "image/jpeg")
                                    put("data", b64)
                                },
                            )
                        },
                    )
                }
                "audio" -> loadAudioBase64(mediaUri, audioMimeType)?.let { (mime, b64) ->
                    parts.add(
                        buildJsonObject {
                            put(
                                "inline_data",
                                buildJsonObject {
                                    put("mime_type", mime)
                                    put("data", b64)
                                },
                            )
                        },
                    )
                }
            }
        }

        parts.add(buildJsonObject { put("text", prompt) })

        val model = prefs.geminiModel
        val thinking = prefs.getThinkingLevel(model)
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(buildJsonObject { put("parts", JsonArray(parts)) })
                },
            )
            put(
                "generationConfig",
                buildGenerationConfig(
                    model = model,
                    thinking = thinking,
                    temperature = temperature,
                    responseMimeType = responseMimeType,
                    maxOutputTokens = maxOutputTokens,
                ),
            )
        }

        executeWithKeyRotation(payload.toString())
    }

    private fun buildGenerationConfig(
        model: String,
        thinking: ThinkingLevel,
        temperature: Double,
        responseMimeType: String? = null,
        maxOutputTokens: Int? = null,
    ): JsonObject = buildJsonObject {
        put("temperature", temperature)
        if (!responseMimeType.isNullOrBlank()) put("responseMimeType", responseMimeType)
        val thinkingCapable = supportsThinkingConfig(model)
        if (maxOutputTokens != null && maxOutputTokens > 0) {
            // maxOutputTokens counts BOTH internal thinking tokens and visible output on Gemini 3/4.
            // A small cap (e.g. 16 or 280) gets completely consumed by reasoning, leaving empty output.
            val effectiveMax = if (thinkingCapable) maxOutputTokens.coerceAtLeast(2048) else maxOutputTokens
            put("maxOutputTokens", effectiveMax)
        }
        val effectiveThinking = sanitizeThinkingLevel(model, thinking)
        val apiThinking = effectiveThinking.apiValue
        if (apiThinking != null && thinkingCapable) {
            put("thinkingConfig", buildJsonObject { put("thinkingLevel", apiThinking) })
        }
    }

    private fun supportsThinkingConfig(model: String): Boolean {
        val m = model.lowercase()
        if (m.startsWith("gemma-")) return false
        if (m.startsWith("gemini-1.") || m.startsWith("gemini-2.")) return false
        return MODEL_CATALOG.firstOrNull { it.id.equals(model, ignoreCase = true) }?.supportsThinking ?: true
    }

    private fun supportsMinimalThinking(model: String): Boolean {
        val opt = MODEL_CATALOG.firstOrNull { it.id.equals(model, ignoreCase = true) }
        if (opt != null) return opt.supportsMinimal
        val m = model.lowercase()
        return m.contains("flash-lite") || m.contains("3.6-flash") || m.contains("3-flash")
    }

    private fun supportsXHighThinking(model: String): Boolean {
        val opt = MODEL_CATALOG.firstOrNull { it.id.equals(model, ignoreCase = true) }
        if (opt != null) return opt.supportsXHigh
        val m = model.lowercase()
        return m.contains("helium") || m.contains("neon") || m.contains("hydrogen")
    }

    private fun sanitizeThinkingLevel(model: String, requested: ThinkingLevel): ThinkingLevel = when (requested) {
        ThinkingLevel.MINIMAL -> if (supportsMinimalThinking(model)) ThinkingLevel.MINIMAL else ThinkingLevel.LOW
        ThinkingLevel.XHIGH -> if (supportsXHighThinking(model)) ThinkingLevel.XHIGH else ThinkingLevel.HIGH
        else -> requested
    }

    private fun executeWithKeyRotation(requestBody: String): Result<String> {
        val allKeys = keyStore.loadKeys().toMutableList()
        val enabledIndices = allKeys.indices.filter { allKeys[it].enabled && allKeys[it].apiKey.isNotBlank() }
        if (enabledIndices.isEmpty()) {
            return Result.failure(IllegalStateException("No Gemini API key configured. Add one in System Intelligence → Settings."))
        }

        val model = prefs.geminiModel
        val startOffset = prefs.activeKeyCursor % enabledIndices.size
        var lastError: Throwable = IllegalStateException("Gemini request failed")

        for (step in enabledIndices.indices) {
            val listIdx = enabledIndices[(startOffset + step) % enabledIndices.size]
            val entry = allKeys[listIdx]
            try {
                val output = executeRawRequest(entry.apiKey.trim(), model, requestBody)
                allKeys[listIdx] = entry.copy(lastError = "", lastUsedMs = System.currentTimeMillis())
                keyStore.saveKeys(allKeys)
                prefs.activeKeyCursor = (startOffset + step + 1) % enabledIndices.size
                return Result.success(output)
            } catch (t: Throwable) {
                lastError = t
                allKeys[listIdx] = entry.copy(
                    lastError = (t.message ?: "Request failed").take(140),
                    lastUsedMs = System.currentTimeMillis(),
                )
                keyStore.saveKeys(allKeys)
            }
        }
        return Result.failure(lastError)
    }

    private fun executeRawRequest(apiKey: String, model: String, requestBody: String): String {
        val safeModel = URLEncoder.encode(model, "UTF-8")
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 45_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        conn.outputStream.use { it.write(requestBody.toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val apiMsg = runCatching {
                json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            throw IllegalStateException(apiMsg ?: "Gemini HTTP $code")
        }

        val root = json.parseToJsonElement(body).jsonObject
        val candidates = root["candidates"]?.jsonArray
        val firstCandidate = candidates?.firstOrNull()?.jsonObject
        val firstParts = firstCandidate?.get("content")?.jsonObject?.get("parts")?.jsonArray
        val answerText = firstParts
            ?.filter { it.jsonObject["thought"]?.jsonPrimitive?.booleanOrNull != true }
            ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
            ?.joinToString("\n")
            .orEmpty()
        val combinedText = answerText.ifBlank {
            firstParts?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }?.joinToString("\n").orEmpty()
        }
        if (combinedText.isBlank()) {
            val finishReason = firstCandidate?.get("finishReason")?.jsonPrimitive?.contentOrNull
            val blockReason = root["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.contentOrNull
            val reason = listOfNotNull(finishReason, blockReason).joinToString(" / ")
            throw IllegalStateException(
                if (reason.isNotBlank()) "Gemini returned no text ($reason)" else "Gemini returned an empty response",
            )
        }
        return combinedText
    }

    private fun loadResizedImageBase64(uriStr: String): String? = runCatching {
        val uri = Uri.parse(uriStr)
        val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            ?: return@runCatching null
        val maxSide = 1280
        val scaled = if (bitmap.width > maxSide || bitmap.height > maxSide) {
            val ratio = minOf(maxSide.toFloat() / bitmap.width, maxSide.toFloat() / bitmap.height)
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun loadAudioBase64(uriStr: String, mimeHint: String?): Pair<String, String>? = runCatching {
        val uri = Uri.parse(uriStr)
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return@runCatching null
        if (bytes.size > 12 * 1024 * 1024) return@runCatching null
        val mime = mimeHint?.takeIf { it.isNotBlank() } ?: context.contentResolver.getType(uri) ?: "audio/mp4"
        mime to Base64.encodeToString(bytes, Base64.NO_WRAP)
    }.getOrNull()

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-helium"

        val MODEL_CATALOG = listOf(
            GeminiModelOption("gemini-helium", "Gemini Helium", "Fast", "Gemini 4", supportsThinking = true, supportsMinimal = false, supportsXHigh = true, defaultThinking = ThinkingLevel.HIGH),
            GeminiModelOption("gemini-4-neon", "Gemini 4 Neon", "Balanced", "Gemini 4", supportsThinking = true, supportsMinimal = false, supportsXHigh = true, defaultThinking = ThinkingLevel.HIGH),
            GeminiModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen", "Fast", "Gemini 4", supportsThinking = true, supportsMinimal = false, supportsXHigh = true, defaultThinking = ThinkingLevel.HIGH),
            GeminiModelOption("gemini-4-carbon", "Gemini 4 Carbon", "Deep", "Gemini 4", supportsThinking = true, supportsMinimal = false, supportsXHigh = false, defaultThinking = ThinkingLevel.MEDIUM),
            GeminiModelOption("gemini-4-argon", "Gemini 4 Argon", "Efficient", "Gemini 4", supportsThinking = true, supportsMinimal = false, supportsXHigh = false, defaultThinking = ThinkingLevel.MEDIUM),
            GeminiModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", "Light", "Gemini 3", supportsThinking = true, supportsMinimal = false, supportsXHigh = false, defaultThinking = ThinkingLevel.MEDIUM),
            GeminiModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "Lite", "Gemini 3", supportsThinking = true, supportsMinimal = true, supportsXHigh = false, defaultThinking = ThinkingLevel.MINIMAL),
            GeminiModelOption("gemma-4-31b-it", "Gemma 4 31B", "Open", "Open", supportsThinking = false, supportsMinimal = false, supportsXHigh = false, defaultThinking = ThinkingLevel.AUTO),
        )

        val PRESET_MODELS: List<String> = MODEL_CATALOG.map { it.id }

        fun displayNameFor(modelId: String): String =
            MODEL_CATALOG.firstOrNull { it.id == modelId }?.displayName ?: modelId
    }
}
