package com.nessuno6.systemintelligence.ui

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.core.graphics.drawable.toBitmap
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.nessuno6.systemintelligence.data.ProposalStatus
import com.nessuno6.systemintelligence.data.ProposedAction
import com.nessuno6.systemintelligence.data.ProposedActionKind
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import com.nessuno6.systemintelligence.npu.LocalLlmManager
import com.nessuno6.systemintelligence.npu.PersonalReplyGgufEngine
import com.nessuno6.systemintelligence.npu.PpOcrV5Engine
import com.nessuno6.systemintelligence.npu.WhisperOnDeviceTranscriber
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class SiSettingsSubMenu(val title: String) {
    NONE("Settings"),
    AI_MODELS("AI & models"),
    CONNECTED_ACCOUNTS("Connected accounts"),
    CLOUD_BACKUP("Cloud backup"),
    SCHEDULE("Nighttime schedule"),
    SECURITY("Security & privacy"),
    ABOUT("About & updates"),
}

@Composable
fun SystemIntelligenceRoot(
    viewModel: SystemIntelligenceViewModel,
    initialOpenSection: String? = null,
    onConsumeInitialSection: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var settingsSubMenu by rememberSaveable { mutableStateOf(SiSettingsSubMenu.NONE) }
    var showDeveloperOptions by rememberSaveable { mutableStateOf(false) }
    var showApiKeysSheet by rememberSaveable { mutableStateOf(false) }
    var showCloudModelSheet by rememberSaveable { mutableStateOf(false) }
    var showAiPrivacySheet by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = selectedTab == 5 && settingsSubMenu != SiSettingsSubMenu.NONE) {
        settingsSubMenu = SiSettingsSubMenu.NONE
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onGoogleDriveConsentResult(result.data)
    }

    val youtubeConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onYouTubeConsentResult(result.data)
    }

    LaunchedEffect(state.pendingDriveConsent) {
        val pending = state.pendingDriveConsent ?: return@LaunchedEffect
        viewModel.consumePendingDriveConsent()
        runCatching {
            driveConsentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        }
    }

    LaunchedEffect(state.pendingYouTubeConsent) {
        val pending = state.pendingYouTubeConsent ?: return@LaunchedEffect
        viewModel.consumePendingYouTubeConsent()
        runCatching {
            youtubeConsentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        }
    }

    LaunchedEffect(settingsSubMenu) {
        if (settingsSubMenu == SiSettingsSubMenu.CLOUD_BACKUP) {
            viewModel.refreshCloudBackupStorageInfo()
        }
    }

    LaunchedEffect(initialOpenSection) {
        if (initialOpenSection != null) {
            selectedTab = 5 // Settings tab
            when (initialOpenSection) {
                "keys" -> {
                    settingsSubMenu = SiSettingsSubMenu.AI_MODELS
                    showApiKeysSheet = true
                }
                "models" -> {
                    settingsSubMenu = SiSettingsSubMenu.AI_MODELS
                    showCloudModelSheet = true
                }
                "privacy" -> {
                    settingsSubMenu = SiSettingsSubMenu.AI_MODELS
                    showAiPrivacySheet = true
                }
                "backup" -> {
                    settingsSubMenu = SiSettingsSubMenu.CLOUD_BACKUP
                }
                "accounts" -> {
                    settingsSubMenu = SiSettingsSubMenu.CONNECTED_ACCOUNTS
                }
            }
            onConsumeInitialSection()
        }
    }

    val navItems = listOf(
        OneUiNavItem(
            label = "Home",
            icon = rememberVectorPainter(Icons.Rounded.Home), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Pop,
        ),
        OneUiNavItem(
            label = "People",
            icon = rememberVectorPainter(Icons.Rounded.Face), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Ring,
        ),
        OneUiNavItem(
            label = "Search",
            icon = rememberVectorPainter(Icons.Rounded.Search), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Tilt,
        ),
        OneUiNavItem(
            label = "Actions",
            icon = rememberVectorPainter(Icons.Rounded.CalendarMonth), // ONEUI-FALLBACK
            iconMotion = OneUiNavIconMotion.Pop,
        ),
        OneUiNavItem(
            label = "Privacy",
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
            Row(Modifier.fillMaxSize()) {
                OneUiSideRail(
                    items = navItems,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    TabContent(
                        selectedTab = selectedTab,
                        settingsSubMenu = settingsSubMenu,
                        onSetSettingsSubMenu = { settingsSubMenu = it },
                        state = state,
                        viewModel = viewModel,
                        hasFloatingBottomBar = false,
                        onOpenDeveloperOptions = { showDeveloperOptions = true },
                        onOpenApiKeys = { showApiKeysSheet = true },
                        onOpenCloudModels = { showCloudModelSheet = true },
                        onOpenAiPrivacy = { showAiPrivacySheet = true },
                    )
                }
            }
        } else {
            // Keep OneUiFloatingBottomBar mounted OUTSIDE tab switching so its sliding
            // glass capsule, recoil pulse, and per-tab icon animations play smoothly!
            val hazeState = remember { HazeState() }
            Box(Modifier.fillMaxSize()) {
                TabContent(
                    selectedTab = selectedTab,
                    settingsSubMenu = settingsSubMenu,
                    onSetSettingsSubMenu = { settingsSubMenu = it },
                    state = state,
                    viewModel = viewModel,
                    hazeState = hazeState,
                    hasFloatingBottomBar = true,
                    onOpenDeveloperOptions = { showDeveloperOptions = true },
                    onOpenApiKeys = { showApiKeysSheet = true },
                    onOpenCloudModels = { showCloudModelSheet = true },
                    onOpenAiPrivacy = { showAiPrivacySheet = true },
                )
                OneUiFloatingBottomBar(
                    items = navItems,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    hazeState = hazeState,
                    itemWidth = 58.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = OneUiDimens.BottomNavOffset),
                )
            }
        }

        state.inspectingPerson?.let { person ->
            PersonPhotosDialog(
                person = person,
                linkedPhotos = state.inspectingPersonPhotos,
                candidatePhotos = state.candidatePhotosToAdd,
                otherPeople = state.people.filter { it.id != person.id },
                contacts = state.contacts,
                onDismiss = { viewModel.closePersonGallery() },
                onOpenPhoto = { hit -> viewModel.openIndexedItem(hit) },
                onRemovePhoto = { itemId -> viewModel.removePhotoFromPerson(itemId, person.id) },
                onAddPhoto = { itemId -> viewModel.addPhotoToPerson(itemId, person.id) },
                onSetCoverPhoto = { photoUri -> viewModel.setPersonCoverPhoto(person.id, photoUri) },
                onMergeWithPerson = { otherId -> viewModel.mergePeople(sourcePersonId = otherId, targetPersonId = person.id) },
                onRenamePerson = { name, contactUri, rel -> viewModel.renamePerson(person.id, name, contactUri, rel) },
                onHidePerson = { viewModel.setPersonHidden(person.id, true) },
            )
        }

        if (showDeveloperOptions) {
            DeveloperOptionsDialog(
                state = state,
                viewModel = viewModel,
                onDismiss = { showDeveloperOptions = false },
            )
        }

        if (showApiKeysSheet) {
            CloudApiKeysSheet(
                state = state,
                viewModel = viewModel,
                onDismiss = { showApiKeysSheet = false },
            )
        }

        if (showCloudModelSheet) {
            CloudModelSelectorSheet(
                state = state,
                viewModel = viewModel,
                onDismiss = { showCloudModelSheet = false },
            )
        }

        if (showAiPrivacySheet) {
            CloudAiPrivacySheet(
                state = state,
                viewModel = viewModel,
                onDismiss = { showAiPrivacySheet = false },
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
    settingsSubMenu: SiSettingsSubMenu,
    onSetSettingsSubMenu: (SiSettingsSubMenu) -> Unit,
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState = remember { HazeState() },
    hasFloatingBottomBar: Boolean,
    onOpenDeveloperOptions: () -> Unit,
    onOpenApiKeys: () -> Unit,
    onOpenCloudModels: () -> Unit,
    onOpenAiPrivacy: () -> Unit,
) {
    // Pass an empty spacer slot to OneUiHeroScaffold when the persistent floating bottom bar is mounted above
    val spacerBar: (@Composable (Modifier) -> Unit)? = if (hasFloatingBottomBar) {
        { mod -> Spacer(mod.height(OneUiDimens.BottomNavHeight)) }
    } else {
        null
    }
    when (selectedTab) {
        0 -> HomeTab(state, viewModel, hazeState, spacerBar)
        1 -> PeopleTab(state, viewModel, hazeState, spacerBar)
        2 -> SearchTab(state, viewModel, hazeState, hasFloatingBottomBar)
        3 -> ProposalsTab(state, viewModel, hazeState, spacerBar)
        4 -> PrivacyTab(state, viewModel, hazeState, spacerBar)
        else -> SettingsTab(
            state = state,
            subMenu = settingsSubMenu,
            onSelectSubMenu = onSetSettingsSubMenu,
            viewModel = viewModel,
            hazeState = hazeState,
            bottomBar = spacerBar,
            onOpenDeveloperOptions = onOpenDeveloperOptions,
            onOpenApiKeys = onOpenApiKeys,
            onOpenCloudModels = onOpenCloudModels,
            onOpenAiPrivacy = onOpenAiPrivacy,
        )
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
                onRenamePerson = { id, name, contactUri, rel -> viewModel.renamePerson(id, name, contactUri, rel) },
            )
        }

        // 4. Easy-mode What's Indexed summary & simple toggles right on Home
        item {
            val counts = state.stats.countsByType
            OneUiSectionLabel("WHAT'S INDEXED")
            OneUiCardGroup {
                EasySourceRow(
                    title = "Photos & Videos",
                    count = (counts[IndexedType.PHOTO] ?: 0) + (counts[IndexedType.VIDEO] ?: 0),
                    icon = rememberVectorPainter(Icons.Rounded.PhotoLibrary), // ONEUI-FALLBACK
                    circleColor = Color(0xFF387AFF),
                    checked = state.indexPhotosVideos,
                ) { viewModel.setSourceEnabled("photos", it) }
                EasySourceRow(
                    title = "Files & Documents",
                    count = counts[IndexedType.FILE] ?: 0,
                    icon = rememberVectorPainter(Icons.Rounded.Description), // ONEUI-FALLBACK
                    circleColor = Color(0xFF25B871),
                    checked = state.indexFilesDocs,
                ) { viewModel.setSourceEnabled("files", it) }
                EasySourceRow(
                    title = "Apps",
                    count = counts[IndexedType.APP] ?: 0,
                    icon = rememberVectorPainter(Icons.Rounded.Apps), // ONEUI-FALLBACK
                    circleColor = Color(0xFF8B5CF6),
                    checked = state.indexApps,
                ) { viewModel.setSourceEnabled("apps", it) }
                EasySourceRow(
                    title = "Contacts",
                    count = counts[IndexedType.CONTACT] ?: 0,
                    icon = rememberVectorPainter(Icons.Rounded.Face), // ONEUI-FALLBACK
                    circleColor = Color(0xFF0EA5E9),
                    checked = state.indexContacts,
                ) { viewModel.setSourceEnabled("contacts", it) }
                EasySourceRow(
                    title = "24-Hour Notifications",
                    count = counts[IndexedType.NOTIFICATION] ?: 0,
                    icon = rememberVectorPainter(Icons.Rounded.Notifications), // ONEUI-FALLBACK
                    circleColor = Color(0xFFF59E1B),
                    checked = state.indexNotifications24h,
                ) { viewModel.setSourceEnabled("notif24", it) }
                EasySourceRow(
                    title = "Calendar",
                    count = counts[IndexedType.CALENDAR] ?: 0,
                    icon = rememberVectorPainter(Icons.Rounded.CalendarMonth), // ONEUI-FALLBACK
                    circleColor = Color(0xFFE8453C),
                    checked = state.indexCalendar,
                    showDivider = false,
                ) { viewModel.setSourceEnabled("calendar", it) }
            }
        }

        // 3. Permissions card — only shown while any permission is still missing
        val p = state.permissions
        if (!p.mediaImages || !p.allFiles || !p.contacts || !p.calendar || !p.notificationListener || !p.exactAlarms) {
            item {
                OneUiSectionLabel("FINISH SETUP")
                OneUiCardGroup {
                    if (!p.mediaImages || !p.contacts || !p.calendar) {
                        OneUiListRow(
                            title = "Allow Photos, Contacts & Calendar",
                            summary = "Tap to let System Intelligence index your library",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.CheckCircle), // ONEUI-FALLBACK
                            leadingCircleColor = c.accent,
                            showDivider = !p.allFiles || !p.notificationListener || !p.exactAlarms,
                            onClick = requestCorePermissions,
                        )
                    }
                    if (!p.allFiles) {
                        OneUiListRow(
                            title = "Allow All Files",
                            summary = "Needed to index your PDFs and documents",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.Description), // ONEUI-FALLBACK
                            leadingCircleColor = c.warning,
                            showDivider = !p.notificationListener || !p.exactAlarms,
                            onClick = { viewModel.openAllFilesPermissionSettings() },
                        )
                    }
                    if (!p.exactAlarms) {
                        OneUiListRow(
                            title = "Allow Alarms & reminders",
                            summary = "Lets System Intelligence schedule exact nighttime scans while charging",
                            leadingIcon = rememberVectorPainter(Icons.Rounded.NightsStay), // ONEUI-FALLBACK
                            leadingCircleColor = Color(0xFF5B63F6),
                            showDivider = !p.notificationListener,
                            onClick = { viewModel.openExactAlarmPermissionSettings() },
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
private fun PeopleTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors
    var renamingPerson by remember { mutableStateOf<PersonCluster?>(null) }
    var draftName by remember { mutableStateOf("") }
    var draftRelationship by remember { mutableStateOf("") }
    var showHiddenSection by remember { mutableStateOf(false) }

    OneUiHeroScaffold(
        title = "People",
        subtitle = if (state.people.isNotEmpty()) {
            "${state.people.size} recurring people in your photos & videos"
        } else {
            "Faces appearing across multiple days"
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
        // Dedicated People & Faces full-library indexing card with live progress bar
        item {
            OneUiCardGroup {
                val scanned = state.faceScannedMediaCount
                val total = state.totalFaceScanMediaCount
                val staticFrac = if (total > 0) (scanned.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                val activeFrac = if (state.progress.isRunning) state.progress.progressFraction else staticFrac
                val isComplete = total > 0 && scanned >= total && !state.progress.isRunning

                OneUiListRow(
                    title = when {
                        state.progress.isRunning -> "Indexing people in photos & videos"
                        isComplete -> "All photos & videos scanned"
                        else -> "Index all people in photos"
                    },
                    summary = when {
                        state.progress.isRunning -> {
                            val eta = state.progress.estimatedRemainingMs?.let { " • ~${IndexEstimator.formatDuration(it)} left" }.orEmpty()
                            "${state.progress.phase}$eta"
                        }
                        total > 0 -> "$scanned of $total photos & videos scanned"
                        else -> "Scan your entire photo & video library to group faces"
                    },
                    leadingIcon = rememberVectorPainter(Icons.Rounded.Face), // ONEUI-FALLBACK
                    leadingCircleColor = if (isComplete) c.positive else c.accent,
                    showDivider = false,
                )

                OneUiProgressBarSection(
                    progress = activeFrac,
                    leftLabel = if (state.progress.isRunning) "Scanning faces..." else "Face scan progress",
                    rightLabel = activeFrac?.let { "${(it * 100).toInt()}%" } ?: "...",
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
                            text = if (isComplete) "Scan New Photos" else "Index All People",
                            onClick = { viewModel.triggerManualIndex("faces_all") },
                        )
                    }
                }
            }
        }

        if (state.people.isEmpty()) {
            item {
                OneUiSectionLabel("RECURRING PEOPLE")
                OneUiCardGroup {
                    OneUiListRow(
                        title = "No recurring people yet",
                        summary = "People who appear in photos or videos across at least 2 different days will show up here automatically.",
                        showDivider = false,
                    )
                }
            }
        } else {
            val rows = state.people.chunked(3)
            items(rows.size) { rowIdx ->
                val rowPeople = rows[rowIdx]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowPeople.forEach { person ->
                        val bmp = remember(person.id, person.avatarPath) {
                            runCatching {
                                val f = File(person.avatarPath)
                                if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
                            }.getOrNull()
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clip(OneUiShapes.Card)
                                .background(c.surface)
                                .recoilClickable(RecoilKind.Card, OneUiShapes.Card) {
                                    viewModel.openPersonGallery(person)
                                }
                                .padding(horizontal = 8.dp, vertical = 14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(c.surfaceContainer),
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
                                    Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(34.dp)) // ONEUI-FALLBACK
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = person.name,
                                style = OneUi.type.body,
                                color = if (person.isNamed) c.onSurface else c.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = person.relationship.ifBlank { "${person.photoCount} items" },
                                style = OneUi.type.caption,
                                color = if (person.relationship.isNotBlank()) c.accent else c.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(c.surfaceContainer)
                                    .recoilClickable(RecoilKind.Button, CircleShape) {
                                        renamingPerson = person
                                        draftName = if (person.isNamed) person.name else ""
                                        draftRelationship = person.relationship
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = if (person.contactUri.isNotBlank()) "Linked" else "Name",
                                    style = OneUi.type.navLabel,
                                    color = if (person.contactUri.isNotBlank()) c.positive else c.onSurface,
                                )
                                Spacer(Modifier.width(3.dp))
                                Icon(Icons.Rounded.Edit, null, tint = c.onSurfaceVariant, modifier = Modifier.size(11.dp)) // ONEUI-FALLBACK
                            }
                        }
                    }
                    repeat(3 - rowPeople.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        if (state.hiddenPeople.isNotEmpty()) {
            item {
                OneUiSectionLabel("HIDDEN FACES")
                OneUiCardGroup {
                    OneUiListRow(
                        title = "Hidden people (${state.hiddenPeople.size})",
                        summary = if (showHiddenSection) "Tap to collapse" else "Tap to view or unhide hidden faces",
                        showDivider = showHiddenSection,
                        onClick = { showHiddenSection = !showHiddenSection },
                    )
                    if (showHiddenSection) {
                        state.hiddenPeople.forEachIndexed { idx, hidden ->
                            val bmp = remember(hidden.id, hidden.avatarPath) {
                                runCatching {
                                    val f = File(hidden.avatarPath)
                                    if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
                                }.getOrNull()
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(c.surfaceContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp,
                                            contentDescription = hidden.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(22.dp)) // ONEUI-FALLBACK
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = hidden.name,
                                        style = OneUi.type.listPrimary,
                                        color = c.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${hidden.photoCount} item(s)",
                                        style = OneUi.type.listSecondary,
                                        color = c.onSurfaceVariant,
                                    )
                                }
                                OneUiTextButton("Unhide") {
                                    viewModel.setPersonHidden(hidden.id, false)
                                }
                            }
                            if (idx != state.hiddenPeople.lastIndex) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .height(1.dp)
                                        .background(c.divider),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    renamingPerson?.let { person ->
        OneUiPersonEditDialog(
            person = person,
            contacts = state.contacts,
            onDismiss = { renamingPerson = null },
            onSave = { name, contactUri, rel ->
                viewModel.renamePerson(person.id, name, contactUri, rel)
                renamingPerson = null
            },
        )
    }
}

@Composable
private fun SearchTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    hasFloatingBottomBar: Boolean,
) {
    val c = OneUi.colors
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomChromeHeight = if (hasFloatingBottomBar) {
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
                        onRenamePerson = { id, name, contactUri, rel -> viewModel.renamePerson(id, name, contactUri, rel) },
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
                            SearchResultRow(
                                item = item,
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
            if (hasFloatingBottomBar) {
                Spacer(Modifier.height(OneUiDimens.BottomNavHeight + OneUiDimens.BottomNavOffset))
            } else {
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun ProposalsTab(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
) {
    val c = OneUi.colors
    var filter by rememberSaveable { mutableStateOf(ProposalStatus.PENDING) }
    val pendingCount = state.proposals.count { it.status == ProposalStatus.PENDING }
    val filtered = remember(state.proposals, filter) {
        state.proposals.filter { it.status == filter }
    }

    OneUiHeroScaffold(
        title = "Actions",
        subtitle = if (pendingCount > 0) "$pendingCount pending" else null,
        actions = listOf(
            OneUiAction(
                icon = rememberVectorPainter(Icons.Rounded.Refresh), // ONEUI-FALLBACK
                label = "Analyze",
                onClick = { viewModel.runQwenProposalScan() },
            ),
        ),
        upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
        hazeState = hazeState,
        bottomBar = bottomBar,
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProposalStatus.entries.forEach { st ->
                    val count = state.proposals.count { it.status == st }
                    OneUiChip(
                        text = "${st.label} ($count)",
                        selected = filter == st,
                        onClick = { filter = st },
                    )
                }
            }
        }

        if (state.isAnalyzingProposals) {
            item {
                OneUiCardGroup {
                    OneUiProgressBarSection(
                        progress = null,
                        leftLabel = "Analyzing…",
                        rightLabel = "",
                        modifier = Modifier.padding(16.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
            }
        } else if (state.proposalStatusMessage.isNotBlank()) {
            item {
                Text(
                    text = state.proposalStatusMessage,
                    style = OneUi.type.caption,
                    color = c.onSurfaceVariant,
                    modifier = Modifier.padding(start = 14.dp, bottom = 8.dp),
                )
            }
        }

        if (filtered.isEmpty()) {
            item {
                OneUiCardGroup {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = when (filter) {
                                ProposalStatus.PENDING -> "No pending suggestions"
                                ProposalStatus.APPROVED -> "No approved entries"
                                ProposalStatus.REJECTED -> "No dismissed entries"
                            },
                            style = OneUi.type.sectionHeader,
                            color = c.onSurface,
                        )
                        if (filter == ProposalStatus.PENDING) {
                            Spacer(Modifier.height(14.dp))
                            OneUiCapsuleButton(
                                text = if (state.isAnalyzingProposals) "Analyzing…" else "Scan now",
                                enabled = !state.isAnalyzingProposals,
                                onClick = { viewModel.runQwenProposalScan() },
                            )
                        }
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { proposal ->
                ProposalCard(
                    proposal = proposal,
                    onApprove = { viewModel.approveProposal(proposal) },
                    onDismiss = { viewModel.rejectProposal(proposal) },
                    onDelete = { viewModel.deleteProposal(proposal) },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun ProposalCard(
    proposal: ProposedAction,
    onApprove: () -> Unit,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = OneUi.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(OneUiShapes.Card)
            .background(c.surface)
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = proposal.kind.label,
                style = OneUi.type.sectionLabel,
                color = c.accent,
                modifier = Modifier.weight(1f),
            )
            if (proposal.dateTimeLabel.isNotBlank()) {
                Text(
                    text = proposal.dateTimeLabel,
                    style = OneUi.type.caption,
                    color = c.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(proposal.title, style = OneUi.type.sectionHeader, color = c.onSurface)
        if (proposal.location.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(proposal.location, style = OneUi.type.listSecondary, color = c.onSurfaceVariant)
        }
        if (proposal.notes.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = proposal.notes,
                style = OneUi.type.body,
                color = c.onSurfaceVariant,
                maxLines = if (proposal.kind == ProposedActionKind.NOTES_LIST) 6 else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (proposal.sourceTitle.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(proposal.sourceTitle, style = OneUi.type.caption, color = c.onSurfaceTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (proposal.status == ProposalStatus.PENDING) {
                OneUiTextButton("Dismiss", onClick = onDismiss)
                OneUiCapsuleButton(
                    text = when (proposal.kind) {
                        ProposedActionKind.CALENDAR -> "Add to Calendar"
                        ProposedActionKind.NOTES_LIST -> "Save to Samsung Notes"
                        ProposedActionKind.REMINDER -> "Add Reminder"
                    },
                    onClick = onApprove,
                )
            } else {
                OneUiTextButton("Remove", onClick = onDelete)
                if (proposal.status == ProposalStatus.REJECTED) {
                    OneUiCapsuleButton("Approve", onClick = onApprove)
                }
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
    subMenu: SiSettingsSubMenu,
    onSelectSubMenu: (SiSettingsSubMenu) -> Unit,
    viewModel: SystemIntelligenceViewModel,
    hazeState: HazeState,
    bottomBar: (@Composable (Modifier) -> Unit)?,
    onOpenDeveloperOptions: () -> Unit,
    onOpenApiKeys: () -> Unit,
    onOpenCloudModels: () -> Unit,
    onOpenAiPrivacy: () -> Unit,
) {
    val c = OneUi.colors
    val activeKeyCount = state.geminiKeys.count { it.enabled }
    val keysValue = when {
        state.geminiKeys.isEmpty() -> "Add key"
        activeKeyCount == 1 -> "1 active"
        else -> "$activeKeyCount active"
    }
    val modelDisplay = com.nessuno6.systemintelligence.npu.CloudGeminiBroker.displayNameFor(state.geminiModel)
    val thinking = state.thinkingLevels[state.geminiModel] ?: com.nessuno6.systemintelligence.npu.ThinkingLevel.AUTO
    val modelValue = if (thinking != com.nessuno6.systemintelligence.npu.ThinkingLevel.AUTO && !state.geminiModel.startsWith("gemma-")) {
        "$modelDisplay · ${thinking.label}"
    } else {
        modelDisplay
    }
    val backupStatusShort = when {
        state.isRunningCloudBackup -> "Backing up…"
        state.isRestoringCloudBackup -> "Restoring…"
        state.cloudBackupRemoteBytes > 0L -> com.nessuno6.systemintelligence.backup.EncryptedCloudBackupManager.formatBytes(state.cloudBackupRemoteBytes)
        state.cloudBackupSignedIn -> "Connected"
        else -> "Not set up"
    }

    if (subMenu == SiSettingsSubMenu.NONE) {
        OneUiHeroScaffold(
            title = "Settings",
            subtitle = "Version ${BuildConfig.VERSION_NAME}",
            actions = emptyList(),
            upIcon = rememberVectorPainter(Icons.Rounded.KeyboardArrowUp), // ONEUI-FALLBACK
            hazeState = hazeState,
            bottomBar = bottomBar,
        ) {
            item {
                OneUiCardGroup {
                    OneUiListRow(
                        title = "AI & models",
                        summary = "$modelDisplay · $keysValue · On-device LLM",
                        leadingIcon = rememberVectorPainter(Icons.Rounded.AutoAwesome), // ONEUI-FALLBACK
                        showDivider = true,
                        onClick = { onSelectSubMenu(SiSettingsSubMenu.AI_MODELS) },
                    )
                    OneUiListRow(
                        title = "Connected accounts",
                        summary = state.connectedAccounts.settingsSummary(),
                        leadingIcon = rememberVectorPainter(Icons.Rounded.Link), // ONEUI-FALLBACK
                        showDivider = true,
                        onClick = { onSelectSubMenu(SiSettingsSubMenu.CONNECTED_ACCOUNTS) },
                    )
                    OneUiListRow(
                        title = "Cloud backup",
                        summary = "Google Drive · $backupStatusShort",
                        leadingIcon = rememberVectorPainter(Icons.Rounded.CloudDone), // ONEUI-FALLBACK
                        showDivider = true,
                        onClick = { onSelectSubMenu(SiSettingsSubMenu.CLOUD_BACKUP) },
                    )
                    OneUiListRow(
                        title = "Nighttime schedule",
                        summary = "Index while charging · ${NighttimeScheduler.formatWindow(state.nightStartHour, state.nightEndHour)}",
                        leadingIcon = rememberVectorPainter(Icons.Rounded.NightsStay), // ONEUI-FALLBACK
                        showDivider = false,
                        onClick = { onSelectSubMenu(SiSettingsSubMenu.SCHEDULE) },
                    )
                }
            }
            item {
                OneUiCardGroup {
                    OneUiListRow(
                        title = "Security & privacy",
                        summary = buildString {
                            append(if (state.appLockEnabled) "App Lock on" else "App Lock off")
                            append(" · ")
                            append(if (state.screenPrivacyLock) "Screenshots blocked" else "Screenshots allowed")
                        },
                        leadingIcon = rememberVectorPainter(Icons.Rounded.Security), // ONEUI-FALLBACK
                        showDivider = true,
                        onClick = { onSelectSubMenu(SiSettingsSubMenu.SECURITY) },
                    )
                    OneUiListRow(
                        title = "About & updates",
                        summary = state.updateCheckMessage.ifBlank { "Version ${BuildConfig.VERSION_NAME} · Developer options" },
                        leadingIcon = rememberVectorPainter(Icons.Rounded.Info), // ONEUI-FALLBACK
                        showDivider = false,
                        onClick = { onSelectSubMenu(SiSettingsSubMenu.ABOUT) },
                    )
                }
            }
        }
        return
    }

    // Sub-menu page with clean top-left Back button + compact One UI title
    val activityCtx = LocalContext.current
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .recoilClickable(RecoilKind.Button, CircleShape) {
                        onSelectSubMenu(SiSettingsSubMenu.NONE)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack, // ONEUI-FALLBACK
                    contentDescription = "Back",
                    tint = c.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = subMenu.title,
                style = OneUi.type.toolbarTitle,
                color = c.onSurface,
            )
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .hazeSource(hazeState),
            contentPadding = PaddingValues(
                start = OneUiDimens.PageMargin,
                end = OneUiDimens.PageMargin,
                top = 4.dp,
                bottom = navBottom + (if (bottomBar != null) OneUiDimens.BottomNavHeight + 28.dp else 24.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (subMenu) {
                SiSettingsSubMenu.NONE -> Unit

                SiSettingsSubMenu.AI_MODELS -> {
                    item {
                        OneUiSectionLabel("CLOUD AI")
                        OneUiCardGroup {
                            OneUiListRow(
                                title = "Gemini API keys",
                                value = keysValue,
                                showDivider = true,
                                onClick = onOpenApiKeys,
                            )
                            OneUiListRow(
                                title = "Model & thinking",
                                value = modelValue,
                                showDivider = true,
                                onClick = onOpenCloudModels,
                            )
                            OneUiListRow(
                                title = "AI privacy & API scope",
                                value = state.aiPrivacyMode.label,
                                summary = if (!state.allowCalendarInCloud) "Calendar stays strictly on-device" else "Scoped calendar matching active",
                                showDivider = false,
                                onClick = onOpenAiPrivacy,
                            )
                        }
                    }
                    item {
                        OneUiSectionLabel("ON-DEVICE MODELS")
                        OneUiCardGroup {
                            val llm = state.localLlm
                            val spec = LocalLlmManager.OVERNIGHT_MODEL
                            val downloaded = spec.id in llm.downloadedIds
                            val downloading = llm.downloadingModelId == spec.id
                            OneUiListRow(
                                title = spec.name,
                                value = when {
                                    downloading -> "${(llm.downloadProgress * 100).toInt()}%"
                                    downloaded -> "Ready • ${spec.approxSizeLabel}"
                                    else -> spec.approxSizeLabel
                                },
                                showDivider = true,
                                onClick = {
                                    if (!downloaded && !downloading) viewModel.downloadLocalLlm(spec)
                                },
                                trailing = {
                                    when {
                                        downloading -> OneUiTextButton("Cancel") { viewModel.cancelLocalLlmDownload() }
                                        downloaded -> OneUiTextButton("Remove") { viewModel.deleteLocalLlm(spec) }
                                        else -> OneUiTextButton("Download") { viewModel.downloadLocalLlm(spec) }
                                    }
                                },
                            )
                            if (downloading) {
                                OneUiProgressBarSection(
                                    progress = llm.downloadProgress,
                                    leftLabel = "Downloading ${spec.name}",
                                    rightLabel = "${(llm.downloadProgress * 100).toInt()}%",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            val visionSpec = LocalLlmManager.VISION_MODEL
                            val visionDownloaded = visionSpec.id in llm.downloadedIds
                            val visionDownloading = llm.downloadingModelId == visionSpec.id
                            OneUiListRow(
                                title = visionSpec.name,
                                value = when {
                                    visionDownloading -> "${(llm.downloadProgress * 100).toInt()}%"
                                    visionDownloaded -> "Ready • ${visionSpec.approxSizeLabel}"
                                    else -> visionSpec.approxSizeLabel
                                },
                                summary = "Describes photos, charts & UI before Qwen 3.5 4B summarises",
                                showDivider = true,
                                onClick = {
                                    if (!visionDownloaded && !visionDownloading) viewModel.downloadLocalLlm(visionSpec)
                                },
                                trailing = {
                                    when {
                                        visionDownloading -> OneUiTextButton("Cancel") { viewModel.cancelLocalLlmDownload() }
                                        visionDownloaded -> OneUiTextButton("Remove") { viewModel.deleteLocalLlm(visionSpec) }
                                        else -> OneUiTextButton("Download") { viewModel.downloadLocalLlm(visionSpec) }
                                    }
                                },
                            )
                            if (visionDownloading) {
                                OneUiProgressBarSection(
                                    progress = llm.downloadProgress,
                                    leftLabel = "Downloading ${visionSpec.name}",
                                    rightLabel = "${(llm.downloadProgress * 100).toInt()}%",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            val ocrState by PpOcrV5Engine.state.collectAsStateWithLifecycle()
                            val ocrScope = rememberCoroutineScope()
                            val ocrCtx = LocalContext.current
                            LaunchedEffect(Unit) {
                                PpOcrV5Engine.refreshState(ocrCtx)
                            }
                            OneUiListRow(
                                title = "PP-OCRv5 (High-Res OCR · IT/EN)",
                                value = when {
                                    ocrState.isDownloading -> "${(ocrState.downloadProgress * 100).toInt()}%"
                                    ocrState.downloaded -> "Ready • 13 MB"
                                    else -> "13 MB"
                                },
                                summary = "Tiled high-resolution screenshot & receipt text extraction",
                                showDivider = true,
                                onClick = {
                                    if (!ocrState.downloaded && !ocrState.isDownloading) {
                                        ocrScope.launch { PpOcrV5Engine.ensureDownloaded(ocrCtx) }
                                    }
                                },
                                trailing = {
                                    when {
                                        ocrState.isDownloading -> Unit
                                        ocrState.downloaded -> OneUiTextButton("Remove") {
                                            PpOcrV5Engine.deleteModel(ocrCtx)
                                        }
                                        else -> OneUiTextButton("Download") {
                                            ocrScope.launch { PpOcrV5Engine.ensureDownloaded(ocrCtx) }
                                        }
                                    }
                                },
                            )
                            if (ocrState.isDownloading) {
                                OneUiProgressBarSection(
                                    progress = ocrState.downloadProgress,
                                    leftLabel = ocrState.statusMessage.ifBlank { "Downloading PP-OCRv5…" },
                                    rightLabel = "${(ocrState.downloadProgress * 100).toInt()}%",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            val whisper by WhisperOnDeviceTranscriber.state.collectAsStateWithLifecycle()
                            val whisperScope = rememberCoroutineScope()
                            val whisperCtx = LocalContext.current
                            LaunchedEffect(Unit) {
                                WhisperOnDeviceTranscriber.refreshState(whisperCtx)
                            }
                            OneUiListRow(
                                title = "Whisper Base (Voice · IT/EN)",
                                value = when {
                                    whisper.isDownloading -> "${(whisper.downloadProgress * 100).toInt()}%"
                                    whisper.downloaded -> "Ready • 130 MB"
                                    else -> "130 MB"
                                },
                                summary = "Lightweight on-device transcription before peer offload",
                                showDivider = true,
                                onClick = {
                                    if (!whisper.downloaded && !whisper.isDownloading) {
                                        whisperScope.launch { WhisperOnDeviceTranscriber.ensureDownloaded(whisperCtx) }
                                    }
                                },
                                trailing = {
                                    when {
                                        whisper.isDownloading -> Unit
                                        whisper.downloaded -> OneUiTextButton("Remove") {
                                            WhisperOnDeviceTranscriber.deleteModel(whisperCtx)
                                        }
                                        else -> OneUiTextButton("Download") {
                                            whisperScope.launch { WhisperOnDeviceTranscriber.ensureDownloaded(whisperCtx) }
                                        }
                                    }
                                },
                            )
                            if (whisper.isDownloading) {
                                OneUiProgressBarSection(
                                    progress = whisper.downloadProgress,
                                    leftLabel = whisper.statusMessage.ifBlank { "Downloading Whisper Base…" },
                                    rightLabel = "${(whisper.downloadProgress * 100).toInt()}%",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            val personalGguf = state.personalReplyGguf
                            val ggufPickerLauncher = rememberLauncherForActivityResult(
                                ActivityResultContracts.OpenDocument(),
                            ) { uri ->
                                if (uri != null) {
                                    viewModel.importPersonalReplyGguf(uri)
                                }
                            }
                            val ggufValue = when {
                                personalGguf.isImporting -> "${(personalGguf.importProgress * 100).toInt()}%"
                                personalGguf.installed -> {
                                    val sz = PersonalReplyGgufEngine.formatSizeLabel(personalGguf.sizeBytes)
                                    val stateTag = if (personalGguf.enabled) "Ready" else "Paused"
                                    "$stateTag • $sz"
                                }
                                else -> "Optional"
                            }
                            val ggufSummary = when {
                                personalGguf.isImporting && personalGguf.statusMessage.isNotBlank() -> personalGguf.statusMessage
                                personalGguf.installed -> "${personalGguf.fileName} · Local GGUF for OpenNudge replies (tap to replace)"
                                personalGguf.statusMessage.isNotBlank() -> personalGguf.statusMessage
                                else -> "Select a local .gguf file for OpenNudge keyboard replies"
                            }
                            OneUiListRow(
                                title = "Personal Smart-Reply (GGUF)",
                                value = ggufValue,
                                summary = ggufSummary,
                                showDivider = true,
                                onClick = {
                                    if (!personalGguf.isImporting) {
                                        ggufPickerLauncher.launch(arrayOf("*/*"))
                                    }
                                },
                                trailing = {
                                    when {
                                        personalGguf.isImporting -> Unit
                                        personalGguf.installed -> OneUiTextButton("Remove") {
                                            viewModel.removePersonalReplyGguf()
                                        }
                                        else -> OneUiTextButton("Select file") {
                                            ggufPickerLauncher.launch(arrayOf("*/*"))
                                        }
                                    }
                                },
                            )
                            if (personalGguf.isImporting) {
                                OneUiProgressBarSection(
                                    progress = personalGguf.importProgress,
                                    leftLabel = personalGguf.statusMessage.ifBlank { "Importing personal GGUF…" },
                                    rightLabel = "${(personalGguf.importProgress * 100).toInt()}%",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            if (personalGguf.installed) {
                                ToggleRow(
                                    title = "Use personal model for keyboard replies",
                                    summary = "Runs locally via llama.cpp for OpenNudge; falls back to AICore when off",
                                    checked = personalGguf.enabled,
                                    showDivider = true,
                                ) {
                                    viewModel.setPersonalReplyGgufEnabled(it)
                                }
                            }
                            val aiCore = state.aiCorePrompt
                            OneUiListRow(
                                title = "Fallback (AICore)",
                                value = aiCore.label,
                                showDivider = true,
                                onClick = if (aiCore.isDownloadable) {
                                    { viewModel.downloadAiCorePromptModel() }
                                } else {
                                    null
                                },
                                trailing = if (aiCore.isDownloadable) {
                                    { OneUiTextButton("Download") { viewModel.downloadAiCorePromptModel() } }
                                } else {
                                    null
                                },
                            )
                            ToggleRow(
                                title = "GPU acceleration",
                                summary = null,
                                checked = llm.useGpu,
                                showDivider = false,
                            ) {
                                viewModel.setLocalLlmUseGpu(it)
                            }
                        }
                    }
                }

                SiSettingsSubMenu.CONNECTED_ACCOUNTS -> {
                    connectedAccountsSubMenuItems(
                        state = state,
                        onSignInYouTube = viewModel::signInYouTubeAccount,
                        onSyncYouTube = viewModel::signInYouTubeAccount,
                        onDisconnectYouTube = viewModel::disconnectYouTubeAccount,
                        onAddYouTubeChannel = viewModel::addYouTubeChannel,
                        onRemoveYouTubeChannel = viewModel::removeYouTubeChannel,
                        onSaveSpotifyClientId = viewModel::setSpotifyClientId,
                        onSignInSpotify = { id -> viewModel.signInSpotifyAccount(activityCtx, id) },
                        onDisconnectSpotify = viewModel::disconnectSpotifyAccount,
                        onAddSpotifyArtist = viewModel::addSpotifyArtist,
                        onRemoveSpotifyArtist = viewModel::removeSpotifyArtist,
                        onAddSpotifyPlaylist = viewModel::addSpotifyPlaylist,
                        onRemoveSpotifyPlaylist = viewModel::removeSpotifyPlaylist,
                    )
                }

                SiSettingsSubMenu.CLOUD_BACKUP -> {
                    cloudBackupSubMenuItems(
                        state = state,
                        onSignInGoogle = viewModel::signInGoogleDriveBackup,
                        onDisconnectGoogle = viewModel::disconnectGoogleDriveBackup,
                        onToggleAutoBackup = viewModel::setCloudBackupEnabled,
                        onSavePassphrase = viewModel::saveCloudBackupPassphrase,
                        onBackupNow = viewModel::triggerCloudBackupNow,
                        onRestoreNow = viewModel::triggerCloudRestore,
                    )
                }

                SiSettingsSubMenu.SCHEDULE -> {
                    item {
                        OneUiSectionLabel("INDEX WHILE CHARGING")
                        val windows = listOf(21 to 6, 22 to 7, 23 to 7, 0 to 6)
                        OneUiCardGroup {
                            windows.forEachIndexed { idx, (s, e) ->
                                SiSettingsRadioRow(
                                    title = NighttimeScheduler.formatWindow(s, e),
                                    selected = state.nightStartHour == s && state.nightEndHour == e,
                                    showDivider = idx < windows.lastIndex,
                                    onClick = { viewModel.updateNightWindow(s, e) },
                                )
                            }
                        }
                    }
                    item {
                        OneUiSectionLabel("PERMISSIONS")
                        OneUiCardGroup {
                            OneUiListRow(
                                title = "Alarms & reminders",
                                value = if (state.permissions.exactAlarms) "Allowed" else "Allow",
                                summary = "Allows exact wake-up at the start of your nighttime window",
                                showDivider = false,
                                onClick = { viewModel.openExactAlarmPermissionSettings() },
                            )
                        }
                    }
                }

                SiSettingsSubMenu.SECURITY -> {
                    item {
                        OneUiSectionLabel("SECURITY")
                        OneUiCardGroup {
                            ToggleRow(
                                title = "App Lock",
                                summary = null,
                                checked = state.appLockEnabled,
                            ) {
                                viewModel.setSourceEnabled("app_lock", it)
                            }
                            ToggleRow(
                                title = "Block screenshots",
                                summary = null,
                                checked = state.screenPrivacyLock,
                                showDivider = false,
                            ) {
                                viewModel.setSourceEnabled("screen_privacy", it)
                            }
                        }
                    }
                }

                SiSettingsSubMenu.ABOUT -> {
                    item {
                        OneUiSectionLabel("UPDATES")
                        OneUiCardGroup {
                            OneUiListRow(
                                title = "Software update",
                                value = state.updateCheckMessage.ifBlank { "Version ${BuildConfig.VERSION_NAME}" },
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
                                showDivider = false,
                                onClick = onOpenDeveloperOptions,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SiSettingsRadioRow(
    title: String,
    selected: Boolean,
    showDivider: Boolean = true,
    onClick: () -> Unit,
) {
    val c = OneUi.colors
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OneUiDimens.ListRowSingle)
                .recoilClickable(RecoilKind.List, androidx.compose.ui.graphics.RectangleShape, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .border(
                        width = if (selected) 2.dp else 1.5.dp,
                        color = if (selected) c.accent else c.onSurfaceTertiary,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(c.accent),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Text(title, style = OneUi.type.listPrimary, color = c.onSurface)
        }
        if (showDivider) {
            androidx.compose.material3.HorizontalDivider(
                modifier = Modifier.padding(start = 50.dp, end = 16.dp),
                thickness = 0.5.dp,
                color = c.divider,
            )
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
    onRenamePerson: (Long, String, String, String?) -> Unit,
) {
    val c = OneUi.colors
    var renamingPerson by remember { mutableStateOf<PersonCluster?>(null) }
    var draftName by remember { mutableStateOf("") }
    var draftRelationship by remember { mutableStateOf("") }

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
                                    draftRelationship = person.relationship
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = when {
                                    person.relationship.isNotBlank() -> person.relationship
                                    person.contactUri.isNotBlank() -> "${person.photoCount} • Linked"
                                    else -> "${person.photoCount} • Name"
                                },
                                style = OneUi.type.navLabel,
                                color = if (person.relationship.isNotBlank() || person.contactUri.isNotBlank()) c.positive else c.onSurfaceVariant,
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
        OneUiPersonEditDialog(
            person = person,
            contacts = contacts,
            onDismiss = { renamingPerson = null },
            onSave = { name, contactUri, rel ->
                onRenamePerson(person.id, name, contactUri, rel)
                renamingPerson = null
            },
        )
    }
}

private val RELATIONSHIP_PRESETS = listOf(
    "Me", "Partner", "Mom", "Dad", "Brother", "Sister", "Son", "Daughter", "Friend", "Family", "Colleague",
)

@Composable
private fun RenameAndLinkPersonDialog(
    person: PersonCluster,
    contacts: List<IndexedItem>,
    draftName: String,
    onDraftNameChange: (String) -> Unit,
    draftRelationship: String,
    onDraftRelationshipChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (name: String, contactUri: String, relationship: String) -> Unit,
) {
    val c = OneUi.colors
    val filteredContacts = remember(draftName, contacts) {
        val q = draftName.trim()
        if (q.isEmpty()) contacts.take(10)
        else contacts.filter { it.title.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true) }.take(10)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = OneUiShapes.Panel,
        title = {
            Text("Name, relationship & contact", style = OneUi.type.sectionHeader, color = c.onSurface)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${person.photoCount} item(s) across ${person.distinctDays} day(s). Using the same name or contact as another person merges their photos.",
                    style = OneUi.type.listSecondary,
                    color = c.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = draftName,
                    onValueChange = onDraftNameChange,
                    singleLine = true,
                    placeholder = { Text("Type name or search contacts...") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Relationship", style = OneUi.type.caption, color = c.onSurfaceVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OneUiChip("None", draftRelationship.isBlank()) { onDraftRelationshipChange("") }
                    RELATIONSHIP_PRESETS.forEach { preset ->
                        OneUiChip(
                            text = preset,
                            selected = draftRelationship.equals(preset, ignoreCase = true),
                        ) { onDraftRelationshipChange(preset) }
                    }
                }
                if (filteredContacts.isNotEmpty()) {
                    Text("Link a contact", style = OneUi.type.caption, color = c.onSurfaceVariant)
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp),
                    ) {
                        items(filteredContacts, key = { it.id }) { contact ->
                            OneUiListRow(
                                title = contact.title,
                                summary = contact.subtitle.takeIf { it.isNotBlank() },
                                showDivider = true,
                                onClick = {
                                    onSave(contact.title, contact.uri, draftRelationship)
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            OneUiTextButton("Save") {
                if (draftName.isNotBlank() || draftRelationship.isNotBlank()) {
                    onSave(draftName, "", draftRelationship)
                } else {
                    onDismiss()
                }
            }
        },
        dismissButton = {
            OneUiTextButton("Cancel", onClick = onDismiss)
        },
    )
}

@Composable
private fun EasySourceRow(
    title: String,
    count: Int,
    icon: androidx.compose.ui.graphics.painter.Painter,
    circleColor: Color,
    checked: Boolean,
    showDivider: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = OneUi.colors
    OneUiListRow(
        title = title,
        summary = "$count indexed",
        leadingIcon = icon,
        leadingCircleColor = circleColor,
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

@Composable
private fun SearchResultRow(
    item: IndexedItem,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val c = OneUi.colors
    val context = LocalContext.current
    var thumb by remember(item.id, item.uri) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.id, item.uri, item.type) {
        thumb = when (item.type) {
            IndexedType.PHOTO -> loadSmallPhotoThumb(context, item.uri)
            IndexedType.VIDEO -> loadSmallVideoThumb(context, item.uri)
            IndexedType.APP -> loadSmallAppIcon(context, item.path)
            else -> null
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OneUiDimens.ListRowDouble)
                .recoilClickable(RecoilKind.List, androidx.compose.ui.graphics.RectangleShape, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(if (item.type == IndexedType.PHOTO || item.type == IndexedType.VIDEO) OneUiShapes.Thumb else CircleShape)
                    .background(
                        when (item.type) {
                            IndexedType.PHOTO, IndexedType.VIDEO, IndexedType.APP -> c.surfaceContainer
                            IndexedType.FILE -> Color(0xFF25B871)
                            IndexedType.CONTACT -> Color(0xFF0EA5E9)
                            IndexedType.CALENDAR -> Color(0xFFE8453C)
                            IndexedType.NOTIFICATION -> Color(0xFFF59E1B)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val img = thumb
                if (img != null) {
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (item.type == IndexedType.VIDEO) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(Color(0x99000000)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(12.dp)) // ONEUI-FALLBACK
                        }
                    }
                } else {
                    val fallbackIcon = when (item.type) {
                        IndexedType.PHOTO -> Icons.Rounded.PhotoLibrary // ONEUI-FALLBACK
                        IndexedType.VIDEO -> Icons.Rounded.VideoLibrary // ONEUI-FALLBACK
                        IndexedType.FILE -> Icons.Rounded.Description // ONEUI-FALLBACK
                        IndexedType.APP -> Icons.Rounded.Apps // ONEUI-FALLBACK
                        IndexedType.CALENDAR -> Icons.Rounded.CalendarMonth // ONEUI-FALLBACK
                        IndexedType.NOTIFICATION -> Icons.Rounded.Notifications // ONEUI-FALLBACK
                        IndexedType.CONTACT -> Icons.Rounded.Face // ONEUI-FALLBACK
                    }
                    Icon(
                        fallbackIcon,
                        null,
                        tint = if (item.type == IndexedType.PHOTO || item.type == IndexedType.VIDEO || item.type == IndexedType.APP) {
                            c.onSurfaceVariant
                        } else {
                            Color.White
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = OneUi.type.listPrimary,
                    color = c.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val desc = item.shortDescription.ifBlank { item.subtitle }
                if (desc.isNotBlank()) {
                    Text(
                        text = desc,
                        style = OneUi.type.listSecondary,
                        color = c.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (showDivider) {
            androidx.compose.material3.HorizontalDivider(
                Modifier.padding(start = 70.dp, end = 16.dp),
                thickness = 0.5.dp,
                color = c.divider,
            )
        }
    }
}

private suspend fun loadSmallPhotoThumb(context: Context, uriStr: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            com.nessuno6.systemintelligence.indexer.FaceIndexer
                .decodeUprightBitmap(context, Uri.parse(uriStr), 128)
                ?.asImageBitmap()
        }.getOrNull()
    }

private suspend fun loadSmallVideoThumb(context: Context, uriStr: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(uriStr))
                val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@runCatching null
                val scaled = Bitmap.createScaledBitmap(frame, 128, 128, true)
                if (scaled !== frame && !frame.isRecycled) frame.recycle()
                scaled.asImageBitmap()
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
    }

private suspend fun loadSmallAppIcon(context: Context, pkg: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(pkg)
            drawable.toBitmap(width = 96, height = 96).asImageBitmap()
        }.getOrNull()
    }

@Composable
private fun ToggleRow(
    title: String,
    summary: String? = null,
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
