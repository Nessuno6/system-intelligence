package com.nessuno6.systemintelligence.ui

import android.Manifest
import android.graphics.BitmapFactory
import android.os.Build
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
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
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
import androidx.compose.ui.res.painterResource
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
import com.nessuno6.systemintelligence.worker.NighttimeScheduler
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.io.File

@Composable
fun SystemIntelligenceRoot(viewModel: SystemIntelligenceViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showDeveloperOptions by rememberSaveable { mutableStateOf(false) }

    val navItems = listOf(
        OneUiNavItem(
            label = "Home",
            icon = rememberVectorPainter(Icons.Rounded.Home), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Pop,
        ),
        OneUiNavItem(
            label = "Search",
            icon = rememberVectorPainter(Icons.Rounded.Search), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Tilt,
        ),
        OneUiNavItem(
            label = "Privacy",
            icon = rememberVectorPainter(Icons.Rounded.Security), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Ring,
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
                        onOpenDeveloperOptions = { showDeveloperOptions = true },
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
                onOpenDeveloperOptions = { showDeveloperOptions = true },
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

        if (showDeveloperOptions) {
            DeveloperOptionsDialog(
                state = state,
                viewModel = viewModel,
                onDismiss = { showDeveloperOptions = false },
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
    onOpenDeveloperOptions: () -> Unit,
) {
    when (selectedTab) {
        0 -> HomeTab(state, viewModel, hazeState, bottomBar)
        1 -> SearchTab(state, viewModel, hazeState, bottomBar)
        2 -> PrivacyTab(state, viewModel, hazeState, bottomBar)
        else -> SettingsTab(state, viewModel, hazeState, bottomBar, onOpenDeveloperOptions)
    }
}

@Composable
private fun HomeTab(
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

    val est = state.estimate
    val totalDevice = est.inventory.totalDeviceItems
    val coverageFrac = if (totalDevice > 0) {
        (state.stats.totalItems.toFloat() / totalDevice.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    OneUiHeroScaffold(
        title = "System Intelligence",
        subtitle = if (state.stats.totalItems > 0) {
            "${state.stats.totalItems} items ready to search"
        } else {
            "On-device private index"
        },
        actions = listOf(
            OneUiAction(
                icon = rememberVectorPainter(Icons.Rounded.Refresh), // ONEUI-FALLBACK
                label = "Refresh",
                onClick = { viewModel.refreshAll() },
            ),
        ),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        // 1. Clean, calm Status & Progress card
        item {
            OneUiCardGroup {
                val windowText = NighttimeScheduler.formatWindow(state.nightStartHour, state.nightEndHour)
                val statusTitle = if (state.progress.isRunning) {
                    "Indexing your device"
                } else if (est.remainingTimeMs <= 0L && state.stats.totalItems > 0) {
                    "Up to date"
                } else {
                    "Scheduled for tonight"
                }
                val statusSubtitle = if (state.progress.isRunning) {
                    state.progress.estimatedRemainingMs?.let {
                        "About ${IndexEstimator.formatDuration(it)} left"
                    } ?: "Running on-device..."
                } else if (est.remainingTimeMs > 0L) {
                    "Runs automatically while charging ($windowText) • ~${IndexEstimator.formatDuration(est.remainingTimeMs)} remaining"
                } else {
                    "Updates automatically while charging ($windowText)"
                }

                OneUiListRow(
                    title = statusTitle,
                    summary = statusSubtitle,
                    leadingIcon = painterResource(R.drawable.oui_ic_icon_charging),
                    leadingCircleColor = c.positive,
                    showDivider = false,
                )

                val activeFrac = if (state.progress.isRunning) state.progress.progressFraction else coverageFrac
                val rightLabel = when {
                    state.progress.isRunning && activeFrac != null -> "${(activeFrac * 100).toInt()}%"
                    state.progress.isRunning -> "..."
                    else -> "${(coverageFrac * 100).toInt()}%"
                }
                val leftLabel = if (state.progress.isRunning) {
                    "Working privately on your device"
                } else {
                    "Indexed"
                }
                OneUiProgressBarSection(
                    progress = activeFrac,
                    leftLabel = leftLabel,
                    rightLabel = rightLabel,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.progress.isRunning) {
                        OneUiCapsuleButton(
                            text = "Stop Indexing",
                            onClick = { viewModel.stopIndexing() },
                        )
                    } else {
                        OneUiCapsuleButton(
                            text = "Index Now",
                            onClick = { viewModel.triggerManualIndex() },
                        )
                    }
                }
            }
        }

        // 2. First-setup Model Download ETA card (auto-hides once all models are downloaded)
        if (state.modelDownloadPlan.needsDownload || state.isDownloadingModels) {
            item {
                OneUiSectionLabel("FIRST-TIME MODEL SETUP")
                OneUiCardGroup {
                    OneUiListRow(
                        title = if (state.isDownloadingModels) "Downloading on-device models" else "Download AI models",
                        value = if (state.isDownloadingModels) {
                            state.modelDownloadStatus.ifBlank { "Downloading..." }
                        } else {
                            "Estimated time: ${IndexEstimator.formatDuration(state.modelDownloadPlan.estimatedDownloadMs)}"
                        },
                        summary = state.modelDownloadPlan.summaryText,
                        leadingIcon = rememberVectorPainter(Icons.Rounded.Download), // ONEUI-FALLBACK
                        leadingCircleColor = c.accent,
                        showDivider = false,
                    )
                    if (state.isDownloadingModels) {
                        OneUiProgressBarSection(
                            progress = state.modelDownloadProgress,
                            leftLabel = state.modelDownloadStatus.ifBlank { "Downloading..." },
                            rightLabel = state.modelDownloadProgress?.let { "${(it * 100).toInt()}%" } ?: "...",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            OneUiCapsuleButton(
                                text = "Download Models (${state.modelDownloadPlan.estimatedSizeMb} MB)",
                                onClick = { viewModel.downloadPendingModels() },
                            )
                        }
                    }
                }
            }
        }

        // 3. Recurring People & Faces (only people across multiple days or named)
        item {
            OneUiSectionLabel("PEOPLE")
            PeopleStripCard(
                people = state.people,
                contacts = state.contacts,
                selectedPersonId = state.selectedPersonId,
                onSelectPerson = { viewModel.openPersonGallery(it) },
                onRenamePerson = { id, name, contactUri -> viewModel.renamePerson(id, name, contactUri) },
            )
        }

        // 3. Permissions card — only shown while any permission is still missing
        val p = state.permissions
        if (!p.mediaImages || !p.allFiles || !p.contacts || !p.calendar || !p.notificationListener) {
            item {
                OneUiSectionLabel("FINISH SETUP")
                OneUiCardGroup {
                    if (!p.mediaImages || !p.contacts || !p.calendar) {
                        OneUiListRow(
                            title = "Allow Photos, Contacts & Calendar",
                            summary = "Tap to let System Intelligence index your library",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.CheckCircle), // ONEUI-FALLBACK
                            leadingCircleColor = c.accent,
                            showDivider = !p.allFiles || !p.notificationListener,
                            onClick = requestCorePermissions,
                        )
                    }
                    if (!p.allFiles) {
                        OneUiListRow(
                            title = "Allow All Files",
                            summary = "Needed to index your PDFs and documents",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.Description), // ONEUI-FALLBACK
                            leadingCircleColor = c.warning,
                            showDivider = !p.notificationListener,
                            onClick = { viewModel.openAllFilesPermissionSettings() },
                        )
                    }
                    if (!p.notificationListener) {
                        OneUiListRow(
                            title = "24-Hour Notifications (Optional)",
                            summary = "Tap to index your last 24 hours of notifications",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.Notifications), // ONEUI-FALLBACK
                            leadingCircleColor = c.onSurfaceVariant,
                            showDivider = false,
                            onClick = { viewModel.openNotificationListenerSettings() },
                        )
                    }
                }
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
                    text = "Search",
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

            if (state.people.isNotEmpty() && state.searchQuery.isBlank()) {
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
                            title = if (state.searchQuery.isBlank()) "Nothing indexed yet" else "No results",
                            summary = if (state.searchQuery.isBlank()) {
                                "Tap Index Now on the Home tab to get started."
                            } else {
                                "Try another name, word, or description."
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
                                summary = item.shortDescription.ifBlank { item.subtitle },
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
                            text = "Search photos, people, files...",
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
private fun PrivacyTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors

    OneUiHeroScaffold(
        title = "Privacy",
        subtitle = if (state.lockExternalAccess) "All external apps blocked" else "Only approved apps allowed",
        actions = emptyList(),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        item {
            OneUiCardGroup {
                OneUiListRow(
                    title = "Keep index private",
                    value = if (state.lockExternalAccess) "Locked" else "Custom access",
                    summary = "Block all other apps from reading your indexed files and photos. Everything stays on this device.",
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
            OneUiSectionLabel("APPS REQUESTING ACCESS")
            OneUiCardGroup {
                if (state.clientApps.isEmpty()) {
                    OneUiListRow(
                        title = "No apps have requested access",
                        summary = "Apps like Wayfinder or Spotlight will appear here if they ask to search your index.",
                        showDivider = false,
                    )
                } else {
                    state.clientApps.forEachIndexed { idx, app ->
                        OneUiListRow(
                            title = app.appLabel,
                            summary = if (app.allowed && !state.lockExternalAccess) "Allowed" else "Blocked",
                            showDivider = idx != state.clientApps.lastIndex,
                            trailing = {
                                Switch(
                                    checked = app.allowed && !state.lockExternalAccess,
                                    enabled = !state.lockExternalAccess,
                                    onCheckedChange = { viewModel.setClientAllowed(app.packageName, it) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
                                )
                            },
                        )
                    }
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
    onOpenDeveloperOptions: () -> Unit,
) {
    val c = OneUi.colors

    OneUiHeroScaffold(
        title = "Settings",
        subtitle = "Version ${BuildConfig.VERSION_NAME}",
        actions = emptyList(),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        item {
            OneUiSectionLabel("NIGHTTIME SCHEDULE")
            OneUiCardGroup {
                OneUiListRow(
                    title = "Index while charging",
                    value = NighttimeScheduler.formatWindow(state.nightStartHour, state.nightEndHour),
                    summary = "Only runs automatically overnight while plugged in.",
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
            OneUiSectionLabel("SECURITY")
            OneUiCardGroup {
                ToggleRow(
                    title = "App Lock (Fingerprint / PIN)",
                    summary = "Verify your identity before opening System Intelligence",
                    checked = state.appLockEnabled,
                ) {
                    viewModel.setSourceEnabled("app_lock", it)
                }
                ToggleRow(
                    title = "Block screenshots",
                    summary = "Hide screen contents from screenshots and recents",
                    checked = state.screenPrivacyLock,
                    showDivider = false,
                ) {
                    viewModel.setSourceEnabled("screen_privacy", it)
                }
            }
        }

        item {
            OneUiSectionLabel("UPDATES")
            OneUiCardGroup {
                OneUiListRow(
                    title = "Software update",
                    value = state.updateCheckMessage.ifBlank { "Version ${BuildConfig.VERSION_NAME}" },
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

        item {
            OneUiSectionLabel("ADVANCED")
            OneUiCardGroup {
                OneUiListRow(
                    title = "Developer options",
                    summary = "Per-source indexing, NPU diagnostics, 24h notification history & API",
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Code), // ONEUI-FALLBACK
                    leadingCircleColor = c.onSurfaceVariant,
                    showDivider = false,
                    onClick = onOpenDeveloperOptions,
                )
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
                title = "No recurring people yet",
                summary = "People who appear across multiple days will show up here automatically.",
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
                            val f = File(person.avatarPath)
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
                                text = if (person.contactUri.isNotBlank()) "${person.photoCount} • Linked" else "${person.photoCount} • Name",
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
                Text("Name or link contact", style = OneUi.type.sectionHeader, color = c.onSurface)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${person.photoCount} photo(s) across ${person.distinctDays} day(s).",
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
                OneUiTextButton("Save") {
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
