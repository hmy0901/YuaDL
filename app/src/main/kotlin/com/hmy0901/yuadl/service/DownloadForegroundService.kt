package com.hmy0901.yuadl.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hmy0901.yuadl.MainActivity
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.YuaApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android 12-17 compliant Foreground Service (dataSync) showing real-time progress,
 * speed, and ETA in notification shade, with graceful onTimeout handoff to WorkManager.
 */
class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val initial = buildNotification(ActiveTransferSummary(activeCount = 1))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, initial)
        }

        val app = application as YuaApplication
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        serviceScope.launch {
            app.container.downloadOrchestrator.summary.collect { summary ->
                if (summary.activeCount == 0 && summary.queuedCount == 0) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    nm.notify(NOTIFICATION_ID, buildNotification(summary))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+/16/17 dataSync timeout compliance: pause gracefully & hand off to WorkManager
        val app = application as? YuaApplication
        app?.container?.downloadOrchestrator?.pauseAllActiveForTimeoutAndHandoffToWorkManager()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(summary: ActiveTransferSummary): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val locCtx = ContextCompat.getContextForLanguage(this)
        val speedText = formatSpeed(summary.totalSpeedBytesPerSec)
        val etaText = summary.minEtaSeconds?.let { formatEta(it) } ?: "--"
        val title = if (summary.currentTitle.isNotBlank()) {
            summary.currentTitle
        } else {
            locCtx.getString(R.string.notification_downloading_title)
        }
        val contentText = locCtx.getString(
            R.string.notification_progress_content,
            summary.progressPercent,
            speedText,
            etaText,
            summary.activeCount + summary.queuedCount
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, summary.progressPercent, summary.progressPercent == 0)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "yuadl_downloads"
        const val NOTIFICATION_ID = 2048
        const val ACTION_STOP = "com.hmy0901.yuadl.ACTION_STOP_FGS"

        fun ensureNotificationChannel(context: Context) {
            val locCtx = ContextCompat.getContextForLanguage(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                locCtx.getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = locCtx.getString(R.string.notification_channel_downloads_desc)
            }
            nm.createNotificationChannel(ch)
        }

        fun startOrUpdate(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stopIfIdle(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        private fun formatSpeed(bps: Long): String = when {
            bps >= 1024L * 1024L -> String.format("%.1f MB/s", bps / (1024.0 * 1024.0))
            bps >= 1024L -> String.format("%.0f KB/s", bps / 1024.0)
            else -> "$bps B/s"
        }

        private fun formatEta(sec: Long): String = when {
            sec >= 3600L -> String.format("%dh %dm", sec / 3600L, (sec % 3600L) / 60L)
            sec >= 60L -> String.format("%dm %ds", sec / 60L, sec % 60L)
            else -> "${sec}s"
        }
    }
}

class DownloadRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? YuaApplication ?: return Result.failure()
        app.container.downloadOrchestrator.recoverInterruptedTasksOnStartup()
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "yuadl_download_recovery"

        fun scheduleImmediate(context: Context) {
            val req = OneTimeWorkRequestBuilder<DownloadRecoveryWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, req)
        }

        fun scheduleWhenWifiAvailable(context: Context) {
            val req = OneTimeWorkRequestBuilder<DownloadRecoveryWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
