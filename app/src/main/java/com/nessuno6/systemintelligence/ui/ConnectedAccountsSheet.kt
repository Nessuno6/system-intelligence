package com.nessuno6.systemintelligence.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nessuno6.systemintelligence.accounts.ConnectedAccountsManager
import com.nessuno6.systemintelligence.accounts.ConnectedAccountsSnapshot
import com.nessuno6.systemintelligence.accounts.ConnectedYouTubeChannel
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiCardGroup
import com.nessuno6.systemintelligence.oneui.OneUiGray
import com.nessuno6.systemintelligence.oneui.OneUiSectionLabel
import com.nessuno6.systemintelligence.oneui.OneUiShapes
import com.nessuno6.systemintelligence.oneui.OneUiTextButton
import com.nessuno6.systemintelligence.oneui.RecoilKind
import com.nessuno6.systemintelligence.oneui.recoilClickable

/**
 * Full-page One UI 9 Settings sub-menu for Connected Accounts (YouTube & Spotify)
 * hosted centrally inside System Intelligence with Android Keystore encryption
 * and Zero-Trust sharing to approved client apps such as NowBrief.
 */
fun LazyListScope.connectedAccountsSubMenuItems(
    state: MainUiState,
    onSignInYouTube: () -> Unit,
    onSyncYouTube: () -> Unit,
    onDisconnectYouTube: () -> Unit,
    onAddYouTubeChannel: (String) -> Unit,
    onRemoveYouTubeChannel: (String) -> Unit,
    onSaveSpotifyClientId: (String) -> Unit,
    onSignInSpotify: (String) -> Unit,
    onDisconnectSpotify: () -> Unit,
    onAddSpotifyArtist: (String) -> Unit,
    onRemoveSpotifyArtist: (String) -> Unit,
    onAddSpotifyPlaylist: (String) -> Unit,
    onRemoveSpotifyPlaylist: (String) -> Unit,
) {
    if (state.connectedAccountsMessage.isNotBlank()) {
        item(key = "ca-status-banner") {
            val c = OneUi.colors
            val isError = state.connectedAccountsMessage.startsWith("Error") ||
                state.connectedAccountsMessage.contains("failed", ignoreCase = true)
            Text(
                text = state.connectedAccountsMessage,
                style = OneUi.type.listSecondary,
                color = if (isError) c.negative else c.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(OneUiShapes.Card)
                    .background(c.surface)
                    .padding(16.dp),
            )
        }
    }

    item(key = "ca-youtube") {
        OneUiSectionLabel("YOUTUBE")
        SiYouTubeAccountCard(
            snap = state.connectedAccounts,
            isBusy = state.isSyncingYouTube,
            onSignIn = onSignInYouTube,
            onSync = onSyncYouTube,
            onDisconnect = onDisconnectYouTube,
            onAddChannel = onAddYouTubeChannel,
            onRemoveChannel = onRemoveYouTubeChannel,
        )
    }

    item(key = "ca-spotify") {
        OneUiSectionLabel("SPOTIFY")
        SiSpotifyAccountCard(
            snap = state.connectedAccounts,
            onSaveClientId = onSaveSpotifyClientId,
            onSignIn = onSignInSpotify,
            onDisconnect = onDisconnectSpotify,
            onAddArtist = onAddSpotifyArtist,
            onRemoveArtist = onRemoveSpotifyArtist,
            onAddPlaylist = onAddSpotifyPlaylist,
            onRemovePlaylist = onRemoveSpotifyPlaylist,
        )
    }

    item(key = "ca-privacy-note") {
        OneUiSectionLabel("ZERO-TRUST PRIVACY")
        OneUiCardGroup {
            Text(
                text = "OAuth tokens are encrypted at rest inside System Intelligence using Android Keystore (AES-256-GCM). Approved apps like NowBrief only receive tailored track and video picks through the Privacy allowlist — never your raw credentials.",
                style = OneUi.type.listSecondary,
                color = OneUi.colors.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SiYouTubeAccountCard(
    snap: ConnectedAccountsSnapshot,
    isBusy: Boolean,
    onSignIn: () -> Unit,
    onSync: () -> Unit,
    onDisconnect: () -> Unit,
    onAddChannel: (String) -> Unit,
    onRemoveChannel: (String) -> Unit,
) {
    val c = OneUi.colors
    var channelDraft by rememberSaveable { mutableStateOf("") }

    fun submitChannel() {
        val clean = channelDraft.trim()
        if (clean.isNotBlank() && !isBusy) {
            onAddChannel(clean)
            channelDraft = ""
        }
    }

    OneUiCardGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "YouTube",
                        style = OneUi.type.listPrimary.copy(fontWeight = FontWeight.SemiBold),
                        color = c.onSurface,
                    )
                    Text(
                        text = snap.youtubeStatus(),
                        style = OneUi.type.listSecondary,
                        color = if (snap.youtubePersonalized) c.accent else c.onSurfaceVariant,
                    )
                }
                if (snap.youtubeSignedIn) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OneUiTextButton("Sync", onClick = onSync)
                        OneUiTextButton("Sign out", onClick = onDisconnect)
                    }
                }
            }

            if (!snap.youtubeSignedIn) {
                Text(
                    text = "Sign in with your Google account on this device to sync your real YouTube subscriptions for NowBrief.",
                    style = OneUi.type.listSecondary,
                    color = c.onSurfaceVariant,
                )
                OneUiCapsuleButton(
                    text = if (isBusy) "Connecting…" else "Sign in with Google",
                    enabled = !isBusy,
                    onClick = onSignIn,
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = c.divider)

            Text(
                text = "Followed channels (instant, no login required)",
                style = OneUi.type.listSecondary.copy(fontWeight = FontWeight.Medium),
                color = c.onSurface,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SiCapsuleInput(
                    value = channelDraft,
                    onValueChange = { if (it.length <= 120) channelDraft = it },
                    placeholder = "Add @handle (e.g. @MKBHD)",
                    onDone = ::submitChannel,
                    modifier = Modifier.weight(1f),
                )
                OneUiCapsuleButton(
                    text = if (isBusy) "Adding…" else "Follow",
                    enabled = channelDraft.isNotBlank() && !isBusy,
                    onClick = ::submitChannel,
                )
            }

            if (snap.youtubeChannels.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    snap.youtubeChannels.forEach { ch: ConnectedYouTubeChannel ->
                        SiRemovableChip(
                            label = ch.title,
                            onRemove = { onRemoveChannel(ch.channelId) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SiSpotifyAccountCard(
    snap: ConnectedAccountsSnapshot,
    onSaveClientId: (String) -> Unit,
    onSignIn: (String) -> Unit,
    onDisconnect: () -> Unit,
    onAddArtist: (String) -> Unit,
    onRemoveArtist: (String) -> Unit,
    onAddPlaylist: (String) -> Unit,
    onRemovePlaylist: (String) -> Unit,
) {
    val context = LocalContext.current
    val c = OneUi.colors
    var clientIdDraft by rememberSaveable(snap.spotifyClientId) { mutableStateOf(snap.spotifyClientId) }
    var tasteDraft by rememberSaveable { mutableStateOf("") }
    var showSetupHelp by rememberSaveable { mutableStateOf(false) }

    fun submitTaste() {
        val clean = tasteDraft.trim()
        if (clean.isBlank()) return
        if (clean.contains("spotify.com/", ignoreCase = true)) {
            onAddPlaylist(clean)
        } else {
            onAddArtist(clean)
        }
        tasteDraft = ""
    }

    OneUiCardGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Spotify",
                        style = OneUi.type.listPrimary.copy(fontWeight = FontWeight.SemiBold),
                        color = c.onSurface,
                    )
                    Text(
                        text = snap.spotifyStatus(),
                        style = OneUi.type.listSecondary,
                        color = if (snap.spotifyPersonalized) c.accent else c.onSurfaceVariant,
                    )
                }
                if (snap.spotifySignedIn) {
                    OneUiTextButton("Sign out", onClick = onDisconnect)
                }
            }

            if (!snap.spotifySignedIn) {
                SiCapsuleInput(
                    value = clientIdDraft,
                    onValueChange = {
                        clientIdDraft = it
                        onSaveClientId(it)
                    },
                    placeholder = "Spotify Client ID (OAuth PKCE)",
                    onDone = { onSignIn(clientIdDraft) },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OneUiCapsuleButton(
                        text = "Sign in with Spotify",
                        enabled = clientIdDraft.isNotBlank(),
                        onClick = { onSignIn(clientIdDraft) },
                    )
                    OneUiTextButton(
                        text = if (showSetupHelp) "Hide setup" else "Setup help",
                        onClick = { showSetupHelp = !showSetupHelp },
                    )
                }

                if (showSetupHelp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(OneUiShapes.TileSmall)
                            .background(c.surfaceContainer)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Add this Redirect URI to your app in developer.spotify.com/dashboard and paste its Client ID (no secret needed):",
                            style = OneUi.type.caption,
                            color = c.onSurfaceVariant,
                        )
                        Text(
                            text = ConnectedAccountsManager.SPOTIFY_REDIRECT_URI,
                            style = OneUi.type.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = c.onSurface,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SiSmallPill("Copy redirect URI") {
                                copyText(context, "Spotify Redirect URI", ConnectedAccountsManager.SPOTIFY_REDIRECT_URI)
                            }
                            SiSmallPill("Open dashboard ↗") {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.spotify.com/dashboard")))
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = c.divider)

            Text(
                text = "Favorite artists or Spotify playlist URL",
                style = OneUi.type.listSecondary.copy(fontWeight = FontWeight.Medium),
                color = c.onSurface,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SiCapsuleInput(
                    value = tasteDraft,
                    onValueChange = { if (it.length <= 180) tasteDraft = it },
                    placeholder = "Artist name or playlist link",
                    onDone = ::submitTaste,
                    modifier = Modifier.weight(1f),
                )
                OneUiCapsuleButton(
                    text = "Add",
                    enabled = tasteDraft.isNotBlank(),
                    onClick = ::submitTaste,
                )
            }

            if (snap.spotifyFavoriteArtists.isNotEmpty() || snap.spotifyFavoritePlaylists.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    snap.spotifyFavoriteArtists.forEach { artist ->
                        SiRemovableChip(label = artist, onRemove = { onRemoveArtist(artist) })
                    }
                    snap.spotifyFavoritePlaylists.forEachIndexed { idx, url ->
                        SiRemovableChip(label = "Playlist ${idx + 1}", onRemove = { onRemovePlaylist(url) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SiCapsuleInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = OneUi.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(c.surfaceContainer)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = OneUi.type.body,
                color = c.onSurfaceTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = OneUi.type.body.copy(color = c.onSurface),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SiSmallPill(label: String, onClick: () -> Unit) {
    val c = OneUi.colors
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(c.surface)
            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = OneUi.type.caption.copy(fontWeight = FontWeight.Medium),
            color = c.accent,
        )
    }
}

@Composable
private fun SiRemovableChip(label: String, onRemove: () -> Unit) {
    val c = OneUi.colors
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(c.accent)
            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onRemove)
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = OneUi.type.chip.copy(fontWeight = FontWeight.SemiBold),
            color = OneUiGray.G01,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Rounded.Close, // ONEUI-FALLBACK
            contentDescription = "Remove $label",
            tint = OneUiGray.G01,
            modifier = Modifier.size(14.dp),
        )
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
}
