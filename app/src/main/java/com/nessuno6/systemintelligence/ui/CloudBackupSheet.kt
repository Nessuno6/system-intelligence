package com.nessuno6.systemintelligence.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nessuno6.systemintelligence.backup.EncryptedCloudBackupManager
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiCardGroup
import com.nessuno6.systemintelligence.oneui.OneUiListRow
import com.nessuno6.systemintelligence.oneui.OneUiSectionLabel
import com.nessuno6.systemintelligence.oneui.OneUiShapes
import com.nessuno6.systemintelligence.oneui.OneUiTextButton

/**
 * Full-page One UI 9 sub-menu for Encrypted Google Drive Backup (WhatsApp-style appDataFolder).
 */
fun LazyListScope.cloudBackupSubMenuItems(
    state: MainUiState,
    onSignInGoogle: () -> Unit,
    onDisconnectGoogle: () -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit,
    onSavePassphrase: (String) -> Unit,
    onBackupNow: () -> Unit,
    onRestoreNow: (String) -> Unit,
) {
    if (state.cloudBackupMessage.isNotBlank()) {
        item(key = "cb-status-banner") {
            val c = OneUi.colors
            val isError = state.cloudBackupMessage.startsWith("Error") ||
                state.cloudBackupMessage.contains("failed", ignoreCase = true)
            Text(
                text = state.cloudBackupMessage,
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

    item(key = "cb-storage") {
        OneUiSectionLabel("STORAGE")
        val storage = state.cloudBackupStorage
        OneUiCardGroup {
            OneUiListRow(
                title = "Stored in Google Drive",
                value = if (state.cloudBackupRemoteBytes > 0L) {
                    EncryptedCloudBackupManager.formatBytes(state.cloudBackupRemoteBytes)
                } else {
                    "Not uploaded"
                },
                summary = if (state.cloudBackupRemoteBytes > 0L) {
                    "AES-256-GCM encrypted · private appData folder"
                } else {
                    "Sign in and tap Back up to upload your encrypted snapshot"
                },
                showDivider = true,
            )
            val localTotal = if (storage != null) {
                EncryptedCloudBackupManager.formatBytes(storage.totalLocalBytes)
            } else {
                "Calculating…"
            }
            val localBreakdown = if (storage != null) {
                buildString {
                    append("Index & embeddings: ${EncryptedCloudBackupManager.formatBytes(storage.indexDbBytes)}")
                    append("\nFace avatars (${storage.facesCount}): ${EncryptedCloudBackupManager.formatBytes(storage.facesBytes)}")
                    append("\nMy Collection (${storage.myCollectionItemsCount} items): ${EncryptedCloudBackupManager.formatBytes(storage.myCollectionMediaBytes)}")
                }
            } else {
                "Scanning System Intelligence DB, avatars & My Collection…"
            }
            OneUiListRow(
                title = "Local data included",
                value = localTotal,
                summary = localBreakdown,
                showDivider = false,
            )
        }
    }

    item(key = "cb-account") {
        OneUiSectionLabel("GOOGLE ACCOUNT")
        val c = OneUi.colors
        OneUiCardGroup {
            OneUiListRow(
                title = "Google Drive",
                value = if (state.cloudBackupSignedIn) "Connected" else "Sign in",
                summary = if (state.cloudBackupSignedIn) {
                    "Private appData backup folder linked"
                } else {
                    "Sign in with Google like WhatsApp"
                },
                showDivider = true,
                trailing = {
                    if (state.cloudBackupSignedIn) {
                        OneUiTextButton("Disconnect", onClick = onDisconnectGoogle)
                    } else {
                        OneUiTextButton("Sign in", onClick = onSignInGoogle)
                    }
                },
                onClick = if (state.cloudBackupSignedIn) null else onSignInGoogle,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Auto nightly backup", style = OneUi.type.listPrimary, color = c.onSurface)
                    Text(
                        "Runs automatically while charging & online",
                        style = OneUi.type.listSecondary,
                        color = c.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.cloudBackupEnabled,
                    onCheckedChange = onToggleAutoBackup,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFFFCFCFF),
                        checkedTrackColor = c.accent,
                    ),
                )
            }
        }
    }

    item(key = "cb-actions") {
        CloudBackupEncryptionAndActionsCard(
            state = state,
            onSavePassphrase = onSavePassphrase,
            onBackupNow = onBackupNow,
            onRestoreNow = onRestoreNow,
        )
    }
}

@Composable
private fun CloudBackupEncryptionAndActionsCard(
    state: MainUiState,
    onSavePassphrase: (String) -> Unit,
    onBackupNow: () -> Unit,
    onRestoreNow: (String) -> Unit,
) {
    val c = OneUi.colors
    var showPassphraseEditor by rememberSaveable { mutableStateOf(false) }
    var showRestorePrompt by rememberSaveable { mutableStateOf(false) }
    var draftPass by rememberSaveable { mutableStateOf("") }
    var confirmPass by rememberSaveable { mutableStateOf("") }
    var restorePass by rememberSaveable { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OneUiSectionLabel("ENCRYPTION & ACTIONS")
        OneUiCardGroup {
            OneUiListRow(
                title = "Encryption passphrase",
                value = if (state.hasCloudBackupPassphrase) "Set" else "Required",
                summary = "AES-256-GCM key · stored in Android Keystore",
                showDivider = true,
                onClick = { showPassphraseEditor = !showPassphraseEditor },
            )
            OneUiListRow(
                title = "Back up everything now",
                value = if (state.isRunningCloudBackup) "Encrypting…" else null,
                summary = state.cloudBackupSummary.ifBlank { "All indexed items, embeddings, people, keys & My Collection" },
                showDivider = true,
                trailing = {
                    if (state.isRunningCloudBackup) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        OneUiTextButton("Back up", onClick = onBackupNow)
                    }
                },
                onClick = onBackupNow,
            )
            OneUiListRow(
                title = "Restore from Google Drive",
                value = if (state.isRestoringCloudBackup) "Restoring…" else null,
                summary = "Restores all System Intelligence data & My Collection",
                showDivider = false,
                trailing = if (state.isRestoringCloudBackup) {
                    { CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp) }
                } else {
                    null
                },
                onClick = { showRestorePrompt = !showRestorePrompt },
            )
        }

        if (showPassphraseEditor) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(OneUiShapes.Card)
                    .background(c.surface)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Set encryption passphrase", style = OneUi.type.listPrimary, color = c.onSurface)
                OutlinedTextField(
                    value = draftPass,
                    onValueChange = { draftPass = it },
                    label = { Text("Passphrase (min 6 chars)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = confirmPass,
                    onValueChange = { confirmPass = it },
                    label = { Text("Confirm passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OneUiTextButton("Cancel") { showPassphraseEditor = false }
                    Spacer(Modifier.width(8.dp))
                    OneUiCapsuleButton(
                        text = "Save",
                        enabled = draftPass.trim().length >= 6 && draftPass == confirmPass,
                        onClick = {
                            onSavePassphrase(draftPass.trim())
                            draftPass = ""
                            confirmPass = ""
                            showPassphraseEditor = false
                        },
                    )
                }
            }
        }

        if (showRestorePrompt) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(OneUiShapes.Card)
                    .background(c.surface)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Restore encrypted backup", style = OneUi.type.listPrimary, color = c.onSurface)
                OutlinedTextField(
                    value = restorePass,
                    onValueChange = { restorePass = it },
                    label = { Text("Backup passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OneUiTextButton("Cancel") { showRestorePrompt = false }
                    Spacer(Modifier.width(8.dp))
                    OneUiCapsuleButton(
                        text = "Decrypt & Restore",
                        enabled = restorePass.trim().length >= 6 && !state.isRestoringCloudBackup,
                        onClick = {
                            val p = restorePass.trim()
                            restorePass = ""
                            showRestorePrompt = false
                            onRestoreNow(p)
                        },
                    )
                }
            }
        }
    }
}
