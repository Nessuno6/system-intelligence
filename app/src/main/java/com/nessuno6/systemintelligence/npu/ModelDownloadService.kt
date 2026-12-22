package com.nessuno6.systemintelligence.npu

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nessuno6.systemintelligence.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Foreground service that downloads large on-device LiteRT-LM models reliably in the background
 * with a live system progress notification and a Cancel action.
 */
class ModelDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        when (intent?.action) {
            ACTION_CANCEL -> {
                LocalLlmManager.cancelDownloadInternal()
                activeJob?.cancel()
                activeJob = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                NotificationManagerCompat.from(this).cancel(NOTIF_ID_PROGRESS)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID) ?: LocalLlmManager.OVERNIGHT_MODEL.id
                val spec = LocalLlmManager.CATALOG.firstOrNull { it.id == modelId }
                    ?: LocalLlmManager.OVERNIGHT_MODEL
                if (activeJob?.isActive == true) {
                    return START_NOT_STICKY
                }
                startForegroundSafe(
                    buildProgressNotification(
                        title = "Downloading ${spec.name}",
                        text = "Starting…",
                        progressPct = 0,
                        indeterminate = true,
                    ),
                )
                activeJob = scope.launch {
                    var lastNotifyMs = 0L
                    var lastPct = -1
                    val outcome = LocalLlmManager.downloadModelBlocking(
                        context = applicationContext,
                        spec = spec,
                        onBytes = { copied, total ->
                            val now = System.currentTimeMillis()
                            val pct = if (total > 0L) ((copied * 100L) / total).toInt().coerceIn(0, 100) else -1
                            if (now - lastNotifyMs >= 500L || (pct in 0..100 && pct != lastPct && pct == 100)) {
                                lastNotifyMs = now
                                lastPct = pct
                                val sub = if (total > 0L) {
                                    "${formatGb(copied)} / ${formatGb(total)} • $pct%"
                                } else {
                                    "${formatGb(copied)} downloaded"
                                }
                                postProgressNotification(
                                    title = "Downloading ${spec.name}",
                                    text = sub,
                                    progressPct = pct.coerceAtLeast(0),
                                    indeterminate = total <= 0L,
                                )
                            }
                        },
                    )
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    NotificationManagerCompat.from(this@ModelDownloadService).cancel(NOTIF_ID_PROGRESS)
                    when (outcome) {
                        is LocalLlmManager.DownloadOutcome.Success -> {
                            postCompletionNotification(
                                title = "${spec.name} ready",
                                text = "Overnight analysis model downloaded",
                            )
                        }
                        is LocalLlmManager.DownloadOutcome.Cancelled -> Unit
                        is LocalLlmManager.DownloadOutcome.Failed -> {
                            postCompletionNotification(
                                title = "${spec.name} download failed",
                                text = outcome.reason,
                            )
                        }
                    }
                    activeJob = null
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundSafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID_PROGRESS,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID_PROGRESS, notification)
        }
    }

    private fun buildProgressNotification(
        title: String,
        text: String,
        progressPct: Int,
        indeterminate: Boolean,
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = Intent(this, ModelDownloadService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPending = PendingIntent.getService(
            this,
            102,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, progressPct.coerceIn(0, 100), indeterminate)
            .setContentIntent(openPending)
            .addAction(0, "Cancel", cancelPending)
            .build()
    }

    private fun postProgressNotification(
        title: String,
        text: String,
        progressPct: Int,
        indeterminate: Boolean,
    ) {
        if (!hasNotificationPermission(this)) return
        runCatching {
            NotificationManagerCompat.from(this).notify(
                NOTIF_ID_PROGRESS,
                buildProgressNotification(title, text, progressPct, indeterminate),
            )
        }
    }

    private fun postCompletionNotification(title: String, text: String) {
        if (!hasNotificationPermission(this)) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            103,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIF_ID_DONE, notif)
        }
    }

    companion object {
        const val CHANNEL_PROGRESS = "si_model_download_progress"
        const val CHANNEL_DONE = "si_model_download_done"
        const val NOTIF_ID_PROGRESS = 4101
        const val NOTIF_ID_DONE = 4102
        const val NOTIF_ID_AUX = 4103

        private const val ACTION_START = "com.nessuno6.systemintelligence.action.DOWNLOAD_MODEL_START"
        private const val ACTION_CANCEL = "com.nessuno6.systemintelligence.action.DOWNLOAD_MODEL_CANCEL"
        private const val EXTRA_MODEL_ID = "model_id"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                "Model downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Live progress while downloading on-device AI models"
                setShowBadge(false)
            }
            val doneChannel = NotificationChannel(
                CHANNEL_DONE,
                "Model download alerts",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Alerts when an on-device model finishes downloading"
            }
            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(doneChannel)
        }

        fun hasNotificationPermission(context: Context): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
        }

        fun start(context: Context, modelId: String) {
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            val intent = Intent(appCtx, ModelDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODEL_ID, modelId)
            }
            ContextCompat.startForegroundService(appCtx, intent)
        }

        fun cancel(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
            }
            runCatching { appCtx.startService(intent) }
        }

        /**
         * Posts/updates a lightweight progress notification for smaller setup downloads
         * (ArcFace, AICore embeddings, AICore Gemini Nano).
         */
        fun postAuxProgress(context: Context, title: String, text: String, progress: Float?) {
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            if (!hasNotificationPermission(appCtx)) return
            val pct = ((progress ?: 0f) * 100f).toInt().coerceIn(0, 100)
            val notif = NotificationCompat.Builder(appCtx, CHANNEL_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(100, pct, progress == null)
                .build()
            runCatching {
                NotificationManagerCompat.from(appCtx).notify(NOTIF_ID_AUX, notif)
            }
        }

        fun clearAuxProgress(context: Context) {
            runCatching {
                NotificationManagerCompat.from(context.applicationContext).cancel(NOTIF_ID_AUX)
            }
        }

        private fun formatGb(bytes: Long): String {
            return if (bytes >= 1_000_000_000L) {
                String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
            } else {
                String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0)
            }
        }
    }
}
