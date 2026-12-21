package com.nessuno6.systemintelligence.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCardGroup
import com.nessuno6.systemintelligence.oneui.OneUiDimens
import com.nessuno6.systemintelligence.oneui.OneUiListRow
import com.nessuno6.systemintelligence.oneui.OneUiSectionLabel
import com.nessuno6.systemintelligence.oneui.OneUiTextButton
import com.nessuno6.systemintelligence.oneui.RecoilKind
import com.nessuno6.systemintelligence.oneui.recoilClickable
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DeveloperOptionsDialog(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    onDismiss: () -> Unit,
) {
    val c = OneUi.colors
    val context = LocalContext.current
    val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
    val counts = state.stats.countsByType
    val snippet = remember {
        """
        <uses-permission android:name="${IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES}" />

        // Search unified index:
        val searchUri = Uri.parse("content://${IndexedFilesProvider.AUTHORITY}/search?q=passport&semantic=true")
        context.contentResolver.query(searchUri, null, null, null, null)

        // Request short file description (e.g. from Wayfinder):
        val descUri = Uri.parse("content://${IndexedFilesProvider.AUTHORITY}/describe")
            .buildUpon().appendQueryParameter("path", "/storage/emulated/0/Download/invoice.pdf").build()
        context.contentResolver.query(descUri, null, null, null, null)
        """.trimIndent()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.background)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Developer Options", style = OneUi.type.toolbarTitle, color = c.onSurface)
                    Text(
                        text = "${state.stats.totalItems} items • ${state.stats.embeddedItems} NPU vectors",
                        style = OneUi.type.listSecondary,
                        color = c.onSurfaceVariant,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainer)
                        .recoilClickable(RecoilKind.Button, CircleShape, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, "Close", tint = c.onSurface, modifier = Modifier.size(22.dp)) // ONEUI-FALLBACK
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = OneUiDimens.PageMargin,
                    end = OneUiDimens.PageMargin,
                    bottom = 24.dp,
                ),
            ) {
                item {
                    OneUiSectionLabel("INDEXING SOURCES (PER-SOURCE CONTROLS)")
                    OneUiCardGroup {
                        DevSourceRow(
                            title = "Photos & Videos",
                            subtitle = "${(counts[IndexedType.PHOTO] ?: 0) + (counts[IndexedType.VIDEO] ?: 0)} indexed • EXIF, OCR & MobileFaceNet",
                            checked = state.indexPhotosVideos,
                            running = state.progress.isRunning,
                            onToggle = { viewModel.setSourceEnabled("photos", it) },
                            onRunNow = { viewModel.triggerManualIndex("photos") },
                        )
                        DevSourceRow(
                            title = "Files & Documents",
                            subtitle = "${counts[IndexedType.FILE] ?: 0} indexed • PDFs, text, code, Office & AI summaries",
                            checked = state.indexFilesDocs,
                            running = state.progress.isRunning,
                            onToggle = { viewModel.setSourceEnabled("files", it) },
                            onRunNow = { viewModel.triggerManualIndex("files") },
                        )
                        DevSourceRow(
                            title = "Installed Apps",
                            subtitle = "${counts[IndexedType.APP] ?: 0} indexed",
                            checked = state.indexApps,
                            running = state.progress.isRunning,
                            onToggle = { viewModel.setSourceEnabled("apps", it) },
                            onRunNow = { viewModel.triggerManualIndex("apps") },
                        )
                        DevSourceRow(
                            title = "Contacts",
                            subtitle = "${counts[IndexedType.CONTACT] ?: 0} indexed • used for People linking",
                            checked = state.indexContacts,
                            running = state.progress.isRunning,
                            onToggle = { viewModel.setSourceEnabled("contacts", it) },
                            onRunNow = { viewModel.triggerManualIndex("contacts") },
                        )
                        DevSourceRow(
                            title = "24-Hour Notification History",
                            subtitle = "${counts[IndexedType.NOTIFICATION] ?: 0} active • auto-pruned after 24h",
                            checked = state.indexNotifications24h,
                            running = state.progress.isRunning,
                            onToggle = { viewModel.setSourceEnabled("notif24", it) },
                            onRunNow = { viewModel.triggerManualIndex("notifications") },
                        )
                        DevSourceRow(
                            title = "Calendar Events",
                            subtitle = "${counts[IndexedType.CALENDAR] ?: 0} indexed",
                            checked = state.indexCalendar,
                            running = state.progress.isRunning,
                            showDivider = false,
                            onToggle = { viewModel.setSourceEnabled("calendar", it) },
                            onRunNow = { viewModel.triggerManualIndex("calendar") },
                        )
                    }
                }

                item {
                    OneUiSectionLabel("AI PIPELINE & FACE CLUSTERING")
                    OneUiCardGroup {
                        DevToggleRow("On-device Photo OCR", "Extract text from screenshots & documents", state.enablePhotoOcr) {
                            viewModel.setSourceEnabled("ocr", it)
                        }
                        DevToggleRow("ArcFace R50 Face Recognition", "5-point aligned 512-dim InsightFace IResNet-50 (ONNX)", state.enableFaceDetection) {
                            viewModel.setSourceEnabled("faces", it)
                        }
                        DevToggleRow("Show single-day faces", "Include unnamed faces seen on only 1 calendar day", state.showSingleDayFaces) {
                            viewModel.setSourceEnabled("single_day_faces", it)
                        }
                        DevToggleRow(
                            title = "NPU Semantic Embeddings",
                            summary = "AICore EmbeddingGemma full 768-dim vectors",
                            checked = state.enableNpuEmbeddings,
                            showDivider = false,
                        ) {
                            viewModel.setSourceEnabled("npu", it)
                        }
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OneUiTextButton("Rebuild NPU Vectors") { viewModel.clearVectorsAndReindex() }
                            OneUiTextButton("Re-cluster Faces") { viewModel.resetAndReclusterFaces() }
                        }
                        OneUiListRow(
                            title = "Reset all contact links",
                            summary = "Clear all linked contacts, names, and relationships while keeping detected faces",
                            showDivider = false,
                            trailing = {
                                OneUiTextButton("Reset") {
                                    viewModel.resetAllContactLinks()
                                    Toast.makeText(context, "All contact links reset", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onClick = {
                                viewModel.resetAllContactLinks()
                                Toast.makeText(context, "All contact links reset", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                }

                item {
                    OneUiSectionLabel("HARDWARE & THROUGHPUT DIAGNOSTICS")
                    OneUiCardGroup {
                        val est = state.estimate
                        OneUiListRow(
                            title = state.npuInfo.vendor.displayName,
                            value = state.npuInfo.socName,
                            summary = "${state.npuInfo.detail}\n${state.embeddingStatus.statusLabel}",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.Memory), // ONEUI-FALLBACK
                            leadingCircleColor = c.accent,
                        )
                        OneUiListRow(
                            title = "Measured Speed & Estimates",
                            value = "Full index: ~${IndexEstimator.formatDuration(est.fullIndexTimeMs)} • Remaining: ~${IndexEstimator.formatDuration(est.remainingTimeMs)}",
                            summary = "${est.msPerPhoto.toInt()} ms/photo • ${est.msPerFile.toInt()} ms/file • ${est.msPerEmbedding.toInt()} ms/NPU vec\n" +
                                "${est.inventory.totalPhotos} photos • ${est.inventory.totalFiles} files • ${est.pendingEmbeddingsTotal} vectors pending",
                            showDivider = false,
                        )
                    }
                }

                if (state.recentRuns.isNotEmpty()) {
                    item {
                        OneUiSectionLabel("RECENT INDEXING RUNS")
                        OneUiCardGroup {
                            state.recentRuns.forEachIndexed { idx, run ->
                                OneUiListRow(
                                    title = "${run.trigger} • ${run.status}",
                                    value = "${run.itemsScanned} scanned • ${run.embeddingsGenerated} NPU vectors",
                                    summary = "${timeFmt.format(Date(run.finishedAtMs))} • ${run.accelerator}",
                                    showDivider = idx != state.recentRuns.lastIndex,
                                )
                            }
                        }
                    }
                }

                item {
                    OneUiSectionLabel("CLIENT CONTENTPROVIDER API")
                    OneUiCardGroup {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                text = snippet,
                                style = OneUi.type.caption.copy(fontFamily = FontFamily.Monospace),
                                color = c.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            OneUiTextButton("Copy API Snippet") {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("System Intelligence API", snippet))
                                Toast.makeText(context, "Copied API snippet", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DevSourceRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    running: Boolean,
    showDivider: Boolean = true,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
) {
    val c = OneUi.colors
    OneUiListRow(
        title = title,
        summary = subtitle,
        showDivider = showDivider,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!running) {
                    OneUiTextButton("Run") { onRunNow() }
                }
                Switch(
                    checked = checked,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
                )
            }
        },
        onClick = { onToggle(!checked) },
    )
}

@Composable
private fun DevToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    showDivider: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = OneUi.colors
    OneUiListRow(
        title = title,
        summary = summary,
        showDivider = showDivider,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
            )
        },
        onClick = { onCheckedChange(!checked) },
    )
}
