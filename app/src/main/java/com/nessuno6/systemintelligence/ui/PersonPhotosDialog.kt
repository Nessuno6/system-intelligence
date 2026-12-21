package com.nessuno6.systemintelligence.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.data.SearchHit
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiChip
import com.nessuno6.systemintelligence.oneui.OneUiShapes
import com.nessuno6.systemintelligence.oneui.OneUiTextButton
import com.nessuno6.systemintelligence.oneui.RecoilKind
import com.nessuno6.systemintelligence.oneui.recoilClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun PersonPhotosDialog(
    person: PersonCluster,
    linkedPhotos: List<IndexedItem>,
    candidatePhotos: List<IndexedItem>,
    otherPeople: List<PersonCluster>,
    onDismiss: () -> Unit,
    onOpenPhoto: (SearchHit) -> Unit,
    onRemovePhoto: (itemId: String) -> Unit,
    onAddPhoto: (itemId: String) -> Unit,
    onSetCoverPhoto: (photoUri: String) -> Unit,
    onMergeWithPerson: (otherPersonId: Long) -> Unit,
    onHidePerson: () -> Unit,
) {
    val c = OneUi.colors
    // 0 = Matched Photos (remove), 1 = Choose Cover Pic, 2 = Add Photos, 3 = Merge Same Person
    var mode by remember { mutableStateOf(0) }
    var pendingMergePerson by remember { mutableStateOf<PersonCluster?>(null) }
    var confirmHide by remember { mutableStateOf(false) }
    val avatarBmp = remember(person.id, person.avatarPath) {
        runCatching {
            val f = File(person.avatarPath)
            if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
        }.getOrNull()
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
            // Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (avatarBmp != null) {
                        Image(
                            bitmap = avatarBmp,
                            contentDescription = person.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(26.dp)) // ONEUI-FALLBACK
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = person.name,
                        style = OneUi.type.toolbarTitle,
                        color = c.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(
                            person.relationship.takeIf { it.isNotBlank() },
                            "${linkedPhotos.size} photo(s)",
                            if (person.contactUri.isNotBlank()) "Linked Contact" else null,
                        ).joinToString(" • "),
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

            // Mode switcher chips: Photos | Change Cover | + Add | Merge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OneUiChip(
                    text = "Photos (${linkedPhotos.size})",
                    selected = mode == 0,
                    onClick = { mode = 0 },
                )
                OneUiChip(
                    text = "Change Cover",
                    selected = mode == 1,
                    onClick = { mode = 1 },
                )
                OneUiChip(
                    text = "+ Add",
                    selected = mode == 2,
                    onClick = { mode = 2 },
                )
                if (otherPeople.isNotEmpty()) {
                    OneUiChip(
                        text = "Merge",
                        selected = mode == 3,
                        onClick = { mode = 3 },
                    )
                }
                OneUiChip(
                    text = "Hide",
                    selected = false,
                    onClick = { confirmHide = true },
                )
            }

            Text(
                text = when (mode) {
                    1 -> "Tap any photo below to set it as ${person.name}'s high-res cover picture."
                    2 -> "Tap any Gallery photo below to add it to ${person.name}."
                    3 -> "Tap another person who is the same as ${person.name} to merge all their photos together."
                    else -> "Tap a photo to view it, or tap × to remove wrong matches."
                },
                style = OneUi.type.caption,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            )

            if (mode == 3) {
                if (otherPeople.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "No other people to merge with.",
                            style = OneUi.type.body,
                            color = c.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 104.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(otherPeople, key = { it.id }) { other ->
                            MergeCandidateTile(
                                person = other,
                                onClick = { pendingMergePerson = other },
                            )
                        }
                    }
                }
            } else {
                val displayList = if (mode == 2) candidatePhotos else linkedPhotos
                if (displayList.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (mode == 2) "No other indexed photos available" else "No photos linked to ${person.name}",
                                style = OneUi.type.body,
                                color = c.onSurfaceVariant,
                            )
                            if (mode != 2 && candidatePhotos.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                OneUiCapsuleButton("Add Photos") { mode = 2 }
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(displayList, key = { it.id }) { photo ->
                            PersonPhotoTile(
                                photo = photo,
                                mode = mode,
                                onTapPhoto = {
                                    when (mode) {
                                        1 -> {
                                            onSetCoverPhoto(photo.uri)
                                            mode = 0
                                        }
                                        2 -> onAddPhoto(photo.id)
                                        else -> onOpenPhoto(SearchHit(photo, 1.0, "face"))
                                    }
                                },
                                onActionBadge = {
                                    when (mode) {
                                        1 -> {
                                            onSetCoverPhoto(photo.uri)
                                            mode = 0
                                        }
                                        2 -> onAddPhoto(photo.id)
                                        else -> onRemovePhoto(photo.id)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingMergePerson?.let { other ->
        AlertDialog(
            onDismissRequest = { pendingMergePerson = null },
            containerColor = c.surface,
            shape = OneUiShapes.Panel,
            title = {
                Text("Merge people?", style = OneUi.type.sectionHeader, color = c.onSurface)
            },
            text = {
                Text(
                    text = "Combine ${other.name} (${other.photoCount} item(s)) into ${person.name}? All their photos and videos will be merged into one person.",
                    style = OneUi.type.body,
                    color = c.onSurfaceVariant,
                )
            },
            confirmButton = {
                OneUiTextButton("Merge") {
                    onMergeWithPerson(other.id)
                    pendingMergePerson = null
                    mode = 0
                }
            },
            dismissButton = {
                OneUiTextButton("Cancel") { pendingMergePerson = null }
            },
        )
    }
    if (confirmHide) {
        AlertDialog(
            onDismissRequest = { confirmHide = false },
            containerColor = c.surface,
            shape = OneUiShapes.Panel,
            title = {
                Text("Hide ${person.name}?", style = OneUi.type.sectionHeader, color = c.onSurface)
            },
            text = {
                Text(
                    text = "This person won't appear in People anymore. You can unhide them anytime from the Hidden section in the People tab.",
                    style = OneUi.type.body,
                    color = c.onSurfaceVariant,
                )
            },
            confirmButton = {
                OneUiTextButton("Hide") {
                    confirmHide = false
                    onHidePerson()
                }
            },
            dismissButton = {
                OneUiTextButton("Cancel") { confirmHide = false }
            },
        )
    }
}

@Composable
private fun MergeCandidateTile(
    person: PersonCluster,
    onClick: () -> Unit,
) {
    val c = OneUi.colors
    val bmp = remember(person.id, person.avatarPath) {
        runCatching {
            val f = File(person.avatarPath)
            if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
        }.getOrNull()
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(OneUiShapes.TileSmall)
            .background(c.surface)
            .recoilClickable(RecoilKind.Card, OneUiShapes.TileSmall, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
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
                Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(30.dp)) // ONEUI-FALLBACK
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = person.name,
            style = OneUi.type.listSecondary,
            color = if (person.isNamed) c.onSurface else c.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = listOfNotNull(
                person.relationship.takeIf { it.isNotBlank() },
                "${person.photoCount} photo(s)",
            ).joinToString(" • "),
            style = OneUi.type.navLabel,
            color = c.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PersonPhotoTile(
    photo: IndexedItem,
    mode: Int,
    onTapPhoto: () -> Unit,
    onActionBadge: () -> Unit,
) {
    val c = OneUi.colors
    val context = LocalContext.current
    var thumb by remember(photo.uri) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(photo.uri) {
        thumb = loadThumbBitmap(context, photo.uri, 256)?.asImageBitmap()
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(OneUiShapes.Thumb)
            .background(c.surfaceContainer)
            .recoilClickable(RecoilKind.Card, OneUiShapes.Thumb, onClick = onTapPhoto),
    ) {
        val img = thumb
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = photo.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Rounded.PhotoLibrary, // ONEUI-FALLBACK
                contentDescription = null,
                tint = c.onSurfaceVariant,
                modifier = Modifier.size(28.dp).align(Alignment.Center),
            )
        }

        // Top-end Remove (×), Cover (★), or Add (+) pill badge
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(
                    when (mode) {
                        1 -> c.positive
                        2 -> c.accent
                        else -> Color(0xCC17171A)
                    },
                )
                .recoilClickable(RecoilKind.Button, CircleShape, onClick = onActionBadge),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = when (mode) {
                    1 -> Icons.Rounded.Star // ONEUI-FALLBACK
                    2 -> Icons.Rounded.Add // ONEUI-FALLBACK
                    else -> Icons.Rounded.Close // ONEUI-FALLBACK
                },
                contentDescription = when (mode) {
                    1 -> "Set as cover"
                    2 -> "Add photo"
                    else -> "Remove photo"
                },
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private suspend fun loadThumbBitmap(context: Context, uriStr: String, maxPx: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(uriStr)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }
