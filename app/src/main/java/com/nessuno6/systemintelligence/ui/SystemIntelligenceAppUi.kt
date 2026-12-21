package com.nessuno6.systemintelligence.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nessuno6.systemintelligence.BuildConfig
import com.nessuno6.systemintelligence.R
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiAction
import com.nessuno6.systemintelligence.oneui.OneUiBottomEdgeVeil
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiCardGroup
import com.nessuno6.systemintelligence.oneui.OneUiChip
import com.nessuno6.systemintelligence.oneui.OneUiDimens
import com.nessuno6.systemintelligence.oneui.OneUiDuration
import com.nessuno6.systemintelligence.oneui.OneUiEasing
import com.nessuno6.systemintelligence.oneui.OneUiFloatingBottomBar
import com.nessuno6.systemintelligence.oneui.OneUiHeroScaffold
import com.nessuno6.systemintelligence.oneui.OneUiListRow
import com.nessuno6.systemintelligence.oneui.OneUiNavIconMotion
import com.nessuno6.systemintelligence.oneui.OneUiNavItem
import com.nessuno6.systemintelligence.oneui.OneUiSectionLabel
import com.nessuno6.systemintelligence.oneui.OneUiShapes
import com.nessuno6.systemintelligence.oneui.OneUiTextButton
import com.nessuno6.systemintelligence.oneui.OneUiTopEdgeVeil
import com.nessuno6.systemintelligence.oneui.RecoilKind
import com.nessuno6.systemintelligence.oneui.oneUiGlass
import com.nessuno6.systemintelligence.oneui.recoilClickable
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider
import com.nessuno6.systemintelligence.worker.NighttimeScheduler
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SystemIntelligenceRoot(viewModel: SystemIntelligenceViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val navItems = listOf(
        OneUiNavItem(
            label = "Overview",
            icon = rememberVectorPainter(Icons.Rounded.Home), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Pop,
        ),
        OneUiNavItem(
            label = "Search",
            icon = rememberVectorPainter(Icons.Rounded.Search), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Tilt,
        ),
        OneUiNavItem(
            label = "Apps",
            icon = rememberVectorPainter(Icons.Rounded.Security), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.DirectionalNudge,
        ),
        OneUiNavItem(
            label = "Settings",
            icon = painterResource(R.drawable.oui_tw_ic_ab_setting_mtrl),
            iconMotion = OneUiNavIconMotion.Rotate,
        ),
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUi.colors.background),
    ) {
        val isWide = maxWidth >= 600.dp

        if (isWide) {
            // Adaptive >=600dp layout: left navigation rail + content pane
            Row(Modifier.fillMaxSize()) {
                OneUiSideRail(
                    items = navItems,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    TabContent(
                        selectedTab = selectedTab,
                        state = state,
                        viewModel = viewModel,
                        bottomBar = null,
                    )
                }
            }
        } else {
            val hazeState = remember { HazeState() }
            TabContent(
                selectedTab = selectedTab,
                state = state,
                viewModel = viewModel,
                hazeState = hazeState,
                bottomBar = { mod ->
                    OneUiFloatingBottomBar(
                        items = navItems,
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                        hazeState = hazeState,
                        modifier = mod,
                    )
                },
            )
        }

        state.inspectingPerson?.let { person ->
            PersonPhotosDialog(
                person = person,
                linkedPhotos = state.inspectingPersonPhotos,
                candidatePhotos = state.candidatePhotosToAdd,
                onDismiss = { viewModel.closePersonGallery() },
                onOpenPhoto = { hit -> viewModel.openIndexedItem(hit) },
                onRemovePhoto = { itemId -> viewModel.removePhotoFromPerson(itemId, person.id) },
                onAddPhoto = { itemId -> viewModel.addPhotoToPerson(itemId, person.id) },
            )
        }
    }
}

@Composable
private fun OneUiSideRail(
    items: List<OneUiNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val c = OneUi.colors
    Column(
        modifier = Modifier
            .width(104.dp)
            .fillMaxHeight()
            .background(c.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(vertical = 20.dp, horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "SI",
            style = OneUi.type.toolbarTitle,
            color = c.accent,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        items.forEachIndexed { i, item ->
            val selected = i == selectedIndex
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(OneUiShapes.TileSmall)
                    .background(if (selected) c.selectedCapsule else Color.Transparent)
                    .recoilClickable(RecoilKind.Button, OneUiShapes.TileSmall) { onSelect(i) }
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(item.icon, contentDescription = item.label, tint = c.onSurface, modifier = Modifier.size(24.dp))
                Spacer(Modifier.height(4.dp))
                Text(item.label, style = OneUi.type.navLabel, color = c.onSurface)
            }
        }
    }
}

@Composable
private fun TabContent(
    selectedTab: Int,
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState = remember { HazeState() },
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    when (selectedTab) {
        0 -> OverviewTab(state, viewModel, hazeState, bottomBar)
        1 -> SearchTab(state, viewModel, hazeState, bottomBar)
        2 -> ConnectedAppsTab(state, viewModel, hazeState, bottomBar)
        else -> SettingsTab(state, viewModel, hazeState, bottomBar)
    }
}

@Composable
private fun OverviewTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { viewModel.refreshAll() }

    val requestCorePermissions = {
        val list = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACCESS_MEDIA_LOCATION)
            }
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.READ_CALENDAR)
        }
        permLauncher.launch(list.toTypedArray())
    }

    OneUiHeroScaffold(
        title = "System Intelligence",
        subtitle = "${state.stats.totalItems} indexed • ${state.stats.embeddedItems} NPU vectors",
        actions = listOf(
            OneUiAction(
                icon = rememberVectorPainter(Icons.Rounded.Refresh), // ONEUI-FALLBACK
                label = "Refresh",
                onClick = { viewModel.refreshAll() },
            ),
        ),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        item {
            OneUiSectionLabel("NPU & NIGHTTIME SCHEDULE")
            OneUiCardGroup {
                OneUiListRow(
                    title = state.npuInfo.vendor.displayName,
                    value = state.npuInfo.socName,
                    summary = "${state.npuInfo.detail}\n${state.embeddingStatus.statusLabel}",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Memory), // ONEUI-FALLBACK
                    leadingCircleColor = c.accent,
                )
                val windowText = NighttimeScheduler.formatWindow(state.nightStartHour, state.nightEndHour)
                val gateSummary = buildString {
                    append("Window: $windowText • ")
                    append(if (state.isCharging) "Charging now" else "On battery")
                    append(" • ")
                    append(if (state.isNightWindow) "Inside night window" else "Waiting for night")
                }
                OneUiListRow(
                    title = "Charging & Nighttime Only",
                    value = if (state.progress.isRunning) state.progress.phase else state.stats.lastRunSummary,
                    summary = gateSummary,
                    leadingIcon = painterResource(R.drawable.oui_ic_icon_charging),
                    leadingCircleColor = c.positive,
                )
                val est = state.estimate
                val etaValue = if (state.progress.isRunning && state.progress.estimatedRemainingMs != null) {
                    "Live ETA: ${IndexEstimator.formatDuration(state.progress.estimatedRemainingMs)} remaining"
                } else if (est.remainingTimeMs > 0L) {
                    "~${IndexEstimator.formatDuration(est.remainingTimeMs)} remaining (full: ~${IndexEstimator.formatDuration(est.fullIndexTimeMs)})"
                } else if (est.inventory.totalDeviceItems > 0) {
                    "All ${est.inventory.totalDeviceItems} files up to date (full: ~${IndexEstimator.formatDuration(est.fullIndexTimeMs)})"
                } else {
                    "Grant media/file permissions to measure device inventory"
                }
                val etaSummary = buildString {
                    append("${est.inventory.totalPhotos} photos • ${est.inventory.totalFiles} files • ${est.pendingEmbeddingsTotal} NPU vectors pending\n")
                    append(
                        if (est.calibratedFromRealData) {
                            "Calibrated from real device speed (${est.msPerPhoto.toInt()} ms/photo, ${est.msPerEmbedding.toInt()} ms/NPU vec)"
                        } else {
                            "SoC-calibrated estimate (${state.npuInfo.vendor.displayName}) — refines automatically after first run"
                        },
                    )
                }
                OneUiListRow(
                    title = "Estimated Index Time",
                    value = etaValue,
                    summary = etaSummary,
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Schedule), // ONEUI-FALLBACK
                    leadingCircleColor = Color(0xFF0EA5E9),
                    showDivider = false,
                )
                val totalDevice = est.inventory.totalDeviceItems
                val coverageFrac = if (totalDevice > 0) {
                    (state.stats.totalItems.toFloat() / totalDevice.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val activeFrac = if (state.progress.isRunning) state.progress.progressFraction else coverageFrac
                val barLabelLeft = if (state.progress.isRunning) {
                    state.progress.phase
                } else if (totalDevice > 0) {
                    "Index coverage (${state.stats.totalItems} / $totalDevice items)"
                } else {
                    "Index coverage"
                }
                val barLabelRight = when {
                    state.progress.isRunning && activeFrac != null -> "${(activeFrac * 100).toInt()}%"
                    state.progress.isRunning -> "Working..."
                    else -> "${(coverageFrac * 100).toInt()}%"
                }
                OneUiProgressBarSection(
                    progress = activeFrac,
                    leftLabel = barLabelLeft,
                    rightLabel = barLabelRight,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OneUiCapsuleButton(
                        text = if (state.progress.isRunning) "Indexing..." else "Index Now (Override)",
                        enabled = !state.progress.isRunning,
                        onClick = { viewModel.triggerManualIndex() },
                    )
                }
            }
        }

        item {
            OneUiSectionLabel("PEOPLE & FACES (${state.people.size} • MOST FREQUENT)")
            PeopleStripCard(
                people = state.people,
                contacts = state.contacts,
                selectedPersonId = state.selectedPersonId,
                onSelectPerson = { viewModel.openPersonGallery(it) },
                onRenamePerson = { id, name, contactUri -> viewModel.renamePerson(id, name, contactUri) },
            )
        }

        item {
            OneUiSectionLabel("INDEXED SOURCES")
            OneUiCardGroup {
                val counts = state.stats.countsByType
                OneUiListRow(
                    title = "Photos & Videos",
                    value = "${(counts[IndexedType.PHOTO] ?: 0) + (counts[IndexedType.VIDEO] ?: 0)} items",
                    summary = "EXIF GPS, camera metadata, on-device OCR & multimodal NPU embeddings",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.PhotoLibrary), // ONEUI-FALLBACK
                    leadingCircleColor = Color(0xFF4F7CFF),
                )
                OneUiListRow(
                    title = "Files & Documents",
                    value = "${counts[IndexedType.FILE] ?: 0} items",
                    summary = "PDFs, Markdown, text, code & Office XML content snippets",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Description), // ONEUI-FALLBACK
                    leadingCircleColor = Color(0xFF25B871),
                )
                OneUiListRow(
                    title = "Apps & Contacts",
                    value = "${(counts[IndexedType.APP] ?: 0) + (counts[IndexedType.CONTACT] ?: 0)} items",
                    summary = "Launchable apps, package IDs, phone numbers & emails",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Apps), // ONEUI-FALLBACK
                    leadingCircleColor = Color(0xFF8B5CF6),
                )
                OneUiListRow(
                    title = "Notifications & Calendar",
                    value = "${(counts[IndexedType.NOTIFICATION] ?: 0) + (counts[IndexedType.CALENDAR] ?: 0)} items",
                    summary = "Captured notifications & upcoming/past calendar events",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.CalendarMonth), // ONEUI-FALLBACK
                    leadingCircleColor = Color(0xFFF59E1B),
                    showDivider = false,
                )
            }
        }

        item {
            OneUiSectionLabel("DATA ACCESS PERMISSIONS")
            OneUiCardGroup {
                val p = state.permissions
                OneUiListRow(
                    title = "Photos, Contacts & Calendar",
                    value = if (p.mediaImages && p.contacts && p.calendar) "Granted" else "Tap to grant",
                    summary = "Needed to scan MediaStore photos, EXIF GPS, contacts & events",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.CheckCircle), // ONEUI-FALLBACK
                    leadingCircleColor = if (p.mediaImages) c.positive else c.warning,
                    onClick = requestCorePermissions,
                )
                OneUiListRow(
                    title = "All Files Access",
                    value = if (p.allFiles) "Granted" else "Tap to open Settings",
                    summary = "Required on Android 11+ to index PDFs, docs, and downloads",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Description), // ONEUI-FALLBACK
                    leadingCircleColor = if (p.allFiles) c.positive else c.warning,
                    onClick = { viewModel.openAllFilesPermissionSettings() },
                )
                OneUiListRow(
                    title = "Notification Access",
                    value = if (p.notificationListener) "Enabled" else "Optional — tap to enable",
                    summary = "Captures notifications for overnight semantic indexing",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Notifications), // ONEUI-FALLBACK
                    leadingCircleColor = if (p.notificationListener) c.positive else c.onSurfaceVariant,
                    showDivider = false,
                    onClick = { viewModel.openNotificationListenerSettings() },
                )
            }
        }
    }
}

@Composable
private fun SearchTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomChromeHeight = if (bottomBar != null) {
        OneUiDimens.BottomNavHeight + OneUiDimens.BottomNavOffset + OneUiDimens.InputPillHeight + 32.dp
    } else {
        OneUiDimens.InputPillHeight + 28.dp
    }

    Box(Modifier.fillMaxSize().background(c.background)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState),
            contentPadding = PaddingValues(
                start = OneUiDimens.PageMargin,
                end = OneUiDimens.PageMargin,
                top = 16.dp,
                bottom = navBottom + bottomChromeHeight,
            ),
        ) {
            item {
                Spacer(Modifier.statusBarsPadding())
                Text(
                    text = "Search Index",
                    style = OneUi.type.hero,
                    color = c.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OneUiChip("All", state.searchTypeFilter == null) { viewModel.onSearchTypeSelected(null) }
                    IndexedType.entries.forEach { t ->
                        OneUiChip(t.label, state.searchTypeFilter == t) { viewModel.onSearchTypeSelected(t) }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            if (state.people.isNotEmpty()) {
                item {
                    PeopleStripCard(
                        people = state.people,
                        contacts = state.contacts,
                        selectedPersonId = state.selectedPersonId,
                        onSelectPerson = { viewModel.openPersonGallery(it) },
                        onRenamePerson = { id, name, contactUri -> viewModel.renamePerson(id, name, contactUri) },
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }

            if (state.searchResults.isEmpty()) {
                item {
                    OneUiCardGroup {
                        OneUiListRow(
                            title = if (state.searchQuery.isBlank()) "Index is empty" else "No matches found",
                            summary = if (state.searchQuery.isBlank()) {
                                "Run a nighttime or manual index from Overview to populate photos, files, apps, and more."
                            } else {
                                "Try a different keyword or semantic description."
                            },
                            showDivider = false,
                        )
                    }
                }
            } else {
                item {
                    OneUiCardGroup {
                        state.searchResults.forEachIndexed { idx, hit ->
                            val item = hit.item
                            val badge = when (hit.matchSource) {
                                "face" -> "Face Match"
                                "hybrid" -> "NPU + Keyword"
                                "semantic" -> "NPU Semantic"
                                "keyword" -> "Keyword"
                                else -> item.type.label
                            }
                            val icon = when (item.type) {
                                IndexedType.PHOTO -> rememberVectorPainter(Icons.Rounded.PhotoLibrary) // ONEUI-FALLBACK
                                IndexedType.VIDEO -> rememberVectorPainter(Icons.Rounded.VideoLibrary) // ONEUI-FALLBACK
                                IndexedType.FILE -> rememberVectorPainter(Icons.Rounded.Description) // ONEUI-FALLBACK
                                IndexedType.APP -> rememberVectorPainter(Icons.Rounded.Apps) // ONEUI-FALLBACK
                                IndexedType.CALENDAR -> rememberVectorPainter(Icons.Rounded.CalendarMonth) // ONEUI-FALLBACK
                                IndexedType.NOTIFICATION -> rememberVectorPainter(Icons.Rounded.Notifications) // ONEUI-FALLBACK
                                IndexedType.CONTACT -> rememberVectorPainter(Icons.Rounded.Home) // ONEUI-FALLBACK
                            }
                            OneUiListRow(
                                title = item.title,
                                value = "$badge • ${item.type.label}",
                                summary = listOf(
                                    item.shortDescription.ifBlank { item.subtitle },
                                    item.bodyText.take(100),
                                ).filter { it.isNotBlank() }.distinct().joinToString("\n"),
                                leadingIcon = icon,
                                showDivider = idx != state.searchResults.lastIndex,
                                onClick = { viewModel.openIndexedItem(hit) },
                            )
                        }
                    }
                }
            }
        }

        OneUiTopEdgeVeil(hazeState, Modifier.align(Alignment.TopCenter))
        OneUiBottomEdgeVeil(hazeState, Modifier.align(Alignment.BottomCenter))

        // Thumb-zone floating glass search capsule above the bottom nav (One UI Rule 11)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .height(OneUiDimens.InputPillHeight)
                    .oneUiGlass(hazeState, CircleShape)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp)) // ONEUI-FALLBACK
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.searchQuery.isEmpty()) {
                        Text(
                            text = "Search photos, files, OCR, apps...",
                            style = OneUi.type.body,
                            color = c.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = state.searchQuery,
                        onValueChange = { viewModel.onSearchQueryChanged(it) },
                        singleLine = true,
                        textStyle = OneUi.type.body.copy(color = c.onSurface),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (bottomBar != null) {
                bottomBar(Modifier.padding(bottom = OneUiDimens.BottomNavOffset))
            } else {
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun ConnectedAppsTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors
    val context = LocalContext.current
    val snippet = remember {
        """
        <!-- In client app AndroidManifest.xml (Wayfinder, Spotlight, etc.) -->
        <uses-permission android:name="${IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES}" />

        // 1. Search unified index:
        val searchUri = Uri.parse("content://${IndexedFilesProvider.AUTHORITY}/search?q=passport&semantic=true")
        context.contentResolver.query(searchUri, null, null, null, null)

        // 2. Request a file's short description (e.g. from Wayfinder):
        val descUri = Uri.parse("content://${IndexedFilesProvider.AUTHORITY}/describe")
            .buildUpon().appendQueryParameter("path", "/storage/emulated/0/Download/invoice.pdf").build()
        context.contentResolver.query(descUri, null, null, null, null)
        """.trimIndent()
    }

    OneUiHeroScaffold(
        title = "Connected Apps",
        subtitle = "Access indexed files permission",
        actions = listOf(
            OneUiAction(
                icon = rememberVectorPainter(Icons.Rounded.ContentCopy), // ONEUI-FALLBACK
                label = "Copy API snippet",
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("System Intelligence API", snippet))
                    Toast.makeText(context, "Copied client integration snippet", Toast.LENGTH_SHORT).show()
                },
            ),
        ),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        item {
            OneUiSectionLabel("ZERO-TRUST INDEX LOCK")
            OneUiCardGroup {
                OneUiListRow(
                    title = "Lock Index (Block All Apps)",
                    value = if (state.lockExternalAccess) {
                        "LOCKED • No external app can access indexed files"
                    } else {
                        "UNLOCKED • Only approved apps below can query"
                    },
                    summary = "Zero-trust default-deny: even apps holding ACCESS_INDEXED_FILES are blocked unless unlocked AND explicitly approved below. Cloud backup and cleartext traffic are permanently disabled.",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Lock), // ONEUI-FALLBACK
                    leadingCircleColor = if (state.lockExternalAccess) c.positive else c.warning,
                    showDivider = false,
                    trailing = {
                        Switch(
                            checked = state.lockExternalAccess,
                            onCheckedChange = { viewModel.setSourceEnabled("lock_external", it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = c.positive),
                        )
                    },
                )
            }
        }

        item {
            OneUiSectionLabel("CUSTOM PERMISSION")
            OneUiCardGroup {
                OneUiListRow(
                    title = "Access indexed files",
                    value = IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES,
                    summary = "Runtime dangerous permission. Other apps prompt you once, and you can revoke their access here at any time.",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Security), // ONEUI-FALLBACK
                    leadingCircleColor = c.accent,
                    showDivider = false,
                )
            }
        }

        item {
            OneUiSectionLabel("APPS REQUESTING ACCESS (${state.clientApps.size})")
            OneUiCardGroup {
                if (state.clientApps.isEmpty()) {
                    OneUiListRow(
                        title = "No client apps connected yet",
                        summary = "Add <uses-permission android:name=\"${IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES}\" /> to Wayfinder, Spotlight, Photo Guesser, or BetterEcosystemServices.",
                        showDivider = false,
                    )
                } else {
                    state.clientApps.forEachIndexed { idx, app ->
                        OneUiListRow(
                            title = app.appLabel,
                            value = if (app.hasSystemPermission) "System permission granted" else "Awaiting runtime grant",
                            summary = "${app.packageName} • ${app.queryCount} queries",
                            showDivider = idx != state.clientApps.lastIndex,
                            trailing = {
                                Switch(
                                    checked = app.allowed,
                                    onCheckedChange = { viewModel.setClientAllowed(app.packageName, it) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
                                )
                            },
                        )
                    }
                }
            }
        }

        item {
            OneUiSectionLabel("CLIENT INTEGRATION")
            OneUiCardGroup {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = snippet,
                        style = OneUi.type.caption.copy(fontFamily = FontFamily.Monospace),
                        color = c.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors
    val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }

    OneUiHeroScaffold(
        title = "Settings",
        subtitle = "System Intelligence v${BuildConfig.VERSION_NAME}",
        actions = emptyList(),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        item {
            OneUiSectionLabel("NIGHTTIME CHARGING WINDOW")
            OneUiCardGroup {
                OneUiListRow(
                    title = "Active window",
                    value = NighttimeScheduler.formatWindow(state.nightStartHour, state.nightEndHour),
                    summary = "Background indexing strictly requires charging + idle + inside this window.",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.NightsStay), // ONEUI-FALLBACK
                    leadingCircleColor = Color(0xFF5B63F6),
                    showDivider = false,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(21 to 6, 22 to 7, 23 to 7, 0 to 6).forEach { (s, e) ->
                        OneUiChip(
                            text = NighttimeScheduler.formatWindow(s, e),
                            selected = state.nightStartHour == s && state.nightEndHour == e,
                        ) { viewModel.updateNightWindow(s, e) }
                    }
                }
            }
        }

        item {
            OneUiSectionLabel("INDEXING PIPELINE")
            OneUiCardGroup {
                ToggleRow("Photos & Videos", "EXIF GPS, albums & media metadata", state.indexPhotosVideos) {
                    viewModel.setSourceEnabled("photos", it)
                }
                ToggleRow("On-device Photo OCR", "Extract text from screenshots & documents", state.enablePhotoOcr) {
                    viewModel.setSourceEnabled("ocr", it)
                }
                ToggleRow(
                    title = "MobileFaceNet Face Recognition",
                    summary = "Eye-aligned 192-dim LiteRT face identity clustering",
                    checked = state.enableFaceDetection,
                ) {
                    viewModel.setSourceEnabled("faces", it)
                }
                ToggleRow("Files & Documents", "PDF, Markdown, text, code & Office XML", state.indexFilesDocs) {
                    viewModel.setSourceEnabled("files", it)
                }
                ToggleRow("Apps & Contacts", "Installed apps, phone numbers & emails", state.indexAppsContacts) {
                    viewModel.setSourceEnabled("apps", it)
                }
                ToggleRow("Notifications & Calendar", "Captured alerts & calendar events", state.indexNotificationsCalendar) {
                    viewModel.setSourceEnabled("notif", it)
                }
                ToggleRow(
                    title = "NPU Semantic Embeddings",
                    summary = "Use AICore EmbeddingGemma on Qualcomm/MediaTek NPU",
                    checked = state.enableNpuEmbeddings,
                    showDivider = false,
                ) {
                    viewModel.setSourceEnabled("npu", it)
                }
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OneUiTextButton("Rebuild NPU Vectors") { viewModel.clearVectorsAndReindex() }
                    OneUiTextButton("Re-cluster Faces") { viewModel.resetAndReclusterFaces() }
                }
            }
        }

        item {
            OneUiSectionLabel("SECURITY & PRIVACY")
            OneUiCardGroup {
                ToggleRow(
                    title = "App Lock (Fingerprint / PIN)",
                    summary = "Require biometrics or device PIN whenever opening System Intelligence",
                    checked = state.appLockEnabled,
                ) {
                    viewModel.setSourceEnabled("app_lock", it)
                }
                ToggleRow(
                    title = "Lock External App Access",
                    summary = "Block all external apps from querying System Intelligence",
                    checked = state.lockExternalAccess,
                ) {
                    viewModel.setSourceEnabled("lock_external", it)
                }
                ToggleRow(
                    title = "Block Screenshots (FLAG_SECURE)",
                    summary = "Prevent screenshots and screen recording inside System Intelligence",
                    checked = state.screenPrivacyLock,
                    showDivider = false,
                ) {
                    viewModel.setSourceEnabled("screen_privacy", it)
                }
            }
        }

        item {
            OneUiSectionLabel("SOFTWARE UPDATE (GITHUB)")
            OneUiCardGroup {
                OneUiListRow(
                    title = "System Intelligence v${BuildConfig.VERSION_NAME}",
                    value = state.updateCheckMessage.ifBlank { "Checks GitHub Releases automatically every 24h" },
                    summary = state.updateInfo?.releaseNotes?.take(180),
                    leadingIcon = rememberVectorPainter(Icons.Rounded.SystemUpdate), // ONEUI-FALLBACK
                    leadingCircleColor = c.accent,
                    showDivider = false,
                )
                state.downloadProgress?.let { prog ->
                    OneUiProgressBarSection(
                        progress = prog,
                        leftLabel = "Downloading update...",
                        rightLabel = "${(prog * 100).toInt()}%",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OneUiCapsuleButton(
                        text = if (state.isCheckingUpdate) "Checking..." else "Check for Updates",
                        enabled = !state.isCheckingUpdate,
                        onClick = { viewModel.checkForUpdates() },
                    )
                    if (state.updateInfo?.hasUpdate == true && state.updateInfo.apkDownloadUrl != null) {
                        OneUiCapsuleButton(
                            text = "Install ${state.updateInfo.latestVersion}",
                            enabled = state.downloadProgress == null,
                            onClick = { viewModel.downloadAndInstallUpdate() },
                        )
                    }
                }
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
    }
}

@Composable
private fun OneUiProgressBarSection(
    progress: Float?,
    leftLabel: String,
    rightLabel: String,
    modifier: Modifier = Modifier,
) {
    val c = OneUi.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = leftLabel,
                style = OneUi.type.caption,
                color = c.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = rightLabel,
                style = OneUi.type.sectionLabel,
                color = c.accent,
            )
        }
        Spacer(Modifier.height(6.dp))
        OneUiProgressBar(progress = progress)
    }
}

/**
 * Samsung One UI 9 capsule progress bar: 6dp pill track (`surfaceContainer`),
 * decelerate-animated `accent` fill, and smooth sliding pill when indeterminate.
 */
@Composable
private fun OneUiProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
) {
    val c = OneUi.colors
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape)
            .background(c.surfaceContainer),
    ) {
        if (progress != null) {
            val animated by animateFloatAsState(
                targetValue = progress.coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = OneUiDuration.Default, easing = OneUiEasing.Default),
                label = "oneui_progress_fill",
            )
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animated)
                    .clip(CircleShape)
                    .background(c.accent),
            )
        } else {
            val infinite = rememberInfiniteTransition(label = "oneui_progress_indeterminate")
            val slide by infinite.animateFloat(
                initialValue = -0.35f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = OneUiDuration.Default, easing = OneUiEasing.Default),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "oneui_progress_slide",
            )
            val barWidth = maxWidth * 0.35f
            val offsetX = maxWidth * slide
            Box(
                modifier = Modifier
                    .padding(start = offsetX.coerceAtLeast(0.dp))
                    .width(barWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(c.accent),
            )
        }
    }
}

@Composable
private fun PeopleStripCard(
    people: List<PersonCluster>,
    contacts: List<IndexedItem>,
    selectedPersonId: Long?,
    onSelectPerson: (PersonCluster) -> Unit,
    onRenamePerson: (Long, String, String) -> Unit,
) {
    val c = OneUi.colors
    var renamingPerson by remember { mutableStateOf<PersonCluster?>(null) }
    var draftName by remember { mutableStateOf("") }

    OneUiCardGroup {
        if (people.isEmpty()) {
            OneUiListRow(
                title = "No faces indexed yet",
                summary = "Run an index scan to detect faces in your Gallery photos. Tap any face to link their name so you can search for them.",
                leadingIcon = rememberVectorPainter(Icons.Rounded.Face), // ONEUI-FALLBACK
                leadingCircleColor = c.accent,
                showDivider = false,
            )
        } else {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(people, key = { it.id }) { person ->
                    val isSelected = person.id == selectedPersonId
                    val bmp = remember(person.id, person.avatarPath) {
                        runCatching {
                            val f = java.io.File(person.avatarPath)
                            if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
                        }.getOrNull()
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(74.dp)
                            .clip(OneUiShapes.TileSmall)
                            .recoilClickable(RecoilKind.Button, OneUiShapes.TileSmall) {
                                onSelectPerson(person)
                            }
                            .padding(vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(c.surfaceContainer)
                                .then(
                                    if (isSelected) Modifier.border(2.dp, c.accent, CircleShape) else Modifier,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = person.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(28.dp)) // ONEUI-FALLBACK
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = person.name,
                            style = OneUi.type.caption,
                            color = if (person.isNamed) c.onSurface else c.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .clip(CircleShape)
                                .recoilClickable(RecoilKind.Button, CircleShape) {
                                    renamingPerson = person
                                    draftName = if (person.isNamed) person.name else ""
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = if (person.contactUri.isNotBlank()) "${person.photoCount} • Linked" else "${person.photoCount} • Link",
                                style = OneUi.type.navLabel,
                                color = if (person.contactUri.isNotBlank()) c.positive else c.onSurfaceVariant,
                                maxLines = 1,
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(Icons.Rounded.Edit, null, tint = c.onSurfaceVariant, modifier = Modifier.size(10.dp)) // ONEUI-FALLBACK
                        }
                    }
                }
            }
        }
    }

    renamingPerson?.let { person ->
        val filteredContacts = remember(draftName, contacts) {
            val q = draftName.trim()
            if (q.isEmpty()) contacts.take(12)
            else contacts.filter { it.title.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true) }.take(12)
        }
        AlertDialog(
            onDismissRequest = { renamingPerson = null },
            containerColor = c.surface,
            shape = OneUiShapes.Panel,
            title = {
                Text("Link face to name or contact", style = OneUi.type.sectionHeader, color = c.onSurface)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Appears in ${person.photoCount} photo(s). Type a name or tap a Contact below:",
                        style = OneUi.type.listSecondary,
                        color = c.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = draftName,
                        onValueChange = { draftName = it },
                        singleLine = true,
                        placeholder = { Text("Type name or search contacts...") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (filteredContacts.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp),
                        ) {
                            items(filteredContacts, key = { it.id }) { contact ->
                                OneUiListRow(
                                    title = contact.title,
                                    summary = contact.subtitle.takeIf { it.isNotBlank() },
                                    showDivider = true,
                                    onClick = {
                                        onRenamePerson(person.id, contact.title, contact.uri)
                                        renamingPerson = null
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                OneUiTextButton("Save Name") {
                    if (draftName.isNotBlank()) {
                        onRenamePerson(person.id, draftName, "")
                    }
                    renamingPerson = null
                }
            },
            dismissButton = {
                OneUiTextButton("Cancel") { renamingPerson = null }
            },
        )
    }
}

@Composable
private fun ToggleRow(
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
