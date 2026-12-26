package com.nessuno6.systemintelligence.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.indexer.IndexingCoordinator
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Executes full on-device indexing strictly when the device is charging AND inside
 * the configured nighttime window (unless explicitly triggered via manual override).
 */
class NighttimeIndexWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = IndexPreferences(applicationContext)
        val isManual = inputData.getBoolean(NighttimeScheduler.KEY_MANUAL_OVERRIDE, false)

        if (!isManual) {
            val charging = NighttimeScheduler.isCharging(applicationContext)
            val night = NighttimeScheduler.isCurrentlyNightWindow(prefs)
            if (!charging || !night) {
                NighttimeScheduler.scheduleNighttimeIndexing(applicationContext)
                return Result.success()
            }
            if (NighttimeScheduler.isDeviceInUse(applicationContext)) {
                return Result.retry()
            }
        }

        val currentCoroutine = coroutineContext
        val onlySource = inputData.getString(NighttimeScheduler.KEY_ONLY_SOURCE)
        val trigger = when {
            onlySource != null -> "Manual ($onlySource)"
            isManual -> "Manual override"
            else -> "Nighttime charging (NPU)"
        }

        IndexingCoordinator.runFullIndex(
            context = applicationContext,
            trigger = trigger,
            onlySource = onlySource,
            shouldContinue = {
                if (!currentCoroutine.isActive || isStopped) return@runFullIndex false
                if (isManual) return@runFullIndex true
                NighttimeScheduler.isCharging(applicationContext) &&
                    NighttimeScheduler.isCurrentlyNightWindow(prefs) &&
                    !NighttimeScheduler.isDeviceInUse(applicationContext)
            },
        )

        // During nighttime charging while idle (screen off), run the overnight model (Qwen / AICore fallback)
        if (!isManual &&
            NighttimeScheduler.isCharging(applicationContext) &&
            !NighttimeScheduler.isDeviceInUse(applicationContext)
        ) {
            runCatching {
                com.nessuno6.systemintelligence.npu.QwenActionAnalyzer.analyzeRecentItems(
                    context = applicationContext,
                    maxItems = 16,
                    mode = com.nessuno6.systemintelligence.npu.QwenActionAnalyzer.ExecutionMode.OVERNIGHT,
                )
            }
        }

        // Sync freshly scanned/analyzed data & advertise charging compute capacity via Better Ecosystem Services
        if (prefs.enableNighttimeBesSync && (isManual || !NighttimeScheduler.isDeviceInUse(applicationContext))) {
            com.nessuno6.systemintelligence.provider.IndexedFilesProvider.notifyNighttimeSyncReady(applicationContext)
        }

        if (!isManual) {
            NighttimeScheduler.scheduleNighttimeIndexing(applicationContext)
        }
        return Result.success()
    }
}
