package com.nessuno6.systemintelligence

import com.nessuno6.systemintelligence.backup.EncryptedBackupCodec
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.indexer.DeviceInventory
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import com.nessuno6.systemintelligence.npu.NpuVendor
import com.nessuno6.systemintelligence.updater.GitHubUpdater
import com.nessuno6.systemintelligence.worker.NighttimeScheduler
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SystemIntelligenceUnitTest {

    @Test
    fun nightWindowWrapsAcrossMidnight() {
        assertTrue(NighttimeScheduler.isWithinNightWindow(22, 7, 22))
        assertTrue(NighttimeScheduler.isWithinNightWindow(22, 7, 23))
        assertTrue(NighttimeScheduler.isWithinNightWindow(22, 7, 0))
        assertTrue(NighttimeScheduler.isWithinNightWindow(22, 7, 6))
        assertFalse(NighttimeScheduler.isWithinNightWindow(22, 7, 7))
        assertFalse(NighttimeScheduler.isWithinNightWindow(22, 7, 14))
        assertFalse(NighttimeScheduler.isWithinNightWindow(22, 7, 21))
    }

    @Test
    fun delayUntilNextNightWindowIsZeroDuringNightAndPositiveDuringDay() {
        val midnight = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 1)
            set(Calendar.MINUTE, 30)
        }
        assertEquals(0L, NighttimeScheduler.computeDelayUntilNextNightWindowMs(22, 7, midnight))

        val noon = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val expected10HoursMs = 10L * 3600L * 1000L
        assertEquals(expected10HoursMs, NighttimeScheduler.computeDelayUntilNextNightWindowMs(22, 7, noon))
    }

    @Test
    fun floatVectorRoundTripAndCosineSimilarity() {
        val v1 = floatArrayOf(0.6f, 0.8f, 0.0f)
        val bytes = IndexDatabase.floatArrayToBytes(v1)
        val decoded = IndexDatabase.bytesToFloatArray(bytes)
        assertArrayEquals(v1, decoded, 1e-6f)

        val simSelf = IndexDatabase.cosineSimilarity(v1, decoded)
        assertEquals(1.0, simSelf, 1e-6)

        val ortho = floatArrayOf(0.0f, 0.0f, 1.0f)
        assertEquals(0.0, IndexDatabase.cosineSimilarity(v1, ortho), 1e-6)
    }

    @Test
    fun ftsQuerySanitizesSpecialCharacters() {
        assertEquals("passport* 2026* pdf*", IndexDatabase.buildFtsQuery("passport-2026.pdf!"))
    }

    @Test
    fun surrogateSafeTruncationDoesNotSplitEmoji() {
        val text = "Hello \uD83D\uDE80 world"
        val truncated = NpuEmbeddingEngine.truncateSurrogateSafe(text, 7)
        assertEquals("Hello", truncated)
    }

    @Test
    fun githubVersionComparison() {
        assertTrue(GitHubUpdater.isNewerVersion("v1.0.1", "1.0.0"))
        assertTrue(GitHubUpdater.isNewerVersion("1.2.0", "1.1.9"))
        assertFalse(GitHubUpdater.isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(GitHubUpdater.isNewerVersion("0.9.9", "1.0.0"))
    }

    @Test
    fun indexEstimatorUsesRealMeasuredThroughputAndFormatsDurations() {
        val inv = DeviceInventory(
            totalPhotos = 1000,
            totalFiles = 500,
            alreadyIndexedPhotos = 400,
            alreadyIndexedFiles = 200,
            pendingEmbeddingsExisting = 100,
        )
        val est = IndexEstimator.computeEstimate(
            inventory = inv,
            npuVendor = NpuVendor.QUALCOMM,
            enableOcr = true,
            enableNpuEmbeddings = true,
            measuredMsPerPhotoOcr = 100f,
            measuredMsPerFile = 20f,
            measuredMsPerEmbedding = 40f,
            measuredSamples = 50,
        )
        // Remaining: 600 photos * 100ms (60s) + 300 files * 20ms (6s) + 1000 embeds * 40ms (40s) = 106,000ms
        assertEquals(900, est.remainingItemsToScan)
        assertEquals(1000, est.pendingEmbeddingsTotal)
        assertEquals(106_000L, est.remainingTimeMs)
        assertTrue(est.calibratedFromRealData)
        assertEquals("1m 46s", IndexEstimator.formatDuration(est.remainingTimeMs))
        assertEquals("Up to date", IndexEstimator.formatDuration(0L))
        assertEquals("1h 5m", IndexEstimator.formatDuration(3_900_000L))
    }

    @Test
    fun blendDescriptorsWeightedAndNormalized() {
        val a = floatArrayOf(1f, 0f)
        val b = floatArrayOf(0f, 1f)
        val merged = IndexDatabase.blendDescriptors(a, 3, b, 4)!!
        // (3, 4) normalized -> (0.6, 0.8)
        assertEquals(0.6f, merged[0], 1e-5f)
        assertEquals(0.8f, merged[1], 1e-5f)
    }

    @Test
    fun encryptedCloudBackupCodecRoundTripsAndRejectsWrongPassphrase() {
        val tempDir = java.nio.file.Files.createTempDirectory("si_backup_test").toFile()
        try {
            val plainIn = java.io.File(tempDir, "in.bin")
            val encFile = java.io.File(tempDir, "vault.sibak")
            val plainOut = java.io.File(tempDir, "out.bin")
            val payload = ByteArray(16_384) { i -> ((i * 17 + 3) and 0xFF).toByte() }
            plainIn.writeBytes(payload)

            EncryptedBackupCodec.encryptFile(plainIn, encFile, "my-secret-passphrase")
            EncryptedBackupCodec.decryptFile(encFile, plainOut, "my-secret-passphrase")
            assertArrayEquals(payload, plainOut.readBytes())

            val wrong = runCatching {
                EncryptedBackupCodec.decryptFile(encFile, java.io.File(tempDir, "bad.bin"), "wrong-passphrase")
            }
            assertTrue(wrong.isFailure)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
