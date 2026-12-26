package com.nessuno6.systemintelligence.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.npu.PeerOffloadAnalyzer
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider

/**
 * Lightweight nighttime worker for UNPLUGGED devices (e.g. phone off charger while tablet is charging).
 * Runs with zero heavy NPU/LLM work on-device:
 *  1. Performs a quick metadata-only delta scan so new photos/files/calendar events are queued.
 *  2. Wakes Better Ecosystem Services' Intelligence plugin to offload raw batches over the local
 *     encrypted link to any charging paired peer, which analyzes them and sends results back.
 */
class NighttimePeerOffloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = IndexPreferences(applicationContext)
        if (!NighttimeScheduler.isCurrentlyNightWindow(prefs)) {
            return Result.success()
        }
        if (NighttimeScheduler.isDeviceInUse(applicationContext)) {
            return Result.retry()
        }

        val charging = NighttimeScheduler.isCharging(applicationContext)
        if (charging) {
            if (prefs.enableNighttimeBesSync) {
                IndexedFilesProvider.notifyNighttimeSyncReady(applicationContext)
            }
            return Result.success()
        }

        if (!prefs.enablePeerComputeOffload) {
            return Result.success()
        }

        runCatching {
            PeerOffloadAnalyzer.runLightweightMetadataScan(applicationContext)
        }
        IndexedFilesProvider.requestPeerOffload(applicationContext)
        return Result.success()
    }
}
