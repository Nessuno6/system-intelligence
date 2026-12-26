package com.nessuno6.systemintelligence.worker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.nessuno6.systemintelligence.data.IndexPreferences
import java.util.Calendar
import java.util.concurrent.TimeUnit

object NighttimeScheduler {
    const val PERIODIC_WORK_NAME = "system_intelligence_nighttime_periodic"
    const val NEXT_NIGHT_WORK_NAME = "system_intelligence_nighttime_next"
    const val PEER_OFFLOAD_PERIODIC_WORK_NAME = "system_intelligence_peer_offload_periodic"
    const val PEER_OFFLOAD_NEXT_WORK_NAME = "system_intelligence_peer_offload_next"
    const val MANUAL_WORK_NAME = "system_intelligence_manual_override"
    const val KEY_MANUAL_OVERRIDE = "manual_override"
    const val KEY_ONLY_SOURCE = "only_source"
    private const val EXACT_ALARM_REQ_CODE = 4201

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    fun isCharging(context: Context): Boolean {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        if (bm != null && bm.isCharging) return true
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    /** True whenever the screen is awake / the user is actively using the device. */
    fun isDeviceInUse(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isInteractive
    }

    /**
     * Pure logic check for whether [hourOfDay] (0..23) falls inside [startHour]..[endHour],
     * supporting overnight ranges that wrap past midnight (e.g. 22 -> 7).
     */
    fun isWithinNightWindow(startHour: Int, endHour: Int, hourOfDay: Int): Boolean {
        if (startHour == endHour) return true
        return if (startHour > endHour) {
            hourOfDay >= startHour || hourOfDay < endHour
        } else {
            hourOfDay in startHour until endHour
        }
    }

    fun isCurrentlyNightWindow(prefs: IndexPreferences, now: Calendar = Calendar.getInstance()): Boolean {
        val hour = now.get(Calendar.HOUR_OF_DAY)
        return isWithinNightWindow(prefs.nightStartHour, prefs.nightEndHour, hour)
    }

    fun computeDelayUntilNextNightWindowMs(
        startHour: Int,
        endHour: Int,
        now: Calendar = Calendar.getInstance(),
    ): Long {
        if (isWithinNightWindow(startHour, endHour, now.get(Calendar.HOUR_OF_DAY))) {
            return 0L
        }
        val target = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, startHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now.timeInMillis) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return (target.timeInMillis - now.timeInMillis).coerceAtLeast(0L)
    }

    fun scheduleNighttimeIndexing(context: Context) {
        val appCtx = context.applicationContext
        val prefs = IndexPreferences(appCtx)
        val wm = WorkManager.getInstance(appCtx)

        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .build()

        // 1. Recurring nightly check
        val periodic = PeriodicWorkRequestBuilder<NighttimeIndexWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInitialDelay(
                computeDelayUntilNextNightWindowMs(prefs.nightStartHour, prefs.nightEndHour),
                TimeUnit.MILLISECONDS,
            )
            .build()

        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic,
        )

        // 2. One-shot targeting the very next charging + idle + night window
        val delayMs = computeDelayUntilNextNightWindowMs(prefs.nightStartHour, prefs.nightEndHour)
        val nextNight = OneTimeWorkRequestBuilder<NighttimeIndexWorker>()
            .setConstraints(constraints)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()

        wm.enqueueUniqueWork(
            NEXT_NIGHT_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            nextNight,
        )

        // 3. Unplugged nighttime peer-offload worker (Nvidia Pair-style: offloads raw data to a charging peer over BES)
        if (prefs.enablePeerComputeOffload) {
            val offloadConstraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(true)
                .build()
            val offloadPeriodic = PeriodicWorkRequestBuilder<NighttimePeerOffloadWorker>(24, TimeUnit.HOURS)
                .setConstraints(offloadConstraints)
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            wm.enqueueUniquePeriodicWork(
                PEER_OFFLOAD_PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                offloadPeriodic,
            )
            val offloadNext = OneTimeWorkRequestBuilder<NighttimePeerOffloadWorker>()
                .setConstraints(offloadConstraints)
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            wm.enqueueUniqueWork(
                PEER_OFFLOAD_NEXT_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                offloadNext,
            )
        }

        // 4. Exact alarm wake-up when "Alarms & reminders" permission is granted
        scheduleExactNightAlarm(appCtx, forceNextDay = false)
    }

    fun scheduleExactNightAlarm(context: Context, forceNextDay: Boolean = false) {
        val appCtx = context.applicationContext
        if (!canScheduleExactAlarms(appCtx)) return
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val prefs = IndexPreferences(appCtx)
        val now = Calendar.getInstance()
        val target = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, prefs.nightStartHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (forceNextDay || timeInMillis <= now.timeInMillis + 60_000L) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val pi = PendingIntent.getBroadcast(
            appCtx,
            EXACT_ALARM_REQ_CODE,
            Intent(appCtx, NighttimeAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
        }
    }

    fun triggerManualIndexNow(context: Context, onlySource: String? = null) {
        val data = Data.Builder()
            .putBoolean(KEY_MANUAL_OVERRIDE, true)
            .apply { if (onlySource != null) putString(KEY_ONLY_SOURCE, onlySource) }
            .build()
        val req = OneTimeWorkRequestBuilder<NighttimeIndexWorker>()
            .setInputData(data)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            MANUAL_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            req,
        )
    }

    fun stopActiveIndexing(context: Context) {
        com.nessuno6.systemintelligence.indexer.IndexingCoordinator.requestStop()
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(MANUAL_WORK_NAME)
    }

    fun formatWindow(startHour: Int, endHour: Int): String =
        "${startHour.toString().padStart(2, '0')}:00 – ${endHour.toString().padStart(2, '0')}:00"
}
