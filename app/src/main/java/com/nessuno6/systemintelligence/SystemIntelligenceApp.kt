package com.nessuno6.systemintelligence

import android.app.Application
import android.content.ComponentCallbacks2
import com.nessuno6.systemintelligence.npu.AiCorePromptEngine
import com.nessuno6.systemintelligence.npu.LocalLlmManager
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

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            LocalLlmManager.unloadIfIdleAsync()
            AiCorePromptEngine.close()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        LocalLlmManager.unloadIfIdleAsync()
        AiCorePromptEngine.close()
    }
}
