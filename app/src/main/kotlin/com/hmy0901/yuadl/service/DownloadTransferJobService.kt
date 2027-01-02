package com.hmy0901.yuadl.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.hmy0901.yuadl.YuaApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android 14+ (API 34+) User-Initiated Data Transfer Job anchor complementing [DownloadForegroundService].
 * Shares the SINGLE-OWNER [DownloadOrchestrator] task registry so jobs never duplicate active downloads,
 * and allows Android/Samsung OS to manage long user-initiated transfers cleanly across lock-screen &
 * network transitions without violating background FGS restrictions.
 */
class DownloadTransferJobService : JobService() {

    private val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeRunner: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as? YuaApplication ?: return false
        val orchestrator = app.container.downloadOrchestrator

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            DownloadForegroundService.ensureNotificationChannel(this)
            val notification = DownloadForegroundService.buildTransferNotification(
                context = this,
                summary = orchestrator.summary.value
            )
            runCatching {
                setNotification(
                    params,
                    JOB_NOTIFICATION_ID,
                    notification,
                    JobService.JOB_END_NOTIFICATION_POLICY_REMOVE
                )
            }
        }

        orchestrator.recordGlobalLifecycleEvent("UIDT_JOB_STARTED", "jobId=${params.jobId}")
        activeRunner?.cancel()
        activeRunner = jobScope.launch {
            val needsReschedule = runCatching {
                orchestrator.runBackgroundRecoveryUntilSettled(trigger = "UIDT_JOB")
            }.getOrDefault(true)
            orchestrator.recordGlobalLifecycleEvent("UIDT_JOB_FINISHED", "needsReschedule=$needsReschedule")
            jobFinished(params, needsReschedule)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val stopReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.stopReason else -1
        activeRunner?.cancel()
        activeRunner = null
        val app = application as? YuaApplication
        val shouldReschedule = app?.container?.downloadOrchestrator?.handleBackgroundJobStopped(stopReason) ?: false
        return shouldReschedule
    }

    override fun onDestroy() {
        jobScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val JOB_ID_USER_TRANSFER = 3048
        private const val JOB_NOTIFICATION_ID = 2049

        /**
         * Schedules a single deduplicated User-Initiated Data Transfer Job on API 34+ when the user
         * starts a download while the app is visible. Safely no-ops on API 31-33 or if called when
         * backgrounded (where WorkManager handles deferred recovery legally).
         */
        fun scheduleUserInitiatedIfSupported(
            context: Context,
            estimatedBytes: Long,
            wifiOnly: Boolean
        ): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return false
            val netBuilder = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (wifiOnly) {
                netBuilder.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
            val safeBytes = estimatedBytes.coerceIn(256L * 1024L, 10L * 1024L * 1024L * 1024L)
            return runCatching {
                val info = JobInfo.Builder(
                    JOB_ID_USER_TRANSFER,
                    ComponentName(context, DownloadTransferJobService::class.java)
                )
                    .setUserInitiated(true)
                    .setRequiredNetwork(netBuilder.build())
                    .setEstimatedNetworkBytes(safeBytes, 0L)
                    .setBackoffCriteria(15_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build()
                scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
            }.getOrDefault(false)
        }

        fun cancelScheduled(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            runCatching { scheduler.cancel(JOB_ID_USER_TRANSFER) }
        }
    }
}
