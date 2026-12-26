package com.nessuno6.systemintelligence.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.nessuno6.systemintelligence.data.IndexPreferences

/**
 * Fires at the start of the configured night window when "Alarms & reminders"
 * (SCHEDULE_EXACT_ALARM) is granted:
 * - If charging: wakes [NighttimeIndexWorker] for local NPU indexing & BES sync.
 * - If unplugged: wakes [NighttimePeerOffloadWorker] to offload raw data to a charging paired peer via BES.
 */
class NighttimeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appCtx = context.applicationContext
        val prefs = IndexPreferences(appCtx)
        if (NighttimeScheduler.isCurrentlyNightWindow(prefs)) {
            if (NighttimeScheduler.isCharging(appCtx)) {
                val constraints = Constraints.Builder()
                    .setRequiresCharging(true)
                    .setRequiresDeviceIdle(true)
                    .build()
                val req = OneTimeWorkRequestBuilder<NighttimeIndexWorker>()
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    NighttimeScheduler.NEXT_NIGHT_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    req,
                )
            } else if (prefs.enablePeerComputeOffload) {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .setRequiresDeviceIdle(true)
                    .build()
                val req = OneTimeWorkRequestBuilder<NighttimePeerOffloadWorker>()
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    NighttimeScheduler.PEER_OFFLOAD_NEXT_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    req,
                )
            }
        }
        // Schedule tomorrow night's exact alarm
        NighttimeScheduler.scheduleExactNightAlarm(appCtx, forceNextDay = true)
    }
}
