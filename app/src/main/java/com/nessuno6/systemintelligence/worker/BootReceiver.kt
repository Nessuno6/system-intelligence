package com.nessuno6.systemintelligence.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nessuno6.systemintelligence.updater.GitHubUpdater

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            NighttimeScheduler.scheduleNighttimeIndexing(context)
            GitHubUpdater.scheduleDailyUpdateCheck(context)
        }
    }
}
