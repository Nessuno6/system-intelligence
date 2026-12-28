package com.nessuno6.systemintelligence.npu

import android.content.Context
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.ProposalStatus
import com.nessuno6.systemintelligence.data.ProposedAction
import com.nessuno6.systemintelligence.data.ProposedActionKind
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
internal data class RawProposalList(
    val proposals: List<RawProposal> = emptyList(),
)

@Serializable
internal data class RawProposal(
    val kind: String = "REMINDER",
    val title: String = "",
    val notes: String = "",
    val dateTime: String = "",
    val location: String = "",
)

/**
 * Extracts actionable Calendar events, Reminders, and Samsung Notes lists from indexed items.
 * Prefers the downloaded text LLM (Qwen 3.5 4B via LiteRT-LM) when available and RAM permits,
 * falling back cleanly to text-only AICore (Gemini Nano) otherwise.
 */
object QwenActionAnalyzer {

    enum class ExecutionMode {
        ON_DEMAND,
        OVERNIGHT,
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * System & OS packages whose notifications are ephemeral status/update/continuity alerts
     * rather than user-facing calendar events, tasks, or lists.
     */
    private val IGNORED_NOTIFICATION_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.providers.downloads",
        "com.samsung.android.mdecservice",
        "com.samsung.android.mdx",
        "com.samsung.android.lool",
        "com.samsung.android.fotaagent",
        "com.wssyncmldm",
        "com.sec.android.soagent",
        "com.samsung.android.app.omcagent",
        "com.google.android.gms",
    )

    private val NOISE_BATTERY_REGEX = Regex(
        "(?i)\\b(battery\\s+(power|low|level|is\\s+low)|power\\s+saving|charge\\s+to\\s+keep\\s+from\\s+turning\\s+off|call\\s*&\\s*text\\s+on\\s+other\\s+devices|fully\\s+charged|fast\\s+charging|cable\\s+charging|wireless\\s+charging)\\b",
    )

    private val NOISE_APP_UPDATE_REGEX = Regex(
        "(?i)(\\b\\d+\\.\\d+(?:\\.\\d+)?\\s+is\\s+out\\b|\\bupdate\\s+available\\b|\\bnew\\s+version\\s+available\\b|see\\s+what'?s\\s+new\\s+and\\s+install|\\bready\\s+to\\s+install\\b|\\bsoftware\\s+update\\b|\\bapp\\s+updated\\b)",
    )

    private val NOISE_CLOUD_PLATFORM_REGEX = Regex(
        "(?i)(google\\s+cloud\\s+budget\\s+alert|budget\\s+reached\\s+for\\s+period|google\\s+cloud\\s+billing|cancel\\s+permanent\\s+deletion|resources\\s+pending\\s+deletion|was\\s+shut\\s+down\\s+on\\s+\\d{4}-\\d{2}-\\d{2}|recover\\s+google\\s+cloud\\s+project|platform\\s+notifications)",
    )

    private val NOISE_SUBSCRIPTION_NAG_REGEX = Regex(
        "(?i)(resubscribe\\s+to\\s+keep|subscription\\s+will\\s+be\\s+cancel(?:led|ed)|renew\\s+your\\s+subscription|keep\\s+using\\s+your\\s+\\w+\\s+subscription|your\\s+free\\s+trial\\s+ends)",
    )

    private val NOISE_OTP_REGEX = Regex(
        "(?i)\\b(verification\\s+code|one[- ]time\\s+password|otp\\b|2fa\\s+code|security\\s+code\\s+is|sign[- ]in\\s+code|login\\s+code)\\b",
    )

    internal fun buildActionSystemInstruction(): String = """
        You are a strict, high-precision personal action extractor. Return ONLY valid JSON:
        {"proposals":[{"kind":"CALENDAR"|"REMINDER"|"NOTES_LIST","title":"...","notes":"...","dateTime":"YYYY-MM-DD HH:mm","location":"..."}]}

        DEFAULT TO {"proposals":[]}. Most notifications, emails, screenshots, and files are NOT actionable. Only extract an item when a real person would genuinely want it saved to Calendar, Reminders, or Samsung Notes.

        ONLY EXTRACT:
        - CALENDAR: Confirmed real-world scheduled events with a concrete date/time (flights, train/bus tickets, hotels, restaurant or medical bookings, personal appointments, meetings, concerts, tickets). Put location and key booking details in "notes".
        - REMINDER: ONLY an explicit personal to-do or human request with real-world consequence (e.g. a person asking you to call/send/bring something, picking up a package or prescription, renewing an ID/passport, paying a personal bill/rent/tax with a due date). Never create reminders from automated software/system/service alerts.
        - NOTES_LIST: An explicit multi-item shopping list, grocery list, recipe ingredients, packing list, or personal checklist (at least 2 items). Put a clean title in "title" and one clean item per line in "notes" (strip chat timestamps and UI noise).

        NEVER EXTRACT (always return {"proposals":[]}):
        - Device, OS, or battery alerts (low battery, charge phone/tablet, power saving, Call & text on other devices, storage, sync, backup, Wi-Fi/Bluetooth).
        - App/software updates, new releases, or changelogs ("0.1.4 is out", "Update available", "Install now").
        - Developer, cloud, CI/CD, or automated platform/billing alerts (Google Cloud/AWS/Firebase/GitHub project shutdown or deletion notices, budget/quota alerts, build alerts).
        - Marketing, promotions, newsletters, social alerts, or subscription/renewal nags ("Resubscribe to keep...", "Subscription will be cancelled", trial endings, discounts).
        - OTP/2FA/verification/login codes, generic delivery status pings, or ephemeral actions only relevant right now.
        - Events already present in <calendar>, or duplicate entries for the same item.

        Output at most 1 proposal per distinct event/task with a concise, clean title.

        Examples:
        Input: "Battery power low: 9%. 1 h left. Turn on Power saving."
        Output: {"proposals":[]}
        Input: "Call & text on other devices: Charge Francesco's S25 Ultra. Battery power 15%."
        Output: {"proposals":[]}
        Input: "Platform Notifications: Your project 'demo' was shut down. Cancel permanent deletion by 2027-01-24."
        Output: {"proposals":[]}
        Input: "Lumora 0.1.4 is out. Open Settings > About Lumora to see what's new and install it."
        Output: {"proposals":[]}
        Input: "Resubscribe to keep using your YouTube subscription. Subscription will be cancelled on 28 Dec."
        Output: {"proposals":[]}
        Input: "Osteria del Borgo Reservation Confirmed. 2027-02-06 20:30, Via Po 42 Torino, 4 guests."
        Output: {"proposals":[{"kind":"CALENDAR","title":"Osteria del Borgo Reservation","notes":"4 guests","dateTime":"2027-02-06 20:30","location":"Via Po 42, Torino"}]}
        Input: "Da comprare: 3 tagliatelle, 1 pancetta, 6 salsicce. Remember to call Marco tomorrow 18:00."
        Output: {"proposals":[{"kind":"NOTES_LIST","title":"Grocery Shopping List","notes":"3 tagliatelle\n1 pancetta\n6 salsicce","dateTime":"","location":""},{"kind":"REMINDER","title":"Call Marco","notes":"","dateTime":"2026-12-27 18:00","location":""}]}
    """.trimIndent()

    internal fun buildActionUserPrompt(
        today: String,
        text: String,
        existingCalendarContext: String = "",
    ): String = buildString {
        appendLine("Today: $today")
        if (existingCalendarContext.isNotBlank()) {
            appendLine("<calendar>")
            appendLine(existingCalendarContext.take(500))
            appendLine("</calendar>")
        }
        appendLine("<content>")
        appendLine(text.take(1500))
        appendLine("</content>")
    }

    /**
     * Fast deterministic pre-filter to skip obvious OS/hardware/battery/update/platform noise
     * before spending on-device LLM inference cycles on them.
     */
    internal fun isNonActionableNoiseItem(item: IndexedItem): Boolean {
        val pkg = item.path.trim().lowercase(Locale.US)
        if (item.type == IndexedType.NOTIFICATION && pkg in IGNORED_NOTIFICATION_PACKAGES) {
            return true
        }
        val combined = listOf(item.title, item.subtitle, item.shortDescription, item.bodyText)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        return isNonActionableNoiseText(combined, isNotification = item.type == IndexedType.NOTIFICATION)
    }

    internal fun isNonActionableNoiseText(text: String, isNotification: Boolean = false): Boolean {
        if (text.isBlank()) return true
        if (NOISE_BATTERY_REGEX.containsMatchIn(text)) return true
        if (NOISE_APP_UPDATE_REGEX.containsMatchIn(text)) return true
        if (NOISE_CLOUD_PLATFORM_REGEX.containsMatchIn(text)) return true
        if (NOISE_SUBSCRIPTION_NAG_REGEX.containsMatchIn(text)) return true
        if (isNotification && NOISE_OTP_REGEX.containsMatchIn(text)) return true
        return false
    }

    /**
     * Post-parse safety net rejecting noisy or malformed proposals even if a fallback model
     * (e.g. Gemini Nano) slips past the negative instructions.
     */
    internal fun isNoisyOrInvalidProposal(raw: RawProposal): Boolean {
        val cleanTitle = raw.title.trim()
        if (cleanTitle.length < 3) return true
        val kind = ProposedActionKind.fromKey(raw.kind)
        val combined = "$cleanTitle\n${raw.notes}"
        if (NOISE_BATTERY_REGEX.containsMatchIn(combined)) return true
        if (NOISE_APP_UPDATE_REGEX.containsMatchIn(combined)) return true
        if (NOISE_CLOUD_PLATFORM_REGEX.containsMatchIn(combined)) return true
        if (NOISE_SUBSCRIPTION_NAG_REGEX.containsMatchIn(combined)) return true
        if (NOISE_OTP_REGEX.containsMatchIn(combined)) return true
        if (kind == ProposedActionKind.REMINDER &&
            Regex("(?i)^charge\\s+.+(phone|ultra|tab|watch|buds|device|battery)\\b").containsMatchIn(cleanTitle)
        ) {
            return true
        }
        if (kind == ProposedActionKind.NOTES_LIST) {
            val nonBlankLines = raw.notes.lineSequence().count { it.trim().isNotEmpty() }
            if (nonBlankLines < 2) return true
        }
        return false
    }

    suspend fun analyzeRecentItems(
        context: Context,
        maxItems: Int = 12,
        mode: ExecutionMode = ExecutionMode.ON_DEMAND,
    ): Result<Int> {
        val db = IndexDatabase.getInstance(context)
        val candidates = (
            db.queryRecent(IndexedType.NOTIFICATION, 15) +
                db.queryRecent(IndexedType.PHOTO, 15) +
                db.queryRecent(IndexedType.FILE, 10)
            )
            .filter { (it.bodyText.length + it.shortDescription.length) >= 24 }
            .filterNot { isNonActionableNoiseItem(it) }
            .sortedByDescending { it.timestampMs }
            .take(maxItems)

        if (candidates.isEmpty()) return Result.success(0)

        val existingCalendar = db.queryRecent(IndexedType.CALENDAR, 20)
            .joinToString("\n") { "- ${it.title} (${it.subtitle})" }

        var created = 0
        var lastError: Throwable? = null
        try {
            for (item in candidates) {
                val content = buildString {
                    appendLine("Source: ${item.type.label} - ${item.title}")
                    if (item.subtitle.isNotBlank()) appendLine("Info: ${item.subtitle}")
                    if (item.shortDescription.isNotBlank()) appendLine("Summary: ${item.shortDescription}")
                    if (item.bodyText.isNotBlank()) appendLine("Text: ${item.bodyText.take(1200)}")
                }
                val res = analyzeTextAndSave(
                    context = context,
                    text = content,
                    sourceItemId = item.id,
                    sourceTitle = item.title,
                    existingCalendarContext = existingCalendar,
                    mode = mode,
                )
                res.onSuccess { created += it }
                    .onFailure { lastError = it }
                if (res.isFailure && created == 0 && lastError?.message?.contains("unavailable", ignoreCase = true) == true) {
                    return Result.failure(lastError!!)
                }
            }
        } finally {
            if (mode == ExecutionMode.OVERNIGHT) {
                LocalLlmManager.unload()
            } else {
                LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = false)
            }
        }
        return if (created == 0 && lastError != null) {
            Result.failure(lastError!!)
        } else {
            Result.success(created)
        }
    }

    suspend fun analyzeTextAndSave(
        context: Context,
        text: String,
        sourceItemId: String = "",
        sourceTitle: String = "",
        existingCalendarContext: String = "",
        mode: ExecutionMode = ExecutionMode.ON_DEMAND,
    ): Result<Int> {
        if (isNonActionableNoiseText(text, isNotification = sourceItemId.startsWith("notif:"))) {
            return Result.success(0)
        }

        val today = SimpleDateFormat("yyyy-MM-dd (EEEE)", Locale.US).format(Date())
        val systemInstruction = buildActionSystemInstruction()
        val prompt = buildActionUserPrompt(
            today = today,
            text = text,
            existingCalendarContext = existingCalendarContext,
        )

        val (reply, resolvedModel) = runInference(context, systemInstruction, prompt, mode).getOrElse {
            return Result.failure(it)
        }

        val parsed = parseProposals(reply)
        val db = IndexDatabase.getInstance(context)
        val seenKeysInReply = HashSet<String>()
        var inserted = 0
        for (raw in parsed) {
            if (isNoisyOrInvalidProposal(raw)) continue
            val cleanTitle = raw.title.trim()
            val kind = ProposedActionKind.fromKey(raw.kind)
            val cleanDateTime = raw.dateTime.trim()
            val syncKey = IndexDatabase.computeProposalSyncKey(kind, cleanTitle, cleanDateTime)
            if (!seenKeysInReply.add(syncKey)) continue
            if (db.hasProposalForSourceAndTitle(sourceItemId, cleanTitle, kind = kind, dateTimeLabel = cleanDateTime)) {
                continue
            }
            val startMs = parseDateTimeMs(cleanDateTime)
            val endMs = if (startMs > 0L) startMs + 60L * 60L * 1000L else 0L
            val now = System.currentTimeMillis()
            db.insertProposedAction(
                ProposedAction(
                    kind = kind,
                    title = cleanTitle,
                    notes = raw.notes.trim(),
                    dateTimeLabel = cleanDateTime,
                    startEpochMs = startMs,
                    endEpochMs = endMs,
                    location = raw.location.trim(),
                    sourceItemId = sourceItemId,
                    sourceTitle = sourceTitle.ifBlank { "Indexed item" },
                    modelName = resolvedModel,
                    status = ProposalStatus.PENDING,
                    createdAtMs = now,
                    updatedAtMs = now,
                    syncKey = syncKey,
                ),
            )
            inserted++
        }
        if (inserted > 0) {
            IndexedFilesProvider.notifyProposalsChanged(context)
        }
        return Result.success(inserted)
    }

    suspend fun runInference(
        context: Context,
        systemInstruction: String,
        prompt: String,
        mode: ExecutionMode,
        imageJpegBytes: ByteArray? = null,
    ): Result<Pair<String, String>> {
        val overnightSpec = LocalLlmManager.activeDownloadedSpec(context)
        return when (mode) {
            ExecutionMode.ON_DEMAND -> {
                // Interactive on-demand calls prefer AICore Gemini Nano (NPU, ~0 app RAM, <1s)
                // first so we never allocate ~4 GB of unswappable GPU memory while the user is
                // actively using their phone. Fall back to LocalLlmManager only if AICore fails.
                val aiCore = AiCorePromptEngine.generate(systemInstruction, prompt, maxOutputTokens = 512)
                if (aiCore.isSuccess) {
                    return Result.success(aiCore.getOrThrow() to "Gemini Nano (AICore)")
                }
                if (overnightSpec != null) {
                    val local = LocalLlmManager.runPromptWithImage(
                        context = context,
                        systemInstruction = systemInstruction,
                        prompt = prompt,
                        imageJpegBytes = imageJpegBytes,
                        isOvernight = false,
                        maxOutputChars = 2_048,
                    )
                    if (local.isSuccess) {
                        return Result.success(local.getOrThrow() to overnightSpec.name)
                    }
                }
                Result.failure(
                    aiCore.exceptionOrNull()
                        ?: IllegalStateException("Download Qwen 3.5 4B or enable AICore in Settings"),
                )
            }
            ExecutionMode.OVERNIGHT -> {
                if (overnightSpec != null) {
                    val local = LocalLlmManager.runPromptWithImage(
                        context = context,
                        systemInstruction = systemInstruction,
                        prompt = prompt,
                        imageJpegBytes = imageJpegBytes,
                        isOvernight = true,
                        maxOutputChars = 4_096,
                    )
                    if (local.isSuccess) {
                        return Result.success(local.getOrThrow() to overnightSpec.name)
                    }
                }
                val aiCore = AiCorePromptEngine.generate(systemInstruction, prompt, maxOutputTokens = 512)
                if (aiCore.isSuccess) {
                    Result.success(aiCore.getOrThrow() to "Gemini Nano (AICore)")
                } else {
                    Result.failure(
                        IllegalStateException("Download Qwen 3.5 4B or enable AICore in Settings"),
                    )
                }
            }
        }
    }

    internal fun parseProposals(rawReply: String): List<RawProposal> {
        val cleaned = rawReply
            .replace(Regex("<think>[\\s\\S]*?</think>"), "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        val slice = cleaned.substring(start, end + 1)
        return runCatching {
            json.decodeFromString<RawProposalList>(slice).proposals
        }.getOrDefault(emptyList())
    }

    internal fun parseDateTimeMs(raw: String): Long {
        val s = raw.trim()
        if (s.isBlank()) return 0L
        val formats = listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd")
        for (fmt in formats) {
            val parsed = runCatching {
                SimpleDateFormat(fmt, Locale.US).parse(s)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }
}
