package com.hmy0901.yuadl.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.database.DownloadTaskDao
import com.hmy0901.yuadl.core.database.DownloadTaskEntity
import com.hmy0901.yuadl.core.database.HistoryDao
import com.hmy0901.yuadl.core.database.HistoryEntity
import com.hmy0901.yuadl.core.downloader.DownloadControlHandle
import com.hmy0901.yuadl.core.downloader.DownloadEngine
import com.hmy0901.yuadl.core.downloader.DownloadPhase
import com.hmy0901.yuadl.core.downloader.DownloadResult
import com.hmy0901.yuadl.core.downloader.FilenameFormatter
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.DownloadStatus
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.media.StorageExporter
import com.hmy0901.yuadl.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed class EnqueueOutcome {
    data class Enqueued(val taskId: String) : EnqueueOutcome()
    data class DuplicateInQueue(val existingTaskId: String) : EnqueueOutcome()
    data class DuplicateInHistory(val historyId: String, val fileName: String) : EnqueueOutcome()
}

data class ActiveTransferSummary(
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val currentTitle: String = "",
    val progressPercent: Int = 0,
    val totalSpeedBytesPerSec: Long = 0L,
    val minEtaSeconds: Long? = null
)

class DownloadOrchestrator(
    private val context: Context,
    private val taskDao: DownloadTaskDao,
    private val historyDao: HistoryDao,
    private val settingsRepository: SettingsRepository,
    private val downloadEngine: DownloadEngine,
    private val storageExporter: StorageExporter
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val activeHandles = ConcurrentHashMap<String, DownloadControlHandle>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val tempDir: File by lazy {
        File(context.filesDir, "download_staging").apply { mkdirs() }
    }

    private val _summary = MutableStateFlow(ActiveTransferSummary())
    val summary: StateFlow<ActiveTransferSummary> = _summary.asStateFlow()

    val tasksFlow: Flow<List<DownloadTaskEntity>> = taskDao.observeAll()
    val historyFlow: Flow<List<HistoryEntity>> = historyDao.observeAll()

    init {
        scope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                downloadEngine.updateConcurrency(settings.maxConcurrentDownloads)
            }
        }
        scope.launch {
            taskDao.observeAll().collect { list ->
                val active = list.filter { it.status == DownloadStatus.DOWNLOADING.name || it.status == DownloadStatus.MUXING.name || it.status == DownloadStatus.VERIFYING.name }
                val queued = list.filter { it.status == DownloadStatus.QUEUED.name }
                val firstActive = active.firstOrNull()
                val pct = firstActive?.let { t ->
                    val tot = t.totalBytes ?: 0L
                    if (tot > 0L) ((t.downloadedBytes * 100L) / tot).toInt().coerceIn(0, 100) else 0
                } ?: 0
                _summary.value = ActiveTransferSummary(
                    activeCount = active.size,
                    queuedCount = queued.size,
                    currentTitle = firstActive?.title.orEmpty(),
                    progressPercent = pct,
                    totalSpeedBytesPerSec = active.sumOf { it.speedBytesPerSec },
                    minEtaSeconds = active.mapNotNull { it.etaSeconds }.minOrNull()
                )
            }
        }
    }

    suspend fun enqueue(
        item: MediaItem,
        format: MediaFormat,
        allowDuplicateHistory: Boolean = false
    ): EnqueueOutcome {
        val activeDup = taskDao.findActiveDuplicate(item.platform.name, item.id, format.id)
        if (activeDup != null) {
            return EnqueueOutcome.DuplicateInQueue(activeDup.taskId)
        }
        if (!allowDuplicateHistory) {
            val histDup = historyDao.findByPlatformAndItemId(item.platform.name, item.id)
            if (histDup != null) {
                return EnqueueOutcome.DuplicateInHistory(histDup.id, histDup.fileName)
            }
        }

        val settings = settingsRepository.settingsFlow.first()
        val taskId = UUID.randomUUID().toString()
        val fileName = FilenameFormatter.formatFilename(item, format, settings.filenameTemplate)
        val stagingFile = File(tempDir, "${taskId}_$fileName")
        val now = System.currentTimeMillis()

        val entity = DownloadTaskEntity(
            taskId = taskId,
            platform = item.platform.name,
            itemId = item.id,
            formatId = format.id,
            sourceUrl = item.sourceUrl,
            canonicalUrl = item.canonicalUrl,
            title = item.title,
            authorName = item.authorName,
            coverUrl = item.coverUrl,
            formatLabel = format.formatLabel,
            qualityTier = format.qualityTierLabel,
            videoUrl = format.videoUrl,
            audioUrl = format.audioUrl,
            backupUrlsJson = json.encodeToString(format.backupUrls),
            headersJson = json.encodeToString(format.httpHeaders),
            deliveryType = format.deliveryType.name,
            watermarkStatus = format.watermarkStatus.name,
            targetFileName = fileName,
            tempFilePath = stagingFile.absolutePath,
            outputUriOrPath = null,
            status = DownloadStatus.QUEUED.name,
            downloadedBytes = 0L,
            totalBytes = format.effectiveFileSizeBytes,
            speedBytesPerSec = 0L,
            etaSeconds = null,
            errorMessage = null,
            recoverableVideoTempPath = null,
            recoverableAudioTempPath = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )

        taskDao.upsert(entity)
        startTask(taskId)
        return EnqueueOutcome.Enqueued(taskId)
    }

    fun recoverInterruptedTasksOnStartup() {
        scope.launch {
            val recoverable = taskDao.getRecoverableTasks()
            for (task in recoverable) {
                if (task.status == DownloadStatus.DOWNLOADING.name ||
                    task.status == DownloadStatus.MUXING.name ||
                    task.status == DownloadStatus.VERIFYING.name ||
                    task.status == DownloadStatus.QUEUED.name
                ) {
                    taskDao.updateStatusAndError(
                        taskId = task.taskId,
                        status = DownloadStatus.QUEUED.name,
                        errorMessage = null,
                        recVideo = task.recoverableVideoTempPath,
                        recAudio = task.recoverableAudioTempPath,
                        updatedAt = System.currentTimeMillis()
                    )
                    startTask(task.taskId)
                }
            }
        }
    }

    fun startTask(taskId: String) {
        if (activeJobs[taskId]?.isActive == true) return
        DownloadForegroundService.startOrUpdate(context)

        val handle = DownloadControlHandle()
        activeHandles[taskId] = handle

        val job = scope.launch {
            try {
                executeTask(taskId, handle)
            } finally {
                activeHandles.remove(taskId)
                activeJobs.remove(taskId)
                if (activeJobs.isEmpty()) {
                    DownloadForegroundService.stopIfIdle(context)
                }
            }
        }
        activeJobs[taskId] = job
    }

    fun pauseTask(taskId: String) {
        activeHandles[taskId]?.pause()
        scope.launch {
            val existing = taskDao.getById(taskId) ?: return@launch
            if (existing.status == DownloadStatus.QUEUED.name || existing.status == DownloadStatus.DOWNLOADING.name) {
                taskDao.updateStatusAndError(
                    taskId = taskId,
                    status = DownloadStatus.PAUSED.name,
                    errorMessage = null,
                    recVideo = existing.recoverableVideoTempPath,
                    recAudio = existing.recoverableAudioTempPath,
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    fun resumeTask(taskId: String) {
        scope.launch {
            val existing = taskDao.getById(taskId) ?: return@launch
            taskDao.updateStatusAndError(
                taskId = taskId,
                status = DownloadStatus.QUEUED.name,
                errorMessage = null,
                recVideo = existing.recoverableVideoTempPath,
                recAudio = existing.recoverableAudioTempPath,
                updatedAt = System.currentTimeMillis()
            )
            startTask(taskId)
        }
    }

    fun retryTask(taskId: String) = resumeTask(taskId)

    fun cancelTask(taskId: String) {
        activeHandles[taskId]?.cancel()
        activeJobs[taskId]?.cancel()
        scope.launch {
            val existing = taskDao.getById(taskId)
            if (existing != null) {
                val staging = File(existing.tempFilePath)
                File(tempDir, "${staging.name}.yuadl.part").delete()
                staging.delete()
                existing.recoverableVideoTempPath?.let { File(it).delete() }
                existing.recoverableAudioTempPath?.let { File(it).delete() }
                taskDao.updateStatusAndError(
                    taskId = taskId,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = null,
                    recVideo = null,
                    recAudio = null,
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    fun pauseAllActiveForTimeoutAndHandoffToWorkManager() {
        val ids = activeHandles.keys.toList()
        ids.forEach { pauseTask(it) }
        DownloadRecoveryWorker.scheduleImmediate(context)
    }

    private fun locStr(resId: Int, vararg args: Any): String =
        ContextCompat.getContextForLanguage(context).getString(resId, *args)

    private suspend fun executeTask(taskId: String, handle: DownloadControlHandle) {
        val task = taskDao.getById(taskId) ?: return
        val settings = settingsRepository.settingsFlow.first()

        if (settings.wifiOnlyDownloads && !isOnUnmeteredWifi()) {
            taskDao.updateStatusAndError(
                taskId = taskId,
                status = DownloadStatus.PAUSED.name,
                errorMessage = locStr(R.string.error_wifi_only_paused),
                recVideo = task.recoverableVideoTempPath,
                recAudio = task.recoverableAudioTempPath,
                updatedAt = System.currentTimeMillis()
            )
            DownloadRecoveryWorker.scheduleWhenWifiAvailable(context)
            return
        }

        val backupUrls = runCatching { json.decodeFromString<List<String>>(task.backupUrlsJson) }.getOrDefault(emptyList())
        val headers = runCatching { json.decodeFromString<Map<String, String>>(task.headersJson) }.getOrDefault(emptyMap())
        val requestedResMatch = RESOLUTION_REGEX.find(task.formatLabel)
        val reqWidth = requestedResMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        val reqHeight = requestedResMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
        val format = MediaFormat(
            id = task.formatId,
            formatLabel = task.formatLabel,
            videoUrl = task.videoUrl,
            audioUrl = task.audioUrl,
            backupUrls = backupUrls,
            deliveryType = runCatching { StreamDeliveryType.valueOf(task.deliveryType) }.getOrDefault(StreamDeliveryType.PROGRESSIVE_MP4),
            httpHeaders = headers,
            watermarkStatus = runCatching { WatermarkStatus.valueOf(task.watermarkStatus) }.getOrDefault(WatermarkStatus.UNKNOWN),
            declared = DeclaredMediaMetadata(
                width = reqWidth,
                height = reqHeight,
                fileSizeBytes = task.totalBytes
            )
        )

        val stagingDest = File(task.tempFilePath)
        taskDao.updateProgress(
            taskId = taskId,
            status = DownloadStatus.DOWNLOADING.name,
            downloadedBytes = task.downloadedBytes,
            totalBytes = task.totalBytes,
            speed = 0L,
            eta = null,
            updatedAt = System.currentTimeMillis()
        )

        val result = downloadEngine.downloadFormat(
            format = format,
            destinationFile = stagingDest,
            tempDir = tempDir,
            control = handle,
            verifyIntegrity = true,
            onProgress = { progress ->
                val status = when (progress.phase) {
                    DownloadPhase.DOWNLOADING -> DownloadStatus.DOWNLOADING.name
                    DownloadPhase.MUXING -> DownloadStatus.MUXING.name
                    DownloadPhase.VERIFYING -> DownloadStatus.VERIFYING.name
                }
                scope.launch {
                    taskDao.updateProgress(
                        taskId = taskId,
                        status = status,
                        downloadedBytes = progress.downloadedBytes,
                        totalBytes = progress.totalBytes,
                        speed = progress.speedBytesPerSec,
                        eta = progress.etaSeconds,
                        updatedAt = System.currentTimeMillis()
                    )
                }
            }
        )

        val now = System.currentTimeMillis()
        when (result) {
            is DownloadResult.Completed -> {
                try {
                    val exported = storageExporter.exportVideo(result.outputFile, task.targetFileName, settings)
                    // Delete staging file only after successful export to MediaStore/SAF
                    result.outputFile.delete()
                    val meta = result.verifiedMetadata
                    val history = HistoryEntity(
                        id = taskId,
                        platform = task.platform,
                        itemId = task.itemId,
                        formatId = task.formatId,
                        sourceUrl = task.sourceUrl,
                        canonicalUrl = task.canonicalUrl,
                        title = task.title,
                        authorName = task.authorName,
                        coverUrl = task.coverUrl,
                        fileName = exported.finalFileName,
                        contentUri = exported.contentUri,
                        filePath = exported.filePath,
                        fileSizeBytes = result.fileSizeBytes,
                        durationMs = meta.durationMs,
                        width = meta.width,
                        height = meta.height,
                        fps = meta.fps,
                        videoCodec = meta.videoCodec.name,
                        audioCodec = meta.audioCodec.name,
                        videoBitrateBps = meta.videoBitrateBps,
                        audioBitrateBps = meta.audioBitrateBps,
                        totalBitrateBps = meta.totalBitrateBps,
                        dynamicRange = meta.dynamicRange.name,
                        container = meta.container,
                        watermarkStatus = task.watermarkStatus,
                        metadataVerified = meta.isIntegrityValid,
                        completedAtEpochMs = now
                    )
                    historyDao.insert(history)
                    taskDao.upsert(
                        task.copy(
                            status = DownloadStatus.COMPLETED.name,
                            downloadedBytes = result.fileSizeBytes,
                            totalBytes = result.fileSizeBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = 0L,
                            outputUriOrPath = exported.contentUri ?: exported.filePath,
                            errorMessage = null,
                            updatedAtEpochMs = now
                        )
                    )
                } catch (e: Exception) {
                    taskDao.updateStatusAndError(
                        taskId = taskId,
                        status = DownloadStatus.FAILED.name,
                        errorMessage = locStr(R.string.error_export_failed, e.message ?: "IO"),
                        recVideo = result.outputFile.absolutePath,
                        recAudio = null,
                        updatedAt = now
                    )
                }
            }
            is DownloadResult.QualityMismatchDetected -> {
                taskDao.updateStatusAndError(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = locStr(
                        R.string.error_quality_mismatch,
                        result.expectedResolution,
                        result.actualResolution
                    ),
                    recVideo = result.outputFile.absolutePath,
                    recAudio = null,
                    updatedAt = now
                )
            }
            is DownloadResult.Paused -> {
                taskDao.updateProgress(
                    taskId = taskId,
                    status = DownloadStatus.PAUSED.name,
                    downloadedBytes = result.downloadedBytes,
                    totalBytes = result.totalBytes,
                    speed = 0L,
                    eta = null,
                    updatedAt = now
                )
            }
            is DownloadResult.Cancelled -> {
                taskDao.updateStatusAndError(taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
            }
            is DownloadResult.InsufficientStorage -> {
                val needMb = result.requiredBytes / (1024 * 1024)
                val availMb = result.availableBytes / (1024 * 1024)
                taskDao.updateStatusAndError(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = locStr(R.string.error_insufficient_storage, needMb, availMb),
                    recVideo = null,
                    recAudio = null,
                    updatedAt = now
                )
            }
            is DownloadResult.MuxFailedRecoverable -> {
                taskDao.updateStatusAndError(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = locStr(R.string.error_mux_failed, result.reason),
                    recVideo = result.videoTempFile.absolutePath,
                    recAudio = result.audioTempFile.absolutePath,
                    updatedAt = now
                )
            }
            is DownloadResult.Failed -> {
                val localizedReason = if (result.reason.startsWith("Media integrity verification failed")) {
                    locStr(R.string.error_integrity_failed)
                } else {
                    result.reason
                }
                taskDao.updateStatusAndError(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = localizedReason,
                    recVideo = result.recoverableTempFile?.absolutePath,
                    recAudio = null,
                    updatedAt = now
                )
            }
        }
    }

    private fun isOnUnmeteredWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    suspend fun deleteHistoryItem(historyId: String, alsoDeleteFile: Boolean) {
        val item = historyDao.getById(historyId) ?: return
        if (alsoDeleteFile) {
            storageExporter.deleteExportedMedia(item.contentUri, item.filePath)
        }
        historyDao.deleteById(historyId)
    }

    suspend fun clearCompletedTasks() {
        taskDao.clearFinished()
    }

    companion object {
        private val RESOLUTION_REGEX = Regex("""(\d{3,4})x(\d{3,4})""")
    }
}
