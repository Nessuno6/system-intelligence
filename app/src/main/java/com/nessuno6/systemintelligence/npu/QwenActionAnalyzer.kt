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
 * Runs the active on-device Qwen 4B (LiteRT-LM) model over indexed items or external text
 * to propose Calendar entries and Reminders for user approval in the Proposals tab.
 */
object QwenActionAnalyzer {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun analyzeRecentItems(context: Context, maxItems: Int = 12): Result<Int> {
        val activeSpec = LocalLlmManager.activeDownloadedSpec(context)
            ?: return Result.failure(IllegalStateException("Download Qwen 3.5 4B in Settings first"))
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
        for (item in candidates) {
            val content = buildString {
                appendLine("Source: ${item.type.label} - ${item.title}")
                if (item.subtitle.isNotBlank()) appendLine("Info: ${item.subtitle}")
                if (item.shortDescription.isNotBlank()) appendLine("Summary: ${item.shortDescription}")
                if (item.bodyText.isNotBlank()) appendLine("Text: ${item.bodyText.take(1200)}")
            }
            val count = analyzeTextAndSave(
                context = context,
                text = content,
                sourceItemId = item.id,
                sourceTitle = item.title,
                existingCalendarContext = existingCalendar,
                modelName = activeSpec.name,
            ).getOrDefault(0)
            created += count
        }
        return Result.success(created)
    }

    suspend fun analyzeTextAndSave(
        context: Context,
        text: String,
        sourceItemId: String = "",
        sourceTitle: String = "",
        existingCalendarContext: String = "",
        modelName: String? = null,
    ): Result<Int> {
        val spec = LocalLlmManager.activeDownloadedSpec(context)
            ?: return Result.failure(IllegalStateException("Download Qwen 3.5 4B in Settings first"))
        val resolvedModel = modelName ?: spec.name
        val today = SimpleDateFormat("yyyy-MM-dd (EEEE)", Locale.US).format(Date())

        val systemInstruction = """
            You extract actionable Calendar events and Reminders from personal device notes, screenshots, and notifications.
            Reply ONLY with valid JSON in this exact format:
            {"proposals":[{"kind":"CALENDAR","title":"...","notes":"...","dateTime":"YYYY-MM-DD HH:mm","location":"..."}]}
            Use kind "CALENDAR" for dated appointments, meetings, flights, or events, and "REMINDER" for tasks, deadlines, bills, or follow-ups.
            If there are no real actionable dates or reminders, reply with {"proposals":[]}.
        """.trimIndent()

        val prompt = buildString {
            appendLine("Today is $today.")
            if (existingCalendarContext.isNotBlank()) {
                appendLine("Existing calendar events (skip duplicates):")
                appendLine(existingCalendarContext.take(800))
            }
            appendLine("Content to analyze:")
            appendLine(text.take(2000))
        }

        val reply = LocalLlmManager.runPrompt(context, systemInstruction, prompt).getOrElse {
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
