package com.nessuno6.systemintelligence.npu

import android.content.Context
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.ProposalStatus
import com.nessuno6.systemintelligence.data.ProposedAction
import com.nessuno6.systemintelligence.data.ProposedActionKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
private data class RawProposalList(
    val proposals: List<RawProposal> = emptyList(),
)

@Serializable
private data class RawProposal(
    val kind: String = "REMINDER",
    val title: String = "",
    val notes: String = "",
    val dateTime: String = "",
    val location: String = "",
)

/**
 * Extracts actionable Calendar events and Reminders from indexed device items.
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
        val today = SimpleDateFormat("yyyy-MM-dd (EEEE)", Locale.US).format(Date())

        val systemInstruction = """
            Extract actionable Calendar events, Reminders, and Samsung Notes Lists (shopping lists, grocery lists, ingredients, packing lists, or to-do checklists). Return ONLY valid JSON.
            Schema: {"proposals":[{"kind":"CALENDAR"|"REMINDER"|"NOTES_LIST","title":"...","notes":"...","dateTime":"YYYY-MM-DD HH:mm","location":"..."}]}
            For NOTES_LIST, put the clean list title in "title" and one clean item per line in "notes" (strip chat timestamps and UI noise).
            Example input: "Da comprare: 3 confezioni tagliatelle, 1 pancetta, 6 salsicce. Dentist tomorrow 14:30 at Via Roma 5."
            Example output: {"proposals":[{"kind":"NOTES_LIST","title":"Grocery Shopping List","notes":"3 confezioni tagliatelle\n1 pancetta\n6 salsicce","dateTime":"","location":""},{"kind":"CALENDAR","title":"Dentist","notes":"","dateTime":"2026-12-23 14:30","location":"Via Roma 5"}]}
            Skip events already in <calendar>. If nothing is actionable, return {"proposals":[]}.
        """.trimIndent()

        val prompt = buildString {
            appendLine("Today: $today")
            if (existingCalendarContext.isNotBlank()) {
                appendLine("<calendar>")
                appendLine(existingCalendarContext.take(600))
                appendLine("</calendar>")
            }
            appendLine("<content>")
            appendLine(text.take(1800))
            appendLine("</content>")
        }

        val (reply, resolvedModel) = runInference(context, systemInstruction, prompt, mode).getOrElse {
            return Result.failure(it)
        }

        val parsed = parseProposals(reply)
        val db = IndexDatabase.getInstance(context)
        var inserted = 0
        for (raw in parsed) {
            val cleanTitle = raw.title.trim()
            if (cleanTitle.length < 3) continue
            if (db.hasProposalForSourceAndTitle(sourceItemId, cleanTitle)) continue
            val startMs = parseDateTimeMs(raw.dateTime)
            val endMs = if (startMs > 0L) startMs + 60L * 60L * 1000L else 0L
            db.insertProposedAction(
                ProposedAction(
                    kind = ProposedActionKind.fromKey(raw.kind),
                    title = cleanTitle,
                    notes = raw.notes.trim(),
                    dateTimeLabel = raw.dateTime.trim(),
                    startEpochMs = startMs,
                    endEpochMs = endMs,
                    location = raw.location.trim(),
                    sourceItemId = sourceItemId,
                    sourceTitle = sourceTitle.ifBlank { "Indexed item" },
                    modelName = resolvedModel,
                    status = ProposalStatus.PENDING,
                ),
            )
            inserted++
        }
        return Result.success(inserted)
    }

    suspend fun runInference(
        context: Context,
        systemInstruction: String,
        prompt: String,
        mode: ExecutionMode,
    ): Result<Pair<String, String>> {
        val overnightSpec = LocalLlmManager.activeDownloadedSpec(context)
        return when (mode) {
            ExecutionMode.ON_DEMAND -> {
                if (overnightSpec != null) {
                    val qwen = LocalLlmManager.runPrompt(context, systemInstruction, prompt)
                    if (qwen.isSuccess) {
                        return Result.success(qwen.getOrThrow() to overnightSpec.name)
                    }
                }
                val aiCore = AiCorePromptEngine.generate(systemInstruction, prompt, maxOutputTokens = 512)
                if (aiCore.isSuccess) {
                    Result.success(aiCore.getOrThrow() to "Gemini Nano (AICore)")
                } else {
                    Result.failure(
                        aiCore.exceptionOrNull()
                            ?: IllegalStateException("Download Qwen 3.5 4B or enable AICore in Settings"),
                    )
                }
            }
            ExecutionMode.OVERNIGHT -> {
                if (overnightSpec != null) {
                    val qwen = LocalLlmManager.runPrompt(context, systemInstruction, prompt)
                    if (qwen.isSuccess) {
                        return Result.success(qwen.getOrThrow() to overnightSpec.name)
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

    private fun parseProposals(rawReply: String): List<RawProposal> {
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

    private fun parseDateTimeMs(raw: String): Long {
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
