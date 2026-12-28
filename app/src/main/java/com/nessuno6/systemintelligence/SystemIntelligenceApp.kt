package com.nessuno6.systemintelligence

import android.app.Application
import android.content.ComponentCallbacks2
import com.nessuno6.systemintelligence.npu.AiCorePromptEngine
import com.nessuno6.systemintelligence.npu.LocalLlmManager
import com.nessuno6.systemintelligence.npu.ModelDownloadService
import com.nessuno6.systemintelligence.npu.PersonalReplyGgufEngine
import com.nessuno6.systemintelligence.npu.PpOcrV5Engine
import com.nessuno6.systemintelligence.updater.GitHubUpdater
import com.nessuno6.systemintelligence.worker.NighttimeScheduler

class SystemIntelligenceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GitHubUpdater.ensureNotificationChannel(this)
        ModelDownloadService.ensureChannels(this)
        NighttimeScheduler.scheduleNighttimeIndexing(this)
        GitHubUpdater.scheduleDailyUpdateCheck(this)
        LocalLlmManager.cleanupLegacyOversizedModels(this)
        PpOcrV5Engine.cleanupUnusedModels(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Do NOT unload on TRIM_MEMORY_UI_HIDDEN (20) or TRIM_MEMORY_RUNNING_LOW (10) while
        // serving cross-app IPC (e.g. My Collection), otherwise the engine gets torn down
        // in the gap between Analyze and ProposeActions and reloads 5.6 GB twice.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = true)
            PersonalReplyGgufEngine.unloadIfIdleAsync(respectGracePeriod = true)
            AiCorePromptEngine.closeIfIdleAsync()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = true)
        PersonalReplyGgufEngine.unloadIfIdleAsync(respectGracePeriod = true)
        AiCorePromptEngine.closeIfIdleAsync()
    }
}
