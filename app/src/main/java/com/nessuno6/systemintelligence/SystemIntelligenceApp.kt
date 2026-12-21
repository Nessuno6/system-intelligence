package com.nessuno6.systemintelligence

import android.app.Application
import com.nessuno6.systemintelligence.updater.GitHubUpdater
import com.nessuno6.systemintelligence.worker.NighttimeScheduler

class SystemIntelligenceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GitHubUpdater.ensureNotificationChannel(this)
        NighttimeScheduler.scheduleNighttimeIndexing(this)
        GitHubUpdater.scheduleDailyUpdateCheck(this)
    }
}
