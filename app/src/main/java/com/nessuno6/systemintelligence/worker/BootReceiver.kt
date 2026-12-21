package com.nessuno6.systemintelligence.worker

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nessuno6.systemintelligence.updater.GitHubUpdater

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                NighttimeScheduler.scheduleNighttimeIndexing(context)
                GitHubUpdater.scheduleDailyUpdateCheck(context)
            }
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                NighttimeScheduler.scheduleNighttimeIndexing(context)
            }
        }
    }
}
