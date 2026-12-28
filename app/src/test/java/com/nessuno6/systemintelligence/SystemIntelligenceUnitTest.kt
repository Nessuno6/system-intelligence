package com.nessuno6.systemintelligence

import android.os.PowerManager
import com.nessuno6.systemintelligence.backup.EncryptedBackupCodec
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.ProposalStatus
import com.nessuno6.systemintelligence.data.ProposedActionKind
import com.nessuno6.systemintelligence.indexer.DeviceInventory
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import com.nessuno6.systemintelligence.npu.LocalLlmManager
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import com.nessuno6.systemintelligence.npu.NpuVendor
import com.nessuno6.systemintelligence.npu.QwenActionAnalyzer
import com.nessuno6.systemintelligence.npu.RawProposal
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

    @Test
    fun qwenActionFilterRejectsSystemNoiseAndKeepsRealEventsAndTasks() {
        val prompt = QwenActionAnalyzer.buildActionSystemInstruction()
        assertTrue(prompt.contains("DEFAULT TO {\"proposals\":[]}"))
        assertTrue(prompt.contains("NEVER EXTRACT"))

        val noisyTexts = listOf(
            "Battery power low: 9%. 1 h left. Turn on Power saving to get 1 h 26 m.",
            "Charge Francesco's S25 Ultra\nCall & text on other devices. Charge to keep from turning off unexpectedly. Battery power 15%",
            "Platform Notifications: Your project 'pixeldesktopui' was shut down on 2026-12-26. Cancel permanent deletion by 2027-01-24.",
            "Google Cloud Budget Alert: 100% of budget reached for period Dec 1, 2026 - Dec 31, 2026.",
            "Lumora 0.1.4 is out. Open Settings > About Lumora to see what's new and install it.",
            "Resubscribe to keep using your YouTube subscription. Subscription will be cancelled on 28 Dec via Google Play Store.",
        )
        for (sample in noisyTexts) {
            assertTrue("Expected noise to be filtered: $sample", QwenActionAnalyzer.isNonActionableNoiseText(sample, isNotification = true))
        }

        val realTexts = listOf(
            "Osteria del Borgo Reservation Confirmed. 2027-02-06 20:30, Via Po 42, 10123 Torino TO. Party size: 4 guests.",
            "Trenitalia Train Ticket: Torino -> Milano. Frecciarossa 9514 departing 2027-01-29 08:10 from Torino Porta Nuova.",
            "Da comprare: 3 tagliatelle, 1 pancetta, 6 salsicce.",
            "Hey Francesco, remember to bring the charger tomorrow at 18:00.",
        )
        for (sample in realTexts) {
            assertFalse("Expected real item to pass filter: $sample", QwenActionAnalyzer.isNonActionableNoiseText(sample, isNotification = true))
        }

        assertTrue(
            QwenActionAnalyzer.isNoisyOrInvalidProposal(
                RawProposal(kind = "REMINDER", title = "Charge Francesco's S25 Ultra", notes = "Battery power 15%"),
            ),
        )
        assertTrue(
            QwenActionAnalyzer.isNoisyOrInvalidProposal(
                RawProposal(kind = "NOTES_LIST", title = "List", notes = "Only one item"),
            ),
        )
        assertFalse(
            QwenActionAnalyzer.isNoisyOrInvalidProposal(
                RawProposal(
                    kind = "CALENDAR",
                    title = "Osteria del Borgo Reservation",
                    notes = "4 guests",
                    dateTime = "2027-02-06 20:30",
                    location = "Via Po 42, Torino",
                ),
            ),
        )
        assertFalse(
            QwenActionAnalyzer.isNoisyOrInvalidProposal(
                RawProposal(kind = "NOTES_LIST", title = "Groceries", notes = "Tagliatelle\nPancetta"),
            ),
        )
    }

    @Test
    fun proposalSyncKeysAndConflictResolutionKeepDismissAndConfirmConsistent() {
        val k1 = IndexDatabase.computeProposalSyncKey(
            ProposedActionKind.REMINDER,
            "Recover Google Cloud Project pixeldesktopui",
            "2026-12-26 23:59",
        )
        val k2 = IndexDatabase.computeProposalSyncKey(
            ProposedActionKind.REMINDER,
            "Recover Google Cloud Project: pixeldesktopui",
            "2026-12-26 23:59",
        )
        assertEquals(k1, k2)
        assertEquals("notif:gmail:123", IndexDatabase.stripPeerPrefix("peer:abc:peer:def:notif:gmail:123"))

        // Dismissing on peer overrides local PENDING even if peer clock is slightly behind
        assertEquals(
            ProposalStatus.REJECTED to 2000L,
            IndexDatabase.resolveSyncedProposalStatus(ProposalStatus.PENDING, 2000L, ProposalStatus.REJECTED, 1500L),
        )
        // Confirming on peer overrides local PENDING
        assertEquals(
            ProposalStatus.APPROVED to 3000L,
            IndexDatabase.resolveSyncedProposalStatus(ProposalStatus.PENDING, 2000L, ProposalStatus.APPROVED, 3000L),
        )
        // Stale PENDING snapshot from peer NEVER resurrects local REJECTED or APPROVED
        assertEquals(
            ProposalStatus.REJECTED to 2000L,
            IndexDatabase.resolveSyncedProposalStatus(ProposalStatus.REJECTED, 2000L, ProposalStatus.PENDING, 9999L),
        )
        assertEquals(
            ProposalStatus.APPROVED to 2000L,
            IndexDatabase.resolveSyncedProposalStatus(ProposalStatus.APPROVED, 2000L, ProposalStatus.PENDING, 9999L),
        )
        // Re-approving a previously dismissed action wins by newer timestamp (LWW)
        assertEquals(
            ProposalStatus.APPROVED to 5000L,
            IndexDatabase.resolveSyncedProposalStatus(ProposalStatus.REJECTED, 2000L, ProposalStatus.APPROVED, 5000L),
        )
    }

    @Test
    fun localLlmGuardsProtectInteractiveRamAndThermals() {
        val qwenMinBytes = LocalLlmManager.OVERNIGHT_MODEL.minBytes
        val visionMinBytes = LocalLlmManager.VISION_MODEL.minBytes

        // Interactive use (screen on): block 4 GB GPU model if RAM < 4500 MB or already thermally throttling
        assertFalse(
            LocalLlmManager.shouldAllowModelLoad(
                modelMinBytes = qwenMinBytes,
                availableRamMb = 3_400L,
                lowMemory = false,
                isDeviceInUse = true,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE,
            ),
        )
        assertFalse(
            LocalLlmManager.shouldAllowModelLoad(
                modelMinBytes = qwenMinBytes,
                availableRamMb = 5_500L,
                lowMemory = false,
                isDeviceInUse = true,
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT,
            ),
        )
        assertTrue(
            LocalLlmManager.shouldAllowModelLoad(
                modelMinBytes = qwenMinBytes,
                availableRamMb = 5_200L,
                lowMemory = false,
                isDeviceInUse = true,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE,
            ),
        )

        // Screen-off overnight charging: allow at 3000+ MB and light thermals, block at moderate thermals
        assertTrue(
            LocalLlmManager.shouldAllowModelLoad(
                modelMinBytes = qwenMinBytes,
                availableRamMb = 3_400L,
                lowMemory = false,
                isDeviceInUse = false,
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT,
            ),
        )
        assertFalse(
            LocalLlmManager.shouldAllowModelLoad(
                modelMinBytes = qwenMinBytes,
                availableRamMb = 5_500L,
                lowMemory = false,
                isDeviceInUse = false,
                thermalStatus = PowerManager.THERMAL_STATUS_MODERATE,
            ),
        )

        // Lightweight vision model only needs 1000 MB
        assertTrue(
            LocalLlmManager.shouldAllowModelLoad(
                modelMinBytes = visionMinBytes,
                availableRamMb = 1_500L,
                lowMemory = false,
                isDeviceInUse = true,
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT,
            ),
        )

        // Idle unload delay stays short (15s) whenever user is actively using the phone, even on USB/charger
        assertEquals(
            LocalLlmManager.INTERACTIVE_IDLE_UNLOAD_MS,
            LocalLlmManager.computeIdleUnloadDelayMs(isCharging = true, isDeviceInUse = true),
        )
        assertEquals(
            LocalLlmManager.INTERACTIVE_IDLE_UNLOAD_MS,
            LocalLlmManager.computeIdleUnloadDelayMs(isCharging = false, isDeviceInUse = true),
        )
        assertEquals(
            LocalLlmManager.BACKGROUND_CHARGING_IDLE_UNLOAD_MS,
            LocalLlmManager.computeIdleUnloadDelayMs(isCharging = true, isDeviceInUse = false),
        )
    }
}
