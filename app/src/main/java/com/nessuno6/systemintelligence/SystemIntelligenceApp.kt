package com.nessuno6.systemintelligence

import android.app.Application
import com.nessuno6.systemintelligence.npu.ModelDownloadService
import com.nessuno6.systemintelligence.updater.GitHubUpdater
import com.nessuno6.systemintelligence.worker.NighttimeScheduler

class SystemIntelligenceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GitHubUpdater.ensureNotificationChannel(this)
        ModelDownloadService.ensureChannels(this)
        NighttimeScheduler.scheduleNighttimeIndexing(this)
        GitHubUpdater.scheduleDailyUpdateCheck(this)
    }
}
