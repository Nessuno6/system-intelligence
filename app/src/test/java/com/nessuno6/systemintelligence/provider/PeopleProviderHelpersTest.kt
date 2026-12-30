package com.nessuno6.systemintelligence.provider

import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.data.PersonPhotoLink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PeopleProviderHelpersTest {

    @Test
    fun parseMediaStoreIdHandlesPhotoVideoAndRejectsInvalidOrPeerIds() {
        assertEquals(12345L, IndexedFilesProvider.parseMediaStoreId("photo:12345"))
        assertEquals(98765L, IndexedFilesProvider.parseMediaStoreId("video:98765"))
        assertEquals(42L, IndexedFilesProvider.parseMediaStoreId("PHOTO:42"))
        assertEquals(7L, IndexedFilesProvider.parseMediaStoreId("  Video:7  "))

        assertNull(IndexedFilesProvider.parseMediaStoreId("peer:abc123:photo:12345"))
        assertNull(IndexedFilesProvider.parseMediaStoreId("file:123"))
        assertNull(IndexedFilesProvider.parseMediaStoreId("photo:0"))
        assertNull(IndexedFilesProvider.parseMediaStoreId("photo:-10"))
        assertNull(IndexedFilesProvider.parseMediaStoreId("photo:abc"))
        assertNull(IndexedFilesProvider.parseMediaStoreId("photo:"))
        assertNull(IndexedFilesProvider.parseMediaStoreId(""))
        assertNull(IndexedFilesProvider.parseMediaStoreId(null))
    }

    @Test
    fun avatarUriAndIdParsingAndReadOnlyModeGuard() {
        assertEquals(
            "content://com.nessuno6.systemintelligence.provider/person_avatar/42",
            IndexedFilesProvider.personAvatarUri(42L),
        )
        assertEquals(42L, IndexedFilesProvider.parsePersonAvatarId("42"))
        assertNull(IndexedFilesProvider.parsePersonAvatarId("0"))
        assertNull(IndexedFilesProvider.parsePersonAvatarId("-5"))
        assertNull(IndexedFilesProvider.parsePersonAvatarId("abc"))
        assertNull(IndexedFilesProvider.parsePersonAvatarId(null))

        assertTrue(IndexedFilesProvider.isReadOnlyOpenMode("r"))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode("w"))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode("rw"))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode("wa"))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode("rwt"))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode("R"))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode(""))
        assertFalse(IndexedFilesProvider.isReadOnlyOpenMode(null))
    }

    @Test
    fun queryParamParsersAndLimitClamping() {
        assertTrue(IndexedFilesProvider.parseBooleanQueryParam("true"))
        assertTrue(IndexedFilesProvider.parseBooleanQueryParam("TRUE"))
        assertTrue(IndexedFilesProvider.parseBooleanQueryParam("1"))
        assertFalse(IndexedFilesProvider.parseBooleanQueryParam("false", default = true))
        assertFalse(IndexedFilesProvider.parseBooleanQueryParam("0", default = true))
        assertFalse(IndexedFilesProvider.parseBooleanQueryParam(null, default = false))
        assertTrue(IndexedFilesProvider.parseBooleanQueryParam("invalid", default = true))

        assertEquals(IndexedFilesProvider.DEFAULT_PERSON_PHOTOS_LIMIT, IndexedFilesProvider.clampPersonPhotosLimit(null))
        assertEquals(IndexedFilesProvider.DEFAULT_PERSON_PHOTOS_LIMIT, IndexedFilesProvider.clampPersonPhotosLimit("abc"))
        assertEquals(1, IndexedFilesProvider.clampPersonPhotosLimit("0"))
        assertEquals(1, IndexedFilesProvider.clampPersonPhotosLimit("-50"))
        assertEquals(500, IndexedFilesProvider.clampPersonPhotosLimit("500"))
        assertEquals(IndexedFilesProvider.MAX_PERSON_PHOTOS_LIMIT, IndexedFilesProvider.clampPersonPhotosLimit("99999"))
    }

    @Test
    fun resolveSafeAvatarFileAllowsFacesDirAndBlocksTraversalAndEmptyFiles() {
        val tempRoot = Files.createTempDirectory("si_avatar_guard_test").toFile()
        try {
            val facesDir = File(tempRoot, "faces").apply { mkdirs() }
            val siblingDir = File(tempRoot, "faces_evil").apply { mkdirs() }

            val validAvatar = File(facesDir, "portrait_1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val emptyAvatar = File(facesDir, "empty.jpg").apply { createNewFile() }
            val outsideSecret = File(tempRoot, "secret.db").apply { writeBytes(byteArrayOf(9, 8, 7)) }
            val siblingFile = File(siblingDir, "evil.jpg").apply { writeBytes(byteArrayOf(5, 6, 7)) }

            val resolved = IndexedFilesProvider.resolveSafeAvatarFile(facesDir, validAvatar.absolutePath)
            assertNotNull(resolved)
            assertEquals(validAvatar.canonicalFile, resolved)

            // Reject 0-byte, missing, directory itself, blank/null
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, emptyAvatar.absolutePath))
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, File(facesDir, "missing.jpg").absolutePath))
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, facesDir.absolutePath))
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, ""))
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, null))

            // Reject path traversal and sibling-prefix bypasses
            val traversalPath = File(facesDir, "../secret.db").path
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, traversalPath))
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, outsideSecret.absolutePath))
            assertNull(IndexedFilesProvider.resolveSafeAvatarFile(facesDir, siblingFile.absolutePath))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun buildPersonRowAndColumnsMatchContract() {
        assertArrayEquals(
            arrayOf(
                "id",
                "name",
                "is_named",
                "relationship",
                "is_hidden",
                "photo_count",
                "distinct_days",
                "avatar_uri",
                "avatar_score",
            ),
            IndexedFilesProvider.PEOPLE_COLUMNS,
        )

        val tempRoot = Files.createTempDirectory("si_person_row_test").toFile()
        try {
            val facesDir = File(tempRoot, "faces").apply { mkdirs() }
            val validAvatar = File(facesDir, "portrait_7.jpg").apply { writeBytes(byteArrayOf(10, 20, 30)) }
            val outsideFile = File(tempRoot, "outside.jpg").apply { writeBytes(byteArrayOf(10, 20, 30)) }

            val namedPerson = PersonCluster(
                id = 7L,
                name = "Alice",
                avatarPath = validAvatar.absolutePath,
                photoCount = 24,
                isNamed = true,
                relationship = "Sister",
                distinctDays = 9,
                avatarScore = 88.5f,
                isHidden = false,
            )
            val row = IndexedFilesProvider.buildPersonRow(namedPerson, facesDir)
            assertEquals(IndexedFilesProvider.PEOPLE_COLUMNS.size, row.size)
            assertEquals(7L, row[0])
            assertEquals("Alice", row[1])
            assertEquals(1, row[2])
            assertEquals("Sister", row[3])
            assertEquals(0, row[4])
            assertEquals(24, row[5])
            assertEquals(9, row[6])
            assertEquals("content://com.nessuno6.systemintelligence.provider/person_avatar/7", row[7])
            assertEquals(88.5f, row[8])

            val hiddenTraversalPerson = PersonCluster(
                id = 8L,
                name = "Person 8",
                avatarPath = outsideFile.absolutePath,
                photoCount = 2,
                isNamed = false,
                relationship = "",
                distinctDays = 2,
                avatarScore = 12.0f,
                isHidden = true,
            )
            val hiddenRow = IndexedFilesProvider.buildPersonRow(hiddenTraversalPerson, facesDir)
            assertEquals(0, hiddenRow[2])
            assertEquals(1, hiddenRow[4])
            assertEquals("", hiddenRow[7])
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun buildPersonPhotoRowAndColumnsMatchContract() {
        assertArrayEquals(
            arrayOf(
                "item_id",
                "media_id",
                "uri",
                "title",
                "path",
                "mime_type",
                "timestamp_ms",
                "confidence",
                "frame_time_us",
            ),
            IndexedFilesProvider.PERSON_PHOTOS_COLUMNS,
        )

        val videoLink = PersonPhotoLink(
            item = IndexedItem(
                id = "video:555",
                type = IndexedType.VIDEO,
                title = "VID_2026.mp4",
                uri = "content://media/external/video/media/555",
                mimeType = "video/mp4",
                path = "DCIM/Camera/VID_2026.mp4",
                timestampMs = 1_700_000_000_000L,
                videoFrameTimeUs = 3_500_000L,
            ),
            confidence = 0.87f,
            frameTimeUs = 3_500_000L,
        )
        val row = IndexedFilesProvider.buildPersonPhotoRow(videoLink)
        assertEquals(IndexedFilesProvider.PERSON_PHOTOS_COLUMNS.size, row.size)
        assertEquals("video:555", row[0])
        assertEquals(555L, row[1])
        assertEquals("content://media/external/video/media/555", row[2])
        assertEquals("VID_2026.mp4", row[3])
        assertEquals("DCIM/Camera/VID_2026.mp4", row[4])
        assertEquals("video/mp4", row[5])
        assertEquals(1_700_000_000_000L, row[6])
        assertEquals(0.87f, row[7])
        assertEquals(3_500_000L, row[8])

        val peerLink = PersonPhotoLink(
            item = IndexedItem(
                id = "peer:tab1:photo:555",
                type = IndexedType.PHOTO,
                title = "IMG_REMOTE.jpg",
                uri = "",
                mimeType = "image/jpeg",
                path = "DCIM/Camera/IMG_REMOTE.jpg",
                timestampMs = 1_700_000_100_000L,
            ),
            confidence = 0.72f,
            frameTimeUs = 0L,
        )
        val peerRow = IndexedFilesProvider.buildPersonPhotoRow(peerLink)
        assertEquals("peer:tab1:photo:555", peerRow[0])
        assertNull(peerRow[1])
    }

    @Test
    fun filterPeopleAppliesHiddenAndSingleDayFlags() {
        val people = listOf(
            PersonCluster(id = 1L, name = "Alice", avatarPath = "", photoCount = 1, isNamed = true, distinctDays = 1, isHidden = false),
            PersonCluster(id = 2L, name = "Person 2", avatarPath = "", photoCount = 5, isNamed = false, distinctDays = 3, isHidden = false),
            PersonCluster(id = 3L, name = "Person 3", avatarPath = "", photoCount = 2, isNamed = false, distinctDays = 1, isHidden = false),
            PersonCluster(id = 4L, name = "Bob", avatarPath = "", photoCount = 4, isNamed = true, distinctDays = 2, isHidden = true),
        )

        assertEquals(
            listOf(1L, 2L),
            IndexDatabase.filterPeople(people, includeSingleDayUnnamed = false, includeHidden = false).map { it.id },
        )
        assertEquals(
            listOf(1L, 2L, 3L),
            IndexDatabase.filterPeople(people, includeSingleDayUnnamed = true, includeHidden = false).map { it.id },
        )
        assertEquals(
            listOf(1L, 2L, 4L),
            IndexDatabase.filterPeople(people, includeSingleDayUnnamed = false, includeHidden = true).map { it.id },
        )
        assertEquals(
            listOf(1L, 2L, 3L, 4L),
            IndexDatabase.filterPeople(people, includeSingleDayUnnamed = true, includeHidden = true).map { it.id },
        )
    }
}
