package com.nessuno6.systemintelligence.indexer

import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Generates concise 1-sentence descriptions for indexed files and photos.
 * Uses on-device Gemini Nano (via AICore ML Kit GenAI Prompt API) when content text is available,
 * with a fast, informative deterministic fallback so every file always has a useful description.
 */
object FileDescriptionEngine {

    private val model by lazy { Generation.getClient() }

    /**
     * Instant zero-latency description generated from file metadata, folder, and extracted text/OCR.
     */
    fun buildInstantDescription(item: IndexedItem): String {
        val folder = item.path.substringBeforeLast('/', "").trim('/').ifBlank { "Device" }
        val ext = item.title.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val snippet = item.bodyText
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(110)

        return when (item.type) {
            IndexedType.PHOTO -> {
                val people = item.tags.substringAfter(" | people:", "").trim()
                buildString {
                    append("Photo")
                    if (item.subtitle.isNotBlank()) append(" (${item.subtitle})")
                    if (people.isNotBlank()) append(" featuring $people")
                    if (snippet.isNotBlank()) append(" — text: \"$snippet\"")
                }
            }
            IndexedType.VIDEO -> {
                "Video in $folder${if (item.subtitle.isNotBlank()) " (${item.subtitle})" else ""}"
            }
            IndexedType.FILE -> {
                val kind = when (ext) {
                    "pdf" -> "PDF document"
                    "doc", "docx", "odt" -> "Word document"
                    "xls", "xlsx", "csv" -> "Spreadsheet"
                    "ppt", "pptx" -> "Presentation"
                    "md", "markdown" -> "Markdown note"
                    "txt", "log" -> "Text file"
                    "kt", "java", "py", "js", "ts", "c", "cpp", "rs" -> "${ext.uppercase(Locale.ROOT)} source file"
                    "json", "xml", "yaml", "yml", "toml" -> "Config/data file (${ext.uppercase(Locale.ROOT)})"
                    "zip", "tar", "gz", "7z", "rar" -> "Compressed archive"
                    "apk" -> "Android app package"
                    "mp3", "wav", "flac", "m4a", "ogg" -> "Audio file"
                    else -> if (ext.isNotBlank()) "${ext.uppercase(Locale.ROOT)} file" else "File"
                }
                val sizeStr = if (item.sizeBytes > 0L) FileDocumentIndexer.formatSize(item.sizeBytes) else ""
                buildString {
                    append("$kind in $folder")
                    if (sizeStr.isNotBlank()) append(" ($sizeStr)")
                    if (snippet.isNotBlank() && !snippet.startsWith("PDF document", ignoreCase = true)) {
                        append(": $snippet")
                    } else if (snippet.startsWith("PDF document", ignoreCase = true)) {
                        append(" — ${snippet.removePrefix("PDF document ").trim()}")
                    }
                }
            }
            IndexedType.APP -> "Installed Android app (${item.subtitle})"
            IndexedType.CONTACT -> "Contact${if (item.subtitle.isNotBlank()) " • ${item.subtitle}" else ""}"
            IndexedType.CALENDAR -> "Calendar event • ${item.subtitle}"
            IndexedType.NOTIFICATION -> "Notification from ${item.subtitle}${if (snippet.isNotBlank()) ": $snippet" else ""}"
        }.take(200)
    }

    /**
     * Generates a polished 1-sentence AI description using on-device Gemini Nano when available,
     * falling back to [buildInstantDescription] if Gemini Nano is unavailable or the item lacks text.
     */
    suspend fun generateDescription(item: IndexedItem, preferAi: Boolean = true): String {
        val fallback = buildInstantDescription(item)
        if (!preferAi || item.bodyText.trim().length < 24) return fallback

        return try {
            val prompt = buildString {
                appendLine("Write ONE concise, factual sentence (max 18 words) describing this file for a file manager.")
                appendLine("Do not use quotes, markdown, or prefixes like 'This file is'.")
                appendLine("Filename: ${item.title}")
                if (item.path.isNotBlank()) appendLine("Path: ${item.path}")
                if (item.mimeType.isNotBlank()) appendLine("Type: ${item.mimeType}")
                appendLine("Excerpt: ${item.bodyText.replace(Regex("\\s+"), " ").trim().take(600)}")
            }
            val raw = model.generateContent(
                generateContentRequest(TextPart(prompt)) {
                    temperature = 0.1f
                    topK = 10
                    candidateCount = 1
                    maxOutputTokens = 40
                },
            ).candidates.firstOrNull()?.text?.trim().orEmpty()

            raw.lineSequence().firstOrNull()?.trim()?.take(180)?.takeIf { it.length >= 10 } ?: fallback
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            fallback
        }
    }
}
