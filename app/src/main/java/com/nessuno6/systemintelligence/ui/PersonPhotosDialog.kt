package com.nessuno6.systemintelligence.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.data.SearchHit
import com.nessuno6.systemintelligence.indexer.FaceIndexer
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiShapes
import com.nessuno6.systemintelligence.oneui.OneUiTextButton
import com.nessuno6.systemintelligence.oneui.RecoilKind
import com.nessuno6.systemintelligence.oneui.oneUiGlass
import com.nessuno6.systemintelligence.oneui.recoilClickable
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PersonPhotosDialog(
    person: PersonCluster,
    linkedPhotos: List<IndexedItem>,
    candidatePhotos: List<IndexedItem>,
    otherPeople: List<PersonCluster>,
    contacts: List<IndexedItem>,
    onDismiss: () -> Unit,
    onOpenPhoto: (SearchHit) -> Unit,
    onRemovePhoto: (itemId: String) -> Unit,
    onAddPhoto: (itemId: String) -> Unit,
    onSetCoverPhoto: (photoUri: String) -> Unit,
    onMergeWithPerson: (otherPersonId: Long) -> Unit,
    onRenamePerson: (name: String, contactUri: String, relationship: String) -> Unit,
    onHidePerson: () -> Unit,
) {
    val c = OneUi.colors
    val context = LocalContext.current
    val hazeState = remember { HazeState() }

    // 0 = Gallery view, 1 = Change Cover, 2 = Add Photos, 3 = Merge Same Person, 4 = Remove Photos
    var mode by remember { mutableStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showEditSheet by remember { mutableStateOf(false) }
    var pendingMergePerson by remember { mutableStateOf<PersonCluster?>(null) }
    var confirmHide by remember { mutableStateOf(false) }

    val avatarBmp = remember(person.id, person.avatarPath) {
        runCatching {
            val f = File(person.avatarPath)
            if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
        }.getOrNull()
    }

    val heroItem = linkedPhotos.firstOrNull { it.type == IndexedType.PHOTO } ?: linkedPhotos.firstOrNull()
    var heroBmp by remember(heroItem?.id, heroItem?.uri, heroItem?.videoFrameTimeUs) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(heroItem?.id, heroItem?.uri, heroItem?.videoFrameTimeUs) {
        heroBmp = if (heroItem != null && heroItem.uri.isNotBlank()) {
            loadMediaThumbBitmap(context, heroItem, 1080)?.asImageBitmap()
        } else {
            null
        }
    }

    val dateFormatter = remember { SimpleDateFormat("d MMM", Locale.getDefault()) }
    val groupedByDate = remember(linkedPhotos) {
        linkedPhotos.groupBy { item ->
            if (item.timestampMs > 0L) dateFormatter.format(Date(item.timestampMs)) else "Undated"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.background),
        ) {
            if (mode == 0 || mode == 4 || mode == 1) {
                // Samsung Gallery-style scrollable hero + overlapping frosted identity card + 4-column date-grouped grid
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    item(key = "hero") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(330.dp),
                        ) {
                            // Full-bleed hero banner photo
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(280.dp)
                                    .hazeSource(hazeState)
                                    .background(c.surfaceContainer),
                            ) {
                                val hero = heroBmp
                                if (hero != null) {
                                    Image(
                                        bitmap = hero,
                                        contentDescription = person.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else if (avatarBmp != null) {
                                    Image(
                                        bitmap = avatarBmp,
                                        contentDescription = person.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                // Soft fade into background at bottom of banner
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(96.dp)
                                        .align(Alignment.BottomCenter)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, c.background),
                                            ),
                                        ),
                                )
                            }

                            // Overlapping frosted glass identity card (Samsung Gallery style)
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .oneUiGlass(hazeState, OneUiShapes.Card)
                                    .recoilClickable(RecoilKind.Card, OneUiShapes.Card) {
                                        showEditSheet = true
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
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
                                        Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(30.dp)) // ONEUI-FALLBACK
                                    }
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = if (person.isNamed) person.name else "Add name",
                                        style = OneUi.type.toolbarTitle.copy(
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = c.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    val subtitle = if (person.isNamed) {
                                        listOfNotNull(
                                            person.relationship.takeIf { it.isNotBlank() },
                                            if (person.contactUri.isNotBlank()) "Linked contact" else null,
                                        ).joinToString(" • ").ifBlank { "Tap to edit name, relationship or contact" }
                                    } else {
                                        "Names help you find people in searches."
                                    }
                                    Text(
                                        text = subtitle,
                                        style = OneUi.type.listSecondary,
                                        color = c.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // Active mode banner (for Change Cover or Remove Wrong Matches)
                    if (mode == 1 || mode == 4) {
                        item(key = "mode-banner") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .clip(OneUiShapes.TileSmall)
                                    .background(c.surface)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (mode == 1) {
                                        "Tap any photo below to set as cover picture"
                                    } else {
                                        "Tap × on any photo to remove wrong matches"
                                    },
                                    style = OneUi.type.listSecondary,
                                    color = c.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                OneUiTextButton("Done") { mode = 0 }
                            }
                        }
                    }

                    // Item count header
                    item(key = "count") {
                        Text(
                            text = "${linkedPhotos.size} items",
                            style = OneUi.type.listSecondary,
                            color = c.onSurfaceVariant,
                            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 6.dp),
                        )
                    }

                    if (linkedPhotos.isEmpty()) {
                        item(key = "empty") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp, horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = "No photos linked yet",
                                    style = OneUi.type.body,
                                    color = c.onSurfaceVariant,
                                )
                                if (candidatePhotos.isNotEmpty()) {
                                    Spacer(Modifier.height(12.dp))
                                    OneUiCapsuleButton("Add Photos") { mode = 2 }
                                }
                            }
                        }
                    } else {
                        groupedByDate.forEach { (dateLabel, photosInDay) ->
                            item(key = "date-$dateLabel") {
                                Text(
                                    text = dateLabel,
                                    style = OneUi.type.sectionHeader.copy(fontSize = 15.sp),
                                    color = c.onSurface,
                                    modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 8.dp),
                                )
                            }
                            val rows = photosInDay.chunked(4)
                            items(rows.size, key = { idx -> "row-$dateLabel-$idx" }) { rowIdx ->
                                val rowItems = rows[rowIdx]
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    rowItems.forEach { photo ->
                                        GalleryPhotoCell(
                                            photo = photo,
                                            mode = mode,
                                            modifier = Modifier.weight(1f),
                                            onTap = {
                                                when (mode) {
                                                    1 -> {
                                                        onSetCoverPhoto(photo.uri)
                                                        mode = 0
                                                    }
                                                    4 -> onRemovePhoto(photo.id)
                                                    else -> onOpenPhoto(SearchHit(photo, 1.0, "face"))
                                                }
                                            },
                                        )
                                    }
                                    repeat(4 - rowItems.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating top-left Back button and top-right Overflow menu (Samsung Gallery style)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .oneUiGlass(hazeState, CircleShape)
                            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.ArrowBackIosNew, // ONEUI-FALLBACK
                            contentDescription = "Back",
                            tint = c.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Box {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .oneUiGlass(hazeState, CircleShape)
                                .recoilClickable(RecoilKind.Button, CircleShape) { menuExpanded = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.MoreVert, // ONEUI-FALLBACK
                                contentDescription = "More options",
                                tint = c.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = c.surface,
                            shape = OneUiShapes.TileSmall,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Edit name & relationship", style = OneUi.type.body, color = c.onSurface) },
                                onClick = {
                                    menuExpanded = false
                                    showEditSheet = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Change cover picture", style = OneUi.type.body, color = c.onSurface) },
                                onClick = {
                                    menuExpanded = false
                                    mode = 1
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Add photos", style = OneUi.type.body, color = c.onSurface) },
                                onClick = {
                                    menuExpanded = false
                                    mode = 2
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Remove wrong matches", style = OneUi.type.body, color = c.onSurface) },
                                onClick = {
                                    menuExpanded = false
                                    mode = 4
                                },
                            )
                            if (otherPeople.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Merge with another person", style = OneUi.type.body, color = c.onSurface) },
                                    onClick = {
                                        menuExpanded = false
                                        mode = 3
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Hide person", style = OneUi.type.body, color = c.warning) },
                                onClick = {
                                    menuExpanded = false
                                    confirmHide = true
                                },
                            )
                        }
                    }
                }
            } else {
                // Full-screen picker for Mode 2 (Add Photos) or Mode 3 (Merge People)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(c.surfaceContainer)
                                .recoilClickable(RecoilKind.Button, CircleShape) { mode = 0 },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.ArrowBackIosNew, "Back", tint = c.onSurface, modifier = Modifier.size(18.dp)) // ONEUI-FALLBACK
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (mode == 2) "Add photos" else "Merge with another person",
                                style = OneUi.type.toolbarTitle,
                                color = c.onSurface,
                            )
                            Text(
                                text = if (mode == 2) {
                                    "Tap photos to add them to ${person.name}"
                                } else {
                                    "Tap someone who is the same person as ${person.name}"
                                },
                                style = OneUi.type.caption,
                                color = c.onSurfaceVariant,
                            )
                        }
                    }

                    if (mode == 3) {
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
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(candidatePhotos, key = { it.id }) { photo ->
                                GalleryPhotoCell(
                                    photo = photo,
                                    mode = 2,
                                    modifier = Modifier.fillMaxWidth(),
                                    onTap = { onAddPhoto(photo.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditSheet) {
        OneUiPersonEditDialog(
            person = person,
            contacts = contacts,
            onDismiss = { showEditSheet = false },
            onSave = { name, contactUri, rel ->
                onRenamePerson(name, contactUri, rel)
                showEditSheet = false
            },
        )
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

private val ONEUI_RELATIONSHIP_PRESETS = listOf(
    "Me", "Partner", "Mom", "Dad", "Brother", "Sister", "Son", "Daughter", "Friend", "Family", "Colleague",
)

/**
 * Sleek One UI 9 bottom-aligned person editor: rounded pill name input, visible tonal relationship
 * pills, and a clean contact linking card.
 */
@Composable
fun OneUiPersonEditDialog(
    person: PersonCluster,
    contacts: List<IndexedItem>,
    onDismiss: () -> Unit,
    onSave: (name: String, contactUri: String, relationship: String) -> Unit,
) {
    val c = OneUi.colors
    var draftName by remember(person.id) { mutableStateOf(if (person.isNamed) person.name else "") }
    var draftRelationship by remember(person.id) { mutableStateOf(person.relationship) }
    val avatarBmp = remember(person.id, person.avatarPath) {
        runCatching {
            val f = File(person.avatarPath)
            if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
        }.getOrNull()
    }

    val filteredContacts = remember(draftName, contacts) {
        val q = draftName.trim()
        if (q.isEmpty()) contacts.take(8)
        else contacts.filter { it.title.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true) }.take(8)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x66000000))
                .recoilClickable(RecoilKind.List, androidx.compose.ui.graphics.RectangleShape, onClick = onDismiss)
                .imePadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .clip(OneUiShapes.Panel)
                    .background(c.surface)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header with avatar
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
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
                            Icon(Icons.Rounded.Face, null, tint = c.onSurfaceVariant, modifier = Modifier.size(24.dp)) // ONEUI-FALLBACK
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (person.isNamed) "Edit person" else "Add name",
                            style = OneUi.type.sectionHeader.copy(fontSize = 19.sp),
                            color = c.onSurface,
                        )
                        Text(
                            text = "${person.photoCount} items • Same name or contact merges automatically",
                            style = OneUi.type.caption,
                            color = c.onSurfaceVariant,
                        )
                    }
                }

                // One UI pill name input
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainer)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Person, null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp)) // ONEUI-FALLBACK
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (draftName.isEmpty()) {
                            Text(
                                text = "Name or search contacts...",
                                style = OneUi.type.body,
                                color = c.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = draftName,
                            onValueChange = { draftName = it },
                            singleLine = true,
                            textStyle = OneUi.type.body.copy(color = c.onSurface),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (draftName.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(c.surface)
                                .recoilClickable(RecoilKind.Button, CircleShape) { draftName = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Close, "Clear", tint = c.onSurfaceVariant, modifier = Modifier.size(14.dp)) // ONEUI-FALLBACK
                        }
                    }
                }

                // Relationship pills (visible One UI tonal pills)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Relationship", style = OneUi.type.caption, color = c.onSurfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val allOptions = listOf("") + ONEUI_RELATIONSHIP_PRESETS
                        allOptions.forEach { preset ->
                            val selected = if (preset.isEmpty()) {
                                draftRelationship.isBlank()
                            } else {
                                draftRelationship.equals(preset, ignoreCase = true)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) c.accent else c.surfaceContainer)
                                    .recoilClickable(RecoilKind.Button, CircleShape) {
                                        draftRelationship = preset
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = preset.ifEmpty { "None" },
                                    style = OneUi.type.listSecondary.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (selected) Color(0xFFFCFCFF) else c.onSurface,
                                )
                            }
                        }
                    }
                }

                // Contacts suggestions inside a clean rounded container
                if (filteredContacts.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Link a contact", style = OneUi.type.caption, color = c.onSurfaceVariant)
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 156.dp)
                                .clip(OneUiShapes.TileSmall)
                                .background(c.surfaceContainer),
                        ) {
                            items(filteredContacts, key = { it.id }) { contact ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .recoilClickable(RecoilKind.List, androidx.compose.ui.graphics.RectangleShape) {
                                            onSave(contact.title, contact.uri, draftRelationship)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(c.surface),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = contact.title.firstOrNull()?.uppercase() ?: "?",
                                            style = OneUi.type.listSecondary.copy(fontWeight = FontWeight.SemiBold),
                                            color = c.accent,
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = contact.title,
                                            style = OneUi.type.listPrimary,
                                            color = c.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (contact.subtitle.isNotBlank()) {
                                            Text(
                                                text = contact.subtitle,
                                                style = OneUi.type.caption,
                                                color = c.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom One UI dual pill actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(CircleShape)
                            .background(c.surfaceContainer)
                            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Cancel",
                            style = OneUi.type.body.copy(fontWeight = FontWeight.SemiBold),
                            color = c.onSurface,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(CircleShape)
                            .background(c.accent)
                            .recoilClickable(RecoilKind.Button, CircleShape) {
                                if (draftName.isNotBlank() || draftRelationship.isNotBlank()) {
                                    onSave(draftName, "", draftRelationship)
                                } else {
                                    onDismiss()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Save",
                            style = OneUi.type.body.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFFCFCFF),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryPhotoCell(
    photo: IndexedItem,
    mode: Int,
    modifier: Modifier = Modifier,
    onTap: () -> Unit,
) {
    val c = OneUi.colors
    val context = LocalContext.current
    var thumb by remember(photo.id, photo.uri, photo.videoFrameTimeUs) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(photo.id, photo.uri, photo.videoFrameTimeUs) {
        thumb = loadMediaThumbBitmap(context, photo, 256)?.asImageBitmap()
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(c.surfaceContainer)
            .recoilClickable(RecoilKind.List, androidx.compose.ui.graphics.RectangleShape, onClick = onTap),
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
                modifier = Modifier.size(22.dp).align(Alignment.Center),
            )
        }

        if (photo.type == IndexedType.VIDEO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xB317171A)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow, // ONEUI-FALLBACK
                    contentDescription = "Video",
                    tint = Color(0xFFFCFCFF),
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        if (mode == 1 || mode == 2 || mode == 4) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(
                        when (mode) {
                            1 -> c.positive
                            2 -> c.accent
                            else -> Color(0xCC17171A)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when (mode) {
                        1 -> Icons.Rounded.Star // ONEUI-FALLBACK
                        2 -> Icons.Rounded.Add // ONEUI-FALLBACK
                        else -> Icons.Rounded.Close // ONEUI-FALLBACK
                    },
                    contentDescription = null,
                    tint = Color(0xFFFCFCFF),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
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
                "${person.photoCount} items",
            ).joinToString(" • "),
            style = OneUi.type.navLabel,
            color = c.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

private suspend fun loadMediaThumbBitmap(context: Context, item: IndexedItem, maxPx: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(item.uri)
            if (item.type == IndexedType.VIDEO) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val targetUs = item.videoFrameTimeUs.coerceAtLeast(0L)
                    val frame = retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: return@runCatching null
                    val w = frame.width
                    val h = frame.height
                    val longest = maxOf(w, h)
                    if (longest > maxPx && longest > 0) {
                        val scale = maxPx.toFloat() / longest.toFloat()
                        val scaled = Bitmap.createScaledBitmap(
                            frame,
                            (w * scale).toInt().coerceAtLeast(1),
                            (h * scale).toInt().coerceAtLeast(1),
                            true,
                        )
                        if (scaled !== frame && !frame.isRecycled) frame.recycle()
                        scaled
                    } else {
                        frame
                    }
                } finally {
                    runCatching { retriever.release() }
                }
            } else {
                FaceIndexer.decodeUprightBitmap(context, uri, maxPx)
            }
        }.getOrNull()
    }
