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
        // IntelligenceNotificationListenerService keeps this process at oom_adj=100 (perceptible),
        // so Android delivers TRIM_MEMORY_RUNNING_LOW (10) / TRIM_MEMORY_RUNNING_CRITICAL (15)
        // rather than TRIM_MEMORY_BACKGROUND (40) when system RAM runs low.
        // Still skip TRIM_MEMORY_UI_HIDDEN (20) so switching apps during cross-app IPC doesn't
        // prematurely tear down a warm engine mid-workflow.
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = false)
                PersonalReplyGgufEngine.unloadIfIdleAsync(respectGracePeriod = false)
                AiCorePromptEngine.closeIfIdleAsync()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = true)
                PersonalReplyGgufEngine.unloadIfIdleAsync(respectGracePeriod = true)
                AiCorePromptEngine.closeIfIdleAsync()
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        LocalLlmManager.unloadIfIdleAsync(respectGracePeriod = false)
        PersonalReplyGgufEngine.unloadIfIdleAsync(respectGracePeriod = false)
        AiCorePromptEngine.closeIfIdleAsync()
    }
}
