package com.nessuno6.systemintelligence.indexer

import android.content.ContentUris
import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.zip.ZipInputStream

class FileDocumentIndexer(
    private val context: Context,
    private val db: IndexDatabase,
) {
    fun indexAll(
        shouldContinue: () -> Boolean,
        onProgress: (String) -> Unit,
    ): Int {
        val existingMod = db.getModifiedMap(IndexedType.FILE)
        val seenIds = HashSet<String>(existingMod.size + 64)
        val contentUri = MediaStore.Files.getContentUri("external")

        val projection = buildList {
            add(MediaStore.Files.FileColumns._ID)
            add(MediaStore.Files.FileColumns.DISPLAY_NAME)
            add(MediaStore.Files.FileColumns.MIME_TYPE)
            add(MediaStore.Files.FileColumns.SIZE)
            add(MediaStore.Files.FileColumns.DATE_MODIFIED)
            add(MediaStore.Files.FileColumns.MEDIA_TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Files.FileColumns.RELATIVE_PATH)
            }
        }.toTypedArray()

        // Exclude images & videos (handled by PhotoVideoIndexer) and zero-byte placeholders
        val selection =
            "${MediaStore.Files.FileColumns.SIZE} > 0 AND " +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE} AND " +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}"

        var scanned = 0
        runCatching {
            context.contentResolver.query(
                contentUri,
                projection,
                selection,
                null,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val modCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                } else {
                    -1
                }

                while (c.moveToNext() && shouldContinue()) {
                    val fileId = c.getLong(idCol)
                    val itemId = "file:$fileId"
                    seenIds += itemId
                    val modSec = c.getLong(modCol)
                    if (existingMod[itemId] == modSec) continue

                    val name = c.getString(nameCol).orEmpty().trim()
                    if (name.isEmpty()) continue
                    val mime = c.getString(mimeCol) ?: "*/*"
                    val size = c.getLong(sizeCol)
                    val relPath = if (relCol >= 0) c.getString(relCol).orEmpty() else ""
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val uri = ContentUris.withAppendedId(contentUri, fileId)

                    val extracted = extractContentSnippet(uri, ext, mime, size)
                    val subtitle = buildString {
                        if (relPath.isNotBlank()) append(relPath.trimEnd('/')).append(" • ")
                        append(formatSize(size))
                        if (ext.isNotBlank()) append(" • ").append(ext.uppercase(Locale.ROOT))
                    }

                    val tags = listOf("file", ext, mime, relPath.replace('/', ' '))
                        .filter { it.isNotBlank() }
                        .joinToString(" ")

                    val draft = IndexedItem(
                        id = itemId,
                        type = IndexedType.FILE,
                        title = name,
                        subtitle = subtitle,
                        bodyText = extracted,
                        tags = tags,
                        uri = uri.toString(),
                        mimeType = mime,
                        path = relPath + name,
                        sizeBytes = size,
                        timestampMs = modSec * 1000L,
                        modifiedMs = modSec,
                    )
                    db.upsertItem(draft.copy(shortDescription = FileDescriptionEngine.buildInstantDescription(draft)))
                    scanned++
                    if (scanned % 40 == 0) onProgress("Indexed $scanned files & docs...")
                }
            }
        }

        if (shouldContinue() && (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager() || seenIds.isNotEmpty())) {
            db.pruneMissingIds(IndexedType.FILE, seenIds)
        }
        return scanned
    }

    private fun extractContentSnippet(uri: Uri, ext: String, mime: String, sizeBytes: Long): String {
        if (sizeBytes > 20L * 1024L * 1024L) return ""
        return when {
            ext in TEXT_EXTENSIONS || mime.startsWith("text/") -> readPlainText(uri)
            ext in OFFICE_XML_EXTENSIONS -> readOfficeXmlText(uri)
            ext == "pdf" || mime == "application/pdf" -> readPdfMetadata(uri)
            else -> ""
        }
    }

    private fun readPlainText(uri: Uri): String = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BufferedReader(InputStreamReader(stream)).use { reader ->
                val buf = CharArray(MAX_TEXT_CHARS)
                val read = reader.read(buf)
                if (read > 0) String(buf, 0, read).trim() else ""
            }
        }.orEmpty()
    }.getOrDefault("")

    private fun readOfficeXmlText(uri: Uri): String = runCatching {
        val sb = StringBuilder()
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw).use { zip ->
                var entry = zip.nextEntry
                while (entry != null && sb.length < MAX_TEXT_CHARS) {
                    val n = entry.name
                    if (!entry.isDirectory && n.endsWith(".xml") &&
                        (n.contains("document") || n.contains("slide") || n.contains("sharedStrings") || n.contains("sheet"))
                    ) {
                        val xml = zip.readBytes().toString(Charsets.UTF_8)
                        val stripped = XML_TAG_REGEX.replace(xml, " ").replace(WHITESPACE_REGEX, " ").trim()
                        if (stripped.isNotEmpty()) {
                            sb.append(stripped.take(MAX_TEXT_CHARS - sb.length)).append(' ')
                        }
                    }
                    entry = zip.nextEntry
                }
            }
        }
        sb.toString().trim()
    }.getOrDefault("")

    private fun readPdfMetadata(uri: Uri): String = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                "PDF document (${renderer.pageCount} pages)"
            }
        }.orEmpty()
    }.getOrDefault("")

    companion object {
        private const val MAX_TEXT_CHARS = 4096
        private val XML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "csv", "json", "xml", "yaml", "yml",
            "kt", "java", "py", "js", "ts", "html", "css", "sh", "log", "ini", "toml",
        )
        private val OFFICE_XML_EXTENSIONS = setOf("docx", "pptx", "xlsx", "odt")

        fun formatSize(bytes: Long): String = when {
            bytes >= 1_073_741_824 -> String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576 -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
            bytes >= 1_024 -> String.format(Locale.US, "%.0f KB", bytes / 1_024.0)
            else -> "$bytes B"
        }
    }
}
