// One UI content components: card group, list row, section label, capsule buttons, chips, search pill,
// suggestion card, stat tile. (references/07)
package com.nessuno6.systemintelligence.oneui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState

/** Grouped card: surface colour, 26dp radius, no shadow/border. Put OneUiListRow()s inside. */
@Composable
fun OneUiCardGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(OneUiShapes.Card).background(OneUi.colors.surface), content = content)
}

/** Section label between cards: 13sp medium gray, 24dp start inset (minus the 10dp page margin = 14dp). */
@Composable
fun OneUiSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = OneUi.type.sectionLabel, color = OneUi.colors.onSurfaceVariant,
        modifier = modifier.padding(start = 14.dp, top = 16.dp, bottom = 8.dp))
}

/**
 * List row. leadingCircleColor != null â†’ Settings-style 28dp coloured circle with a white glyph.
 * value â†’ shown in accent blue under the title; summary â†’ gray. No trailing chevron (One UI omits it).
 */
@Composable
fun OneUiListRow(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    value: String? = null,
    leadingIcon: Painter? = null,
    leadingCircleColor: Color? = null,
    showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = OneUi.colors
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = if (summary != null || value != null) OneUiDimens.ListRowDouble else OneUiDimens.ListRowSingle)
                .then(if (onClick != null) Modifier.recoilClickable(RecoilKind.List, androidx.compose.ui.graphics.RectangleShape, onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                if (leadingCircleColor != null) {
                    Box(Modifier.size(28.dp).background(leadingCircleColor, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(leadingIcon, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                } else {
                    Icon(leadingIcon, null, tint = c.onSurface, modifier = Modifier.size(OneUiDimens.IconSize))
                }
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = OneUi.type.listPrimary, color = c.onSurface)
                if (value != null) Text(value, style = OneUi.type.listSecondary, color = c.accent)
                if (summary != null) Text(summary, style = OneUi.type.listSecondary, color = c.onSurfaceVariant)
            }
            if (trailing != null) { Spacer(Modifier.width(12.dp)); trailing() }
        }
        if (showDivider) {
            // Hairline inset to the text start (16 + 28/24 + 16), never full width.
            HorizontalDivider(Modifier.padding(start = if (leadingIcon != null) 60.dp else 16.dp, end = 16.dp), thickness = 0.5.dp, color = c.divider)
        }
    }
}

/** Default tonal capsule button ("Set goal", "Merge", "Close all"). */
@Composable
fun OneUiCapsuleButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = OneUi.colors
    Box(
        modifier.heightIn(min = 44.dp).clip(CircleShape).background(c.surfaceContainer)
            .recoilClickable(RecoilKind.Button, CircleShape, enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = OneUi.type.button, color = c.onSurface.copy(alpha = if (enabled) 1f else 0.4f)) }
}

/** Accent text button ("Check now", "Focus mode"). */
@Composable
fun OneUiTextButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.clip(CircleShape).recoilClickable(RecoilKind.Button, CircleShape, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(text, style = OneUi.type.button, color = OneUi.colors.accent)
    }
}

/** Filter / segment chip: selected = gray capsule, unselected = text only. */
@Composable
fun OneUiChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = OneUi.colors
    Box(
        modifier.height(36.dp).clip(CircleShape).background(if (selected) c.selectedCapsule else Color.Transparent)
            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = OneUi.type.chip, color = if (selected) c.onSurface else c.onSurfaceVariant) }
}

/** Bottom search / quick-add pill: â‰ˆ64% width Ã— 46dp, glass, 8dp above safe bottom. */
@Composable
fun OneUiSearchPill(
    placeholder: String,
    searchIcon: Painter,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    trailingIcon: Painter? = null,
    onTrailing: () -> Unit = {},
    onClick: () -> Unit,
) {
    val c = OneUi.colors
    Row(
        modifier.fillMaxWidth(OneUiDimens.InputPillWidthFraction).height(OneUiDimens.InputPillHeight)
            .oneUiGlass(hazeState, CircleShape).recoilClickable(RecoilKind.Button, CircleShape, onClick = onClick)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(searchIcon, null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(placeholder, style = OneUi.type.listPrimary.copy(fontSize = OneUi.type.listPrimary.fontSize * 0.94f), color = c.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (trailingIcon != null) {
            Box(Modifier.size(OneUiDimens.ActionSlot).recoilClickable(RecoilKind.Button, CircleShape, onClick = onTrailing), contentAlignment = Alignment.Center) {
                Icon(trailingIcon, null, tint = c.onSurface, modifier = Modifier.size(OneUiDimens.IconSize))
            }
        }
    }
}

/** Dismissible suggestion card: âœ• top-end, centred bold title, gray body, tonal capsule CTA. */
@Composable
fun OneUiSuggestionCard(title: String, body: String?, cta: String, closeIcon: Painter, onCta: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val c = OneUi.colors
    Box(modifier.fillMaxWidth().clip(OneUiShapes.Card).background(c.surface).padding(20.dp)) {
        Box(Modifier.align(Alignment.TopEnd).size(28.dp).recoilClickable(RecoilKind.Button, CircleShape, onClick = onDismiss), contentAlignment = Alignment.Center) {
            Icon(closeIcon, "Dismiss", tint = c.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = OneUi.type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = c.onSurface, textAlign = TextAlign.Center)
            if (body != null) Text(body, style = OneUi.type.listSecondary, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            OneUiCapsuleButton(cta, onClick = onCta)
        }
    }
}

/** Dashboard stat tile: caption, big numeral, status word. */
@Composable
fun OneUiStatTile(caption: String, value: String, status: String? = null, statusColor: Color = OneUi.colors.positive, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = OneUi.colors
    Column(
        modifier.clip(OneUiShapes.Card).background(c.surface)
            .then(if (onClick != null) Modifier.recoilClickable(RecoilKind.Card, OneUiShapes.Card, onClick = onClick) else Modifier)
            .padding(18.dp),
    ) {
        Text(caption, style = OneUi.type.sectionLabel, color = c.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Text(value, style = OneUi.type.displayBold, color = c.onSurface)
        if (status != null) Text(status, style = OneUi.type.listSecondary, color = statusColor)
    }
}


