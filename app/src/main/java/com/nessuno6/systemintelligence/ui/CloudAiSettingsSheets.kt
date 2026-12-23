package com.nessuno6.systemintelligence.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nessuno6.systemintelligence.npu.AiPrivacyMode
import com.nessuno6.systemintelligence.npu.CloudGeminiBroker
import com.nessuno6.systemintelligence.npu.ThinkingLevel
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiCardGroup
import com.nessuno6.systemintelligence.oneui.OneUiDuration
import com.nessuno6.systemintelligence.oneui.OneUiEasing
import com.nessuno6.systemintelligence.oneui.OneUiListRow
import com.nessuno6.systemintelligence.oneui.OneUiSectionLabel
import com.nessuno6.systemintelligence.oneui.OneUiShapes
import com.nessuno6.systemintelligence.oneui.OneUiTextButton
import com.nessuno6.systemintelligence.oneui.RecoilKind
import com.nessuno6.systemintelligence.oneui.recoilClickable

@Composable
private fun OneUiSheetFrame(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val c = OneUi.colors
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 12.dp)
                .navigationBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 540.dp)
                    .fillMaxWidth()
                    .clip(OneUiShapes.Panel)
                    .background(c.surface)
                    .border(1.dp, c.divider, OneUiShapes.Panel)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainerHigh),
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = OneUi.type.sectionHeader,
                        color = c.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (trailing != null) {
                        trailing()
                        Spacer(Modifier.width(6.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(c.surfaceContainer)
                            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close, // ONEUI-FALLBACK
                            contentDescription = "Close",
                            tint = c.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

@Composable
fun CloudApiKeysSheet(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    onDismiss: () -> Unit,
) {
    val c = OneUi.colors
    var addingKey by rememberSaveable { mutableStateOf(false) }
    var label by rememberSaveable { mutableStateOf("") }
    var apiKey by rememberSaveable { mutableStateOf("") }

    OneUiSheetFrame(
        title = if (addingKey) "Add Gemini API key" else "Gemini API keys",
        trailing = if (!addingKey) {
            { OneUiTextButton("Add") { addingKey = true } }
        } else {
            null
        },
        onDismiss = onDismiss,
    ) {
        if (addingKey) {
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text("Name") },
                singleLine = true,
                shape = OneUiShapes.TileSmall,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.divider),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                shape = OneUiShapes.TileSmall,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.divider),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OneUiCapsuleButton("Cancel") { addingKey = false }
                Spacer(Modifier.width(10.dp))
                OneUiCapsuleButton(
                    text = "Save",
                    enabled = apiKey.trim().length >= 16,
                    onClick = {
                        viewModel.addGeminiApiKey(label, apiKey)
                        label = ""
                        apiKey = ""
                        addingKey = false
                    },
                )
            }
        } else {
            if (state.cloudAiMessage.isNotBlank()) {
                Text(
                    text = state.cloudAiMessage,
                    style = OneUi.type.caption,
                    color = c.accent,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                OneUiCardGroup {
                    if (state.geminiKeys.isEmpty()) {
                        OneUiListRow(
                            title = "No API keys",
                            value = "Tap to add",
                            summary = "Encrypted with Android Keystore and shared securely with approved companion apps",
                            showDivider = false,
                            onClick = { addingKey = true },
                        )
                    } else {
                        state.geminiKeys.forEachIndexed { idx, entry ->
                            val summaryText = when {
                                state.testingKeyId == entry.id -> "Checking…"
                                entry.lastError.isNotBlank() -> entry.lastError
                                else -> entry.maskedKey()
                            }
                            OneUiListRow(
                                title = entry.label,
                                value = when {
                                    !entry.enabled -> "Off"
                                    entry.lastError.isNotBlank() -> "Error"
                                    else -> "Active"
                                },
                                summary = summaryText,
                                showDivider = idx < state.geminiKeys.lastIndex,
                                onClick = { viewModel.toggleGeminiApiKey(entry.id, !entry.enabled) },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (state.testingKeyId == entry.id) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        } else {
                                            OneUiTextButton("Test") { viewModel.testGeminiApiKey(entry.id) }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .recoilClickable(RecoilKind.Button, CircleShape) {
                                                    viewModel.deleteGeminiApiKey(entry.id)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline, // ONEUI-FALLBACK
                                                contentDescription = "Delete",
                                                tint = c.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Keys never leave System Intelligence. Companion apps like My Collection call Gemini through this encrypted vault.",
                style = OneUi.type.caption,
                color = c.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun CloudModelSelectorSheet(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    onDismiss: () -> Unit,
) {
    val c = OneUi.colors
    var showAllModels by rememberSaveable { mutableStateOf(false) }
    var showCustomInput by rememberSaveable { mutableStateOf(false) }

    val selectedModelId = state.geminiModel
    val featured = remember { CloudGeminiBroker.MODEL_CATALOG.take(6) }
    val catalogOpt = remember(selectedModelId) {
        CloudGeminiBroker.MODEL_CATALOG.firstOrNull { it.id == selectedModelId }
    }
    val supportsThinking = catalogOpt?.supportsThinking ?: !selectedModelId.startsWith("gemma-", ignoreCase = true)
    val supportsMinimal = catalogOpt?.supportsMinimal
        ?: (selectedModelId.contains("flash-lite", true) || selectedModelId.contains("3.6-flash", true) || selectedModelId.contains("3-flash", true))
    val supportsXHigh = catalogOpt?.supportsXHigh
        ?: (selectedModelId.contains("helium", true) || selectedModelId.contains("neon", true) || selectedModelId.contains("hydrogen", true))
    val thinkingOptions = remember(supportsMinimal, supportsXHigh) {
        ThinkingLevel.entries.filter { lvl ->
            (lvl != ThinkingLevel.MINIMAL || supportsMinimal) &&
                (lvl != ThinkingLevel.XHIGH || supportsXHigh)
        }
    }
    val currentThinking = state.thinkingLevels[selectedModelId] ?: catalogOpt?.defaultThinking ?: ThinkingLevel.AUTO

    OneUiSheetFrame(
        title = if (showAllModels) "All cloud models" else "Cloud model",
        trailing = if (showAllModels) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.isLoadingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        OneUiTextButton("Refresh") { viewModel.refreshAvailableModels() }
                    }
                    OneUiTextButton("Custom") { showCustomInput = true }
                }
            }
        } else {
            null
        },
        onDismiss = onDismiss,
    ) {
        if (showCustomInput) {
            var draftId by rememberSaveable { mutableStateOf(selectedModelId) }
            OutlinedTextField(
                value = draftId,
                onValueChange = { draftId = it },
                label = { Text("Model ID") },
                singleLine = true,
                shape = OneUiShapes.TileSmall,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.divider),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OneUiCapsuleButton("Back") { showCustomInput = false }
                Spacer(Modifier.width(8.dp))
                OneUiCapsuleButton(
                    text = "Use",
                    enabled = draftId.isNotBlank(),
                    onClick = {
                        viewModel.setGeminiModel(draftId.trim())
                        showCustomInput = false
                    },
                )
            }
        } else if (showAllModels) {
            val allIds = remember(state.availableModels) {
                (featured.map { it.id } + state.availableModels).distinct()
            }
            Column(
                modifier = Modifier
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                OneUiCardGroup {
                    allIds.forEachIndexed { idx, id ->
                        val label = CloudGeminiBroker.displayNameFor(id)
                        val isSelected = selectedModelId == id
                        OneUiListRow(
                            title = label,
                            summary = if (label != id) id else null,
                            value = if (isSelected) "Active" else null,
                            showDivider = idx < allIds.lastIndex,
                            onClick = { viewModel.setGeminiModel(id) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                OneUiTextButton("Back") { showAllModels = false }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                featured.chunked(2).forEach { rowModels ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowModels.forEach { m ->
                            val selected = selectedModelId == m.id
                            SiModelTileCard(
                                title = m.displayName.removePrefix("Gemini ").removePrefix("4 "),
                                tier = m.tier,
                                selected = selected,
                                modifier = Modifier.weight(1f),
                                onClick = { viewModel.setGeminiModel(m.id) },
                            )
                        }
                    }
                }
            }

            if (featured.none { it.id == selectedModelId }) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(OneUiShapes.TileSmall)
                        .background(c.accent.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = selectedModelId,
                        style = OneUi.type.body.copy(fontWeight = FontWeight.SemiBold),
                        color = c.accent,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.Rounded.Check, // ONEUI-FALLBACK
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (!showCustomInput && supportsThinking) {
            Spacer(Modifier.height(16.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Thinking", style = OneUi.type.sectionLabel, color = c.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(currentThinking.label, style = OneUi.type.sectionLabel, color = c.accent)
            }
            Spacer(Modifier.height(8.dp))
            SiSegmentedThinkingBar(
                levels = thinkingOptions,
                selected = currentThinking,
                onSelect = { lvl -> viewModel.setThinkingLevel(selectedModelId, lvl) },
            )
        }

        if (!showCustomInput && !showAllModels) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OneUiTextButton("More models") { showAllModels = true }
                OneUiCapsuleButton("Done", onClick = onDismiss)
            }
        }
    }
}

@Composable
private fun SiModelTileCard(
    title: String,
    tier: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = OneUi.colors
    val bg by animateColorAsState(
        targetValue = if (selected) c.accent.copy(alpha = 0.13f) else c.background,
        animationSpec = tween(OneUiDuration.Short, easing = OneUiEasing.Default),
        label = "si_model_tile_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) c.accent else Color.Transparent,
        animationSpec = tween(OneUiDuration.Short, easing = OneUiEasing.Default),
        label = "si_model_tile_border",
    )
    Row(
        modifier = modifier
            .clip(OneUiShapes.TileSmall)
            .background(bg)
            .border(1.5.dp, borderColor, OneUiShapes.TileSmall)
            .recoilClickable(RecoilKind.Card, OneUiShapes.TileSmall, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = OneUi.type.body.copy(fontWeight = FontWeight.SemiBold),
                color = if (selected) c.accent else c.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(text = tier, style = OneUi.type.caption, color = c.onSurfaceVariant, maxLines = 1)
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check, // ONEUI-FALLBACK
                contentDescription = "Selected",
                tint = c.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SiSegmentedThinkingBar(
    levels: List<ThinkingLevel>,
    selected: ThinkingLevel,
    onSelect: (ThinkingLevel) -> Unit,
) {
    val c = OneUi.colors
    val selectedIndex = levels.indexOf(selected).coerceAtLeast(0)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(CircleShape)
            .background(c.background)
            .padding(4.dp),
    ) {
        val segWidth = maxWidth / levels.size
        val indicatorOffset by animateDpAsState(
            targetValue = segWidth * selectedIndex,
            animationSpec = tween(OneUiDuration.Default, easing = OneUiEasing.Default),
            label = "si_thinking_seg",
        )
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(segWidth)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(c.surface)
                .border(0.5.dp, c.divider, CircleShape),
        )
        Row(Modifier.fillMaxSize()) {
            levels.forEach { lvl ->
                val isSel = lvl == selected
                val shortLabel = when (lvl) {
                    ThinkingLevel.AUTO -> "Auto"
                    ThinkingLevel.MINIMAL -> "Min"
                    ThinkingLevel.LOW -> "Low"
                    ThinkingLevel.MEDIUM -> "Med"
                    ThinkingLevel.HIGH -> "High"
                    ThinkingLevel.XHIGH -> "Max"
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .recoilClickable(RecoilKind.Button, CircleShape) { onSelect(lvl) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = shortLabel,
                        style = OneUi.type.caption.copy(fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium),
                        color = if (isSel) c.accent else c.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun CloudAiPrivacySheet(
    state: MainUiState,
    viewModel: SystemIntelligenceViewModel,
    onDismiss: () -> Unit,
) {
    val c = OneUi.colors
    OneUiSheetFrame(
        title = "AI privacy & API scope",
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OneUiSectionLabel("ASSISTANT MODE")
            OneUiCardGroup {
                AiPrivacyMode.entries.forEachIndexed { idx, mode ->
                    val selected = state.aiPrivacyMode == mode
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .recoilClickable(RecoilKind.List, RectangleShape) { viewModel.setAiPrivacyMode(mode) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .border(
                                        width = if (selected) 6.dp else 1.8.dp,
                                        color = if (selected) c.accent else c.onSurfaceTertiary,
                                        shape = CircleShape,
                                    ),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = mode.label,
                                    style = OneUi.type.listPrimary.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                                    color = c.onSurface,
                                )
                                Text(text = mode.summary, style = OneUi.type.listSecondary, color = c.onSurfaceVariant)
                            }
                        }
                        if (idx < AiPrivacyMode.entries.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 48.dp, end = 16.dp),
                                thickness = 0.5.dp,
                                color = c.divider,
                            )
                        }
                    }
                }
            }

            if (state.aiPrivacyMode != AiPrivacyMode.ON_DEVICE_ONLY) {
                OneUiSectionLabel("ALLOWED FOR GEMINI API KEY")
                OneUiCardGroup {
                    PrivacySwitchRow(
                        title = "Collection items",
                        summary = "Only matched notes, links & screenshots — never unrelated recent items",
                        checked = state.allowCollectionItemsInCloud,
                        showDivider = true,
                    ) { viewModel.setAiPrivacyFlag("collection", it) }
                    PrivacySwitchRow(
                        title = "Calendar events",
                        summary = "Keep off so event questions stay 100% on-device without scanning your whole calendar",
                        checked = state.allowCalendarInCloud,
                        showDivider = true,
                    ) { viewModel.setAiPrivacyFlag("calendar", it) }
                    PrivacySwitchRow(
                        title = "Notifications & contacts",
                        summary = "Keep off so device messages and contacts never leave your phone",
                        checked = state.allowNotificationsContactsInCloud,
                        showDivider = true,
                    ) { viewModel.setAiPrivacyFlag("notif_contacts", it) }
                    PrivacySwitchRow(
                        title = "Device photos & files",
                        summary = "Allow matched photo and file snippets",
                        checked = state.allowPhotosFilesInCloud,
                        showDivider = false,
                    ) { viewModel.setAiPrivacyFlag("photos_files", it) }
                }

                OneUiSectionLabel("CLOUD SAFEGUARDS")
                OneUiCardGroup {
                    PrivacySwitchRow(
                        title = "Redact personal details",
                        summary = "Masks emails, phone numbers, long IDs & local paths before calling Gemini",
                        checked = state.redactPiiBeforeCloud,
                        showDivider = true,
                    ) { viewModel.setAiPrivacyFlag("redact_pii", it) }
                    PrivacySwitchRow(
                        title = "Ask before sending items",
                        summary = "Preview and toggle matched items before calling your API key",
                        checked = state.confirmBeforeCloudSend,
                        showDivider = false,
                    ) { viewModel.setAiPrivacyFlag("confirm_send", it) }
                }
            }
        }
    }
}

@Composable
private fun PrivacySwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    showDivider: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = OneUi.colors
    OneUiListRow(
        title = title,
        summary = summary,
        showDivider = showDivider,
        onClick = { onCheckedChange(!checked) },
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
            )
        },
    )
}
