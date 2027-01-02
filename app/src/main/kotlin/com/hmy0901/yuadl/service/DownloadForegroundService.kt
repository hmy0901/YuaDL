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
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Android 12-17 (`minSdk 31`, `targetSdk 36`) compliant Foreground Service for active downloads
 * (`dataSync`) and local slideshow synthesis (`mediaProcessing` on API 35+).
 *
 * Beta.9 root-cause fixes:
 * - Single deduplicated summary collector (eliminates Beta.8 multi-collector leak on batch starts).
 * - Startup grace + live orchestrator/Room work check (eliminates premature self-stop on stale 0/0 initial StateFlow emission).
 * - Strictly bounded `PARTIAL_WAKE_LOCK` held ONLY while bytes/frames are actively running, immediately released on idle/waiting/pause/cancel/timeout/destroy.
 * - Interactive lock-screen/shade Pause & Cancel controls.
 * - Strict Android 15/16/17 `onTimeout` compliance: releases wake lock, moves active tasks to `WAITING_FOR_SYSTEM` (never user `PAUSED`), schedules WorkManager recovery, and calls `stopSelf(startId)` immediately.
 */
class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var summaryCollectorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastWakeLockRefreshElapsedMs: Long = 0L
    private var serviceStartedElapsedMs: Long = 0L
    private var seenActiveWork: Boolean = false
    private var currentFgsType: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
        serviceStartedElapsedMs = SystemClock.elapsedRealtime()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? YuaApplication
        val orchestrator = app?.container?.downloadOrchestrator

        when (intent?.action) {
            ACTION_STOP -> {
                orchestrator?.recordGlobalLifecycleEvent("FGS_STOP_REQUESTED", "action=STOP")
                releaseWakeLock("action_stop")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_ALL -> {
                orchestrator?.recordGlobalLifecycleEvent("NOTIF_ACTION_PAUSE_ALL", "user_notification")
                orchestrator?.pauseAllActiveByUser()
                releaseWakeLock("notif_pause_all")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ALL -> {
                orchestrator?.recordGlobalLifecycleEvent("NOTIF_ACTION_CANCEL_ALL", "user_notification")
                orchestrator?.cancelAllActiveByUser()
                releaseWakeLock("notif_cancel_all")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val currentSummary = orchestrator?.summary?.value ?: ActiveTransferSummary(activeCount = 1)
        val desiredType = resolveFgsType(
            hasComposingWork = currentSummary.hasComposingWork,
            hasTransferWork = currentSummary.activeCount > 0 || currentSummary.queuedCount > 0 || !currentSummary.hasComposingWork
        )
        val initialNotif = buildTransferNotification(
            context = this,
            summary = if (currentSummary.activeCount == 0 && currentSummary.queuedCount == 0) {
                currentSummary.copy(activeCount = 1)
            } else {
                currentSummary
            }
        )
        startForegroundCompat(NOTIFICATION_ID, initialNotif, desiredType)
        currentFgsType = desiredType
        serviceStartedElapsedMs = SystemClock.elapsedRealtime()
        orchestrator?.recordGlobalLifecycleEvent("FGS_STARTED", "type=$desiredType active=${currentSummary.activeCount} queued=${currentSummary.queuedCount}")

        if (summaryCollectorJob == null && orchestrator != null) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            summaryCollectorJob = serviceScope.launch {
                orchestrator.summary.collect { summary ->
                    val hasActiveOrQueued = summary.activeCount > 0 || summary.queuedCount > 0
                    if (hasActiveOrQueued) {
                        seenActiveWork = true
                        ensureBoundedWakeLock(orchestrator)
                        val nextType = resolveFgsType(
                            hasComposingWork = summary.hasComposingWork,
                            hasTransferWork = summary.activeCount > 0 || summary.queuedCount > 0
                        )
                        val notif = buildTransferNotification(this@DownloadForegroundService, summary)
                        if (nextType != currentFgsType) {
                            val promoted = runCatching {
                                startForegroundCompat(NOTIFICATION_ID, notif, nextType)
                                currentFgsType = nextType
                                true
                            }.getOrDefault(false)
                            if (!promoted) {
                                nm.notify(NOTIFICATION_ID, notif)
                            }
                        } else {
                            nm.notify(NOTIFICATION_ID, notif)
                        }
                    } else {
                        // Guard against initial stale (0,0) StateFlow snapshot before Room emits newly inserted task!
                        val elapsed = SystemClock.elapsedRealtime() - serviceStartedElapsedMs
                        if (!seenActiveWork && elapsed < STARTUP_GRACE_MS) {
                            delay((STARTUP_GRACE_MS - elapsed).coerceIn(150L, STARTUP_GRACE_MS))
                        }
                        val stillWorking = orchestrator.hasInFlightOrQueuedWorkNow()
                        if (!stillWorking) {
                            orchestrator.recordGlobalLifecycleEvent(
                                "FGS_STOPPED_IDLE",
                                "waitingNet=${summary.waitingNetworkCount} waitingSys=${summary.waitingSystemCount}"
                            )
                            releaseWakeLock("idle")
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+/16/17 strict compliance: release resources, hand off to WorkManager, and stop immediately!
        releaseWakeLock("onTimeout_$fgsType")
        val app = application as? YuaApplication
        app?.container?.downloadOrchestrator?.handleForegroundServiceTimeout(fgsType)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        releaseWakeLock("onDestroy")
        summaryCollectorJob?.cancel()
        summaryCollectorJob = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(id: Int, notification: Notification, fgsType: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notification, fgsType)
        } else {
            startForeground(id, notification)
        }
    }

    private fun resolveFgsType(hasComposingWork: Boolean, hasTransferWork: Boolean): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return when {
                hasComposingWork && hasTransferWork ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                hasComposingWork -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
        }
        return ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    }

    private fun ensureBoundedWakeLock(orchestrator: DownloadOrchestrator) {
        val now = SystemClock.elapsedRealtime()
        val existing = wakeLock
        if (existing != null && existing.isHeld && (now - lastWakeLockRefreshElapsedMs) < WAKELOCK_REFRESH_INTERVAL_MS) {
            return
        }
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = existing ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            val wasHeld = wl.isHeld
            wl.acquire(WAKELOCK_TIMEOUT_MS)
            lastWakeLockRefreshElapsedMs = now
            if (!wasHeld) {
                orchestrator.recordGlobalLifecycleEvent("WAKELOCK_ACQUIRED", "timeoutMs=$WAKELOCK_TIMEOUT_MS")
            }
        }
    }

    private fun releaseWakeLock(reason: String) {
        val wl = wakeLock ?: return
        runCatching {
            if (wl.isHeld) {
                wl.release()
                val app = application as? YuaApplication
                app?.container?.downloadOrchestrator?.recordGlobalLifecycleEvent("WAKELOCK_RELEASED", "reason=$reason")
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "yuadl_downloads"
        const val NOTIFICATION_ID = 2048
        const val ACTION_STOP = "com.hmy0901.yuadl.ACTION_STOP_FGS"
        const val ACTION_PAUSE_ALL = "com.hmy0901.yuadl.ACTION_PAUSE_ALL"
        const val ACTION_CANCEL_ALL = "com.hmy0901.yuadl.ACTION_CANCEL_ALL"

        private const val STARTUP_GRACE_MS = 2_500L
        private const val WAKELOCK_TAG = "YuaDL:ActiveTransfer"
        private const val WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L // Hard 10-minute upper bound per refresh
        private const val WAKELOCK_REFRESH_INTERVAL_MS = 3L * 60L * 1000L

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

        fun startOrUpdate(context: Context): Boolean {
            val intent = Intent(context, DownloadForegroundService::class.java)
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun buildTransferNotification(context: Context, summary: ActiveTransferSummary): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPi = PendingIntent.getActivity(
                context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val pausePi = PendingIntent.getService(
                context,
                1,
                Intent(context, DownloadForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val cancelPi = PendingIntent.getService(
                context,
                2,
                Intent(context, DownloadForegroundService::class.java).apply { action = ACTION_CANCEL_ALL },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val locCtx = ContextCompat.getContextForLanguage(context)
            val speedText = formatSpeed(summary.totalSpeedBytesPerSec)
            val etaText = summary.minEtaSeconds?.let { formatEta(it) } ?: "--"
            val title = if (summary.currentTitle.isNotBlank()) {
                summary.currentTitle
            } else {
                locCtx.getString(R.string.notification_downloading_title)
            }
            val stagePrefix = when {
                summary.hasComposingWork -> "${locCtx.getString(R.string.status_composing)} · "
                summary.currentStage.isNotBlank() -> "${summary.currentStage} · "
                else -> ""
            }
            val batchSuffix = if (summary.totalBatchItems > 1) {
                " (${summary.completedBatchItems}/${summary.totalBatchItems})"
            } else ""
            val contentText = stagePrefix + locCtx.getString(
                R.string.notification_progress_content,
                summary.progressPercent,
                speedText,
                etaText,
                (summary.activeCount + summary.queuedCount).coerceAtLeast(1)
            ) + batchSuffix

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setProgress(100, summary.progressPercent, summary.progressPercent == 0)
                .setContentIntent(openPi)
                .addAction(android.R.drawable.ic_media_pause, locCtx.getString(R.string.action_pause), pausePi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, locCtx.getString(R.string.action_cancel), cancelPi)
                .build()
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
        val orchestrator = app.container.downloadOrchestrator
        orchestrator.recordGlobalLifecycleEvent("WORKER_STARTED", "attempt=$runAttemptCount")
        val needsRetry = orchestrator.runBackgroundRecoveryUntilSettled(trigger = "WORK_MANAGER")
        orchestrator.recordGlobalLifecycleEvent("WORKER_FINISHED", "needsRetry=$needsRetry attempt=$runAttemptCount")
        return if (needsRetry && runAttemptCount < 6) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "yuadl_download_recovery"

        fun schedule(
            context: Context,
            wifiOnly: Boolean = false,
            initialDelayMs: Long = 0L,
            replaceExisting: Boolean = false
        ) {
            val netType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val builder = OneTimeWorkRequestBuilder<DownloadRecoveryWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(netType).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            if (initialDelayMs > 0L) {
                builder.setInitialDelay(initialDelayMs.coerceAtMost(300_000L), TimeUnit.MILLISECONDS)
            }
            val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, builder.build())
            }
        }

        fun scheduleImmediate(context: Context) = schedule(context, wifiOnly = false, initialDelayMs = 0L, replaceExisting = true)

        fun scheduleWhenWifiAvailable(context: Context) = schedule(context, wifiOnly = true, initialDelayMs = 0L, replaceExisting = true)

        fun cancelScheduled(context: Context) {
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) }
        }
    }
}
