package com.hmy0901.yuadl.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.hmy0901.yuadl.BuildConfig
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
import com.hmy0901.yuadl.core.downloader.ImageDownloadResult
import com.hmy0901.yuadl.core.downloader.VerifiedAssetCache
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.ImageHeaderParser
import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.media.MotionPhotoPackager
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import com.hmy0901.yuadl.core.model.DownloadStatus
import com.hmy0901.yuadl.core.model.DurationRounding
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.MotionAssetType
import com.hmy0901.yuadl.core.model.MotionDownloadMode
import com.hmy0901.yuadl.core.model.MotionPhotoOutputMode
import com.hmy0901.yuadl.core.model.MotionSlideshowPolicy
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.TransferStageTiming
import com.hmy0901.yuadl.core.model.TransferTelemetrySummary
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.media.AndroidSlideshowComposer
import com.hmy0901.yuadl.media.DeviceEncoderCapabilities
import com.hmy0901.yuadl.media.RealEncoderProbeResult
import com.hmy0901.yuadl.media.SlideshowAssetInput
import com.hmy0901.yuadl.media.SlideshowComposeResult
import com.hmy0901.yuadl.media.StorageExporter
import com.hmy0901.yuadl.settings.AppSettings
import com.hmy0901.yuadl.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

sealed class EnqueueOutcome {
    data class Enqueued(val taskId: String) : EnqueueOutcome()
    data class DuplicateInQueue(val existingTaskId: String) : EnqueueOutcome()
    data class DuplicateInHistory(val historyId: String, val fileName: String) : EnqueueOutcome()
}

data class BatchEnqueueOutcome(
    val batchId: String?,
    val enqueuedCount: Int,
    val skippedDuplicateCount: Int
)

sealed class RetryOutcome {
    data object Restarted : RetryOutcome()
    data class RequiresReparse(val url: String) : RetryOutcome()
    data object NotFound : RetryOutcome()
}

data class HistoryDeleteReport(
    val deletedRecords: Int,
    val deletedFiles: Int,
    val skippedSharedFiles: Int,
    val failedFileDeletes: Int
)

data class ActiveTransferSummary(
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val waitingNetworkCount: Int = 0,
    val waitingSystemCount: Int = 0,
    val hasComposingWork: Boolean = false,
    val currentStage: String = "",
    val currentTitle: String = "",
    val progressPercent: Int = 0,
    val totalSpeedBytesPerSec: Long = 0L,
    val minEtaSeconds: Long? = null,
    val completedBatchItems: Int = 0,
    val totalBatchItems: Int = 0
)

data class RefreshedTaskUrls(
    val videoUrl: String,
    val backupUrls: List<String> = emptyList(),
    val motionVideoUrl: String? = null,
    val motionBackupUrls: List<String> = emptyList()
)

private data class SlideshowFetchFailure(
    val stage: String,
    val message: String,
    val detail: String,
    val httpStatus: Int? = null,
    val isRecoverable: Boolean = false,
    val isUrlExpired: Boolean = false,
    val retryAfterSec: Long? = null
)

@Serializable
internal data class SlideshowPhotoSpec(
    val index: Int,
    val urls: List<String>,
    val headers: Map<String, String> = emptyMap(),
    val ext: String = "jpg",
    val isUnresizedOriginal: Boolean = false,
    val declaredWidth: Int? = null,
    val declaredHeight: Int? = null,
    val platform: String = "",
    val itemId: String = "",
    val variantId: String = "default",
    val motionType: String = MotionAssetType.STATIC_IMAGE.name,
    val motionVideoUrls: List<String> = emptyList(),
    val motionHeaders: Map<String, String> = emptyMap(),
    val motionVariantId: String = "default"
)

@Serializable
internal data class SlideshowTaskPayload(
    val photos: List<SlideshowPhotoSpec>,
    val audioUrls: List<String> = emptyList(),
    val audioHeaders: Map<String, String> = emptyMap(),
    val audioExt: String = "m4a",
    val options: SlideshowComposeOptions = SlideshowComposeOptions()
)

@Serializable
internal data class StagingAssetEntry(
    val fileName: String,
    val sourceUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val width: Int? = null,
    val height: Int? = null,
    val usedFallbackUrl: Boolean = false
)

@Serializable
internal data class SlideshowStagingManifest(
    val taskId: String,
    val optionsSignature: String,
    val photos: Map<Int, StagingAssetEntry> = emptyMap(),
    val motionVideos: Map<Int, StagingAssetEntry> = emptyMap(),
    val audio: StagingAssetEntry? = null,
    val updatedAtEpochMs: Long = 0L
)

class DownloadOrchestrator(
    private val context: Context,
    private val taskDao: DownloadTaskDao,
    private val historyDao: HistoryDao,
    private val settingsRepository: SettingsRepository,
    private val downloadEngine: DownloadEngine,
    private val storageExporter: StorageExporter,
    private val mediaInspector: MediaInspector,
    private val slideshowComposer: AndroidSlideshowComposer = AndroidSlideshowComposer(),
    private val verifiedAssetCache: VerifiedAssetCache = VerifiedAssetCache(File(context.filesDir, "verified_asset_cache")),
    private val assetRefresher: (suspend (DownloadTaskEntity) -> RefreshedTaskUrls?)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val activeHandles = ConcurrentHashMap<String, DownloadControlHandle>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val startingTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val systemDeferringTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val urlRefreshedThisAttempt = ConcurrentHashMap.newKeySet<String>()
    private val lastDbProgressWriteNs = ConcurrentHashMap<String, Long>()
    private val lastDbProgressState = ConcurrentHashMap<String, String>()
    private val globalLifecycleLock = Any()
    private val globalLifecycleEvents = ArrayDeque<BackgroundLifecycleEvent>()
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
                downloadEngine.updateSegmentedDownload(settings.enableSegmentedDownload)
            }
        }
        scope.launch {
            taskDao.observeAll().collect { list ->
                val active = list.filter { it.status in IN_FLIGHT_STATUS_NAMES }
                val queued = list.filter { it.status == DownloadStatus.QUEUED.name }
                val waitNet = list.count { it.status == DownloadStatus.WAITING_FOR_NETWORK.name }
                val waitSys = list.count { it.status == DownloadStatus.WAITING_FOR_SYSTEM.name }
                val hasComposing = active.any { it.status == DownloadStatus.COMPOSING.name }
                val firstActive = active.firstOrNull() ?: queued.firstOrNull()
                val activeBatchId = firstActive?.batchId
                val batchPeers = if (!activeBatchId.isNullOrBlank()) list.filter { it.batchId == activeBatchId } else emptyList()
                val batchCompleted = batchPeers.count { it.status == DownloadStatus.COMPLETED.name }
                val batchTotal = batchPeers.size
                val pct = if (batchTotal > 1) {
                    ((batchCompleted * 100) / batchTotal).coerceIn(0, 100)
                } else {
                    firstActive?.let { t ->
                        val tot = t.totalBytes ?: 0L
                        if (tot > 0L) ((t.downloadedBytes * 100L) / tot).toInt().coerceIn(0, 100) else 0
                    } ?: 0
                }
                val stageText = when (firstActive?.status) {
                    DownloadStatus.RESOLVING.name -> locStr(R.string.status_resolving)
                    DownloadStatus.PROBING.name -> locStr(R.string.status_probing)
                    DownloadStatus.RECOVERING.name -> locStr(R.string.status_recovering)
                    DownloadStatus.PACKAGING.name -> locStr(R.string.status_packaging)
                    DownloadStatus.VERIFYING.name -> locStr(R.string.status_verifying)
                    DownloadStatus.SAVING.name -> locStr(R.string.status_saving)
                    else -> ""
                }
                _summary.value = ActiveTransferSummary(
                    activeCount = active.size,
                    queuedCount = queued.size,
                    waitingNetworkCount = waitNet,
                    waitingSystemCount = waitSys,
                    hasComposingWork = hasComposing,
                    currentStage = stageText,
                    currentTitle = firstActive?.batchLabel?.takeIf { batchTotal > 1 } ?: firstActive?.title.orEmpty(),
                    progressPercent = pct,
                    totalSpeedBytesPerSec = active.sumOf { it.speedBytesPerSec },
                    minEtaSeconds = active.mapNotNull { it.etaSeconds }.minOrNull(),
                    completedBatchItems = batchCompleted,
                    totalBatchItems = batchTotal
                )
            }
        }
        registerConnectivityObserver()
    }

    private fun registerConnectivityObserver() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    recordGlobalLifecycleEvent("NET_AVAILABLE", "network_callback")
                    resumeEligibleWaitingTasksAsync(trigger = "NET_AVAILABLE", allowForegroundOnlyWork = false)
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        resumeEligibleWaitingTasksAsync(trigger = "NET_VALIDATED", allowForegroundOnlyWork = false)
                    }
                }

                override fun onLost(network: Network) {
                    recordGlobalLifecycleEvent("NET_LOST", "network_callback")
                }
            })
        }
    }

    fun recordGlobalLifecycleEvent(event: String, detail: String = "") {
        val ev = BackgroundLifecycleEvent(
            monotonicMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.nanoTime() / 1_000_000L),
            wallEpochMs = System.currentTimeMillis(),
            event = event,
            detail = DiagnosticsSanitizer.sanitize(detail).take(180)
        )
        synchronized(globalLifecycleLock) {
            globalLifecycleEvents.addLast(ev)
            while (globalLifecycleEvents.size > 32) globalLifecycleEvents.removeFirst()
        }
    }

    private fun formatGlobalEventsBlock(): String {
        val snap = synchronized(globalLifecycleLock) { globalLifecycleEvents.toList() }
        if (snap.isEmpty()) return ""
        return buildString {
            appendLine("--- Service & Background Process Events ---")
            snap.takeLast(12).forEach { ev ->
                appendLine("+${ev.monotonicMs}ms [${ev.event}] ${ev.detail}".trimEnd())
            }
        }
    }

    fun collectBackgroundHealthSnapshot(): BackgroundSystemSnapshot =
        BackgroundHealthDiagnostics.collectSnapshot(context)

    suspend fun hasInFlightOrQueuedWorkNow(): Boolean {
        if (activeJobs.values.any { it.isActive } || startingTaskIds.isNotEmpty()) return true
        return runCatching { taskDao.countInFlightOrQueued() > 0 }.getOrDefault(false)
    }

    fun onAppForegrounded() {
        recordGlobalLifecycleEvent("APP_FOREGROUNDED", "MainActivity.onResume")
        resumeEligibleWaitingTasksAsync(trigger = "APP_FOREGROUND", allowForegroundOnlyWork = true)
    }

    private fun resumeEligibleWaitingTasksAsync(trigger: String, allowForegroundOnlyWork: Boolean) {
        scope.launch {
            val settings = settingsRepository.settingsFlow.first()
            val snap = BackgroundHealthDiagnostics.collectSnapshot(context)
            val now = System.currentTimeMillis()
            val recoverable = taskDao.getAutoRecoverableTasks()
            var startedAny = false
            for (task in recoverable) {
                if (activeJobs[task.taskId]?.isActive == true || task.taskId in startingTaskIds) continue
                when (task.status) {
                    DownloadStatus.WAITING_FOR_NETWORK.name -> {
                        if (!snap.networkConnected) continue
                        if (settings.wifiOnlyDownloads && !snap.networkUnmetered) continue
                        if (!allowForegroundOnlyWork && (task.nextRetryAtEpochMs ?: 0L) > now) continue
                        val updatedEvents = BackgroundHealthDiagnostics.appendEventJson(task.backgroundEventsJson, "AUTO_RESUME", "trigger=$trigger")
                        taskDao.updateWaitState(
                            taskId = task.taskId,
                            status = DownloadStatus.RECOVERING.name,
                            waitReason = null,
                            errorMessage = null,
                            autoRetryCount = task.autoRetryCount,
                            nextRetryAtEpochMs = null,
                            lastHttpStatus = task.lastHttpStatus,
                            expectedValidator = task.expectedValidator,
                            backgroundEventsJson = updatedEvents,
                            diagnosticReport = task.diagnosticReport,
                            updatedAt = now
                        )
                        startTask(task.taskId, isUserInitiatedForeground = allowForegroundOnlyWork)
                        startedAny = true
                    }
                    DownloadStatus.WAITING_FOR_SYSTEM.name -> {
                        if (task.waitReason == WAIT_REASON_BACKGROUND_CODEC && !allowForegroundOnlyWork && !snap.screenInteractive) {
                            continue
                        }
                        if (!allowForegroundOnlyWork && (task.nextRetryAtEpochMs ?: 0L) > now) continue
                        val updatedEvents = BackgroundHealthDiagnostics.appendEventJson(task.backgroundEventsJson, "AUTO_RESUME", "trigger=$trigger")
                        taskDao.updateWaitState(
                            taskId = task.taskId,
                            status = DownloadStatus.RECOVERING.name,
                            waitReason = null,
                            errorMessage = null,
                            autoRetryCount = task.autoRetryCount,
                            nextRetryAtEpochMs = null,
                            lastHttpStatus = task.lastHttpStatus,
                            expectedValidator = task.expectedValidator,
                            backgroundEventsJson = updatedEvents,
                            diagnosticReport = task.diagnosticReport,
                            updatedAt = now
                        )
                        startTask(task.taskId, isUserInitiatedForeground = allowForegroundOnlyWork)
                        startedAny = true
                    }
                    else -> Unit
                }
            }
            if (startedAny && allowForegroundOnlyWork) {
                DownloadForegroundService.startOrUpdate(context)
            }
        }
    }

    fun queryDeviceEncoderCapabilities(): DeviceEncoderCapabilities =
        slideshowComposer.queryDeviceCapabilities()

    fun buildSlideshowPreviewPlan(
        photoDimensions: List<PhotoDimension>,
        options: SlideshowComposeOptions,
        audioDurationMs: Long?,
        deviceCaps: DeviceEncoderCapabilities?,
        rejectedRealProbeSize: Triple<Int, Int, String>? = null
    ): SlideshowPlan = slideshowComposer.buildPreviewPlan(
        photoDimensions = photoDimensions,
        options = options,
        audioDurationMs = audioDurationMs,
        deviceCaps = deviceCaps,
        rejectedRealProbeSize = rejectedRealProbeSize
    )

    suspend fun probeSlideshowEncoderConfigureStart(
        constraint: EncoderConstraint,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int
    ): RealEncoderProbeResult = slideshowComposer.probeRealEncoderConfigureStart(
        constraint = constraint,
        width = width,
        height = height,
        fps = fps,
        bitrateBps = bitrateBps
    )

    suspend fun existsExportedMedia(contentUri: String?, filePath: String?): Boolean =
        storageExporter.existsExportedMedia(contentUri, filePath)

    suspend fun backfillCopyForParsedItem(platform: String, itemId: String, fullDescription: String) {
        if (fullDescription.isBlank()) return
        historyDao.backfillDescription(platform, itemId, fullDescription)
        taskDao.backfillDescription(platform, itemId, fullDescription)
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
            val histDup = historyDao.findByPlatformItemAndFormat(item.platform.name, item.id, format.id)
                ?: historyDao.findByPlatformAndItemId(item.platform.name, item.id)?.takeIf { it.mediaType == MEDIA_TYPE_VIDEO }
            if (histDup != null) {
                return EnqueueOutcome.DuplicateInHistory(histDup.id, histDup.fileName)
            }
        }

        val settings = settingsRepository.settingsFlow.first()
        val taskId = UUID.randomUUID().toString()
        val fileName = FilenameFormatter.formatFilename(item, format, settings.filenameTemplate)
        val stagingFile = File(tempDir, "${taskId}_$fileName")
        val now = System.currentTimeMillis()
        val fullCopy = item.description.ifBlank { item.title }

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
            updatedAtEpochMs = now,
            mediaType = MEDIA_TYPE_VIDEO,
            mimeType = ImageHeaderParser.mimeForExtension(fileName.substringAfterLast('.', "mp4")),
            description = fullCopy
        )

        taskDao.upsert(entity)
        startTask(taskId)
        return EnqueueOutcome.Enqueued(taskId)
    }

    suspend fun enqueuePhotoBatch(
        item: MediaItem,
        photos: List<PhotoAsset>,
        variantOverrides: Map<String, ImageVariant> = emptyMap(),
        allowDuplicateHistory: Boolean = true,
        motionDownloadMode: MotionDownloadMode? = null,
        motionPhotoOutputMode: MotionPhotoOutputMode? = null
    ): BatchEnqueueOutcome {
        if (photos.isEmpty()) return BatchEnqueueOutcome(null, 0, 0)
        val settings = settingsRepository.settingsFlow.first()
        val effectiveMotionMode = motionDownloadMode ?: settings.motionDownloadMode
        val effectiveOutputMode = motionPhotoOutputMode ?: settings.motionPhotoOutputMode

        val sortedPhotos = photos.sortedBy { it.index }
        val totalInPost = maxOf(item.photos.size, sortedPhotos.size)
        val useBatch = sortedPhotos.size > 1
        val batchId = if (useBatch) UUID.randomUUID().toString() else null
        val batchLabel = item.title.ifBlank { "${item.platform.name}_${item.id}" }
        val fullCopy = item.description.ifBlank { item.title }

        var enqueued = 0
        var skipped = 0
        val createdIds = mutableListOf<String>()
        val baseNow = System.currentTimeMillis()

        for ((batchPos, photo) in sortedPhotos.withIndex()) {
            val variant = variantOverrides[photo.id] ?: photo.bestVariant ?: continue
            val bestMotion = photo.bestMotionVariant
            val motionVideoUrl = bestMotion?.url ?: photo.effectiveMotionVideoUrl
            val hasLivePair = photo.motionType == MotionAssetType.LIVE_PHOTO_PAIR && !motionVideoUrl.isNullOrBlank()
            val pairId = photo.pairId ?: FilenameFormatter.buildMotionPairId(item.id, photo.index)

            // Handle MOTION_VIDEO_ONLY mode cleanly
            if (effectiveMotionMode == MotionDownloadMode.MOTION_VIDEO_ONLY) {
                if (motionVideoUrl.isNullOrBlank()) {
                    skipped++
                    continue
                }
                val formatKey = "${photo.id}:motion_video:${bestMotion?.id ?: "default"}"
                if (taskDao.findActiveDuplicate(item.platform.name, item.id, formatKey) != null) {
                    skipped++
                    continue
                }
                if (!allowDuplicateHistory && historyDao.findByPlatformItemAndFormat(item.platform.name, item.id, formatKey) != null) {
                    skipped++
                    continue
                }
                val fileName = FilenameFormatter.formatMotionVideoFilename(item, photo, totalInPost, "mp4")
                val taskId = UUID.randomUUID().toString()
                val stagingFile = File(tempDir, "${taskId}_$fileName")
                val motionHeaders = bestMotion?.httpHeaders?.takeIf { it.isNotEmpty() } ?: photo.livePhotoHeaders.ifEmpty { variant.httpHeaders }
                val motionBackups = bestMotion?.backupUrls.orEmpty()
                val motionLabel = "#${photo.index + 1} · ${bestMotion?.label ?: locStr(R.string.motion_video_only_label)}"

                val entity = DownloadTaskEntity(
                    taskId = taskId,
                    platform = item.platform.name,
                    itemId = item.id,
                    formatId = formatKey,
                    sourceUrl = item.sourceUrl,
                    canonicalUrl = item.canonicalUrl,
                    title = "${item.title} [#${photo.index + 1}/$totalInPost]",
                    authorName = item.authorName,
                    coverUrl = photo.previewUrl ?: item.coverUrl,
                    formatLabel = motionLabel,
                    qualityTier = bestMotion?.resolutionText ?: "MP4",
                    videoUrl = motionVideoUrl,
                    audioUrl = null,
                    backupUrlsJson = json.encodeToString(motionBackups),
                    headersJson = json.encodeToString(motionHeaders),
                    deliveryType = StreamDeliveryType.PROGRESSIVE_MP4.name,
                    watermarkStatus = WatermarkStatus.NO_WATERMARK.name,
                    targetFileName = fileName,
                    tempFilePath = stagingFile.absolutePath,
                    outputUriOrPath = null,
                    status = DownloadStatus.QUEUED.name,
                    downloadedBytes = 0L,
                    totalBytes = bestMotion?.fileSizeBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    errorMessage = null,
                    recoverableVideoTempPath = null,
                    recoverableAudioTempPath = null,
                    createdAtEpochMs = baseNow + batchPos,
                    updatedAtEpochMs = baseNow + batchPos,
                    mediaType = MEDIA_TYPE_VIDEO,
                    batchId = batchId,
                    batchLabel = if (useBatch) batchLabel else null,
                    batchIndex = if (useBatch) batchPos + 1 else null,
                    batchTotal = if (useBatch) sortedPhotos.size else null,
                    mimeType = "video/mp4",
                    description = fullCopy,
                    pairId = pairId,
                    motionType = photo.motionType.name,
                    motionOutputMode = MotionDownloadMode.MOTION_VIDEO_ONLY.name
                )
                taskDao.upsert(entity)
                createdIds += taskId
                enqueued++
                continue
            }

            // Handle LIVE_PHOTO_PAIR in COMPLETE_MOTION_PHOTO (default) or ORIGINAL_ANIMATED_FILE mode
            if (hasLivePair &&
                (effectiveMotionMode == MotionDownloadMode.COMPLETE_MOTION_PHOTO ||
                    effectiveMotionMode == MotionDownloadMode.ORIGINAL_ANIMATED_FILE)
            ) {
                val delivery = if (effectiveOutputMode == MotionPhotoOutputMode.EXPERIMENTAL_SINGLE_FILE_MOTION_PHOTO) {
                    StreamDeliveryType.MOTION_PHOTO_SINGLE
                } else {
                    StreamDeliveryType.MOTION_PHOTO_PAIR
                }
                val formatKey = "${photo.id}:${variant.id}:motion:${effectiveOutputMode.name}"
                if (taskDao.findActiveDuplicate(item.platform.name, item.id, formatKey) != null) {
                    skipped++
                    continue
                }
                if (!allowDuplicateHistory && historyDao.findByPlatformItemAndFormat(item.platform.name, item.id, formatKey) != null) {
                    skipped++
                    continue
                }
                val ext = ImageHeaderParser.extensionForFormat(variant.format, variant.mimeType, variant.url)
                val mime = variant.mimeType ?: ImageHeaderParser.mimeForExtension(ext)
                val stillFileName = FilenameFormatter.formatPhotoFilename(item, photo, totalInPost, ext)
                val taskId = UUID.randomUUID().toString()
                val stagingFile = File(tempDir, "${taskId}_$stillFileName")
                val motionBackups = bestMotion?.backupUrls.orEmpty()
                val motionTag = locStr(R.string.motion_photo_badge)
                val photoLabel = "#${photo.index + 1} · $motionTag · ${bestMotion?.resolutionText ?: variant.resolutionText ?: ext.uppercase()}"

                val entity = DownloadTaskEntity(
                    taskId = taskId,
                    platform = item.platform.name,
                    itemId = item.id,
                    formatId = formatKey,
                    sourceUrl = item.sourceUrl,
                    canonicalUrl = item.canonicalUrl,
                    title = "${item.title} [#${photo.index + 1}/$totalInPost]",
                    authorName = item.authorName,
                    coverUrl = photo.previewUrl ?: item.coverUrl,
                    formatLabel = photoLabel,
                    qualityTier = bestMotion?.resolutionText ?: variant.resolutionText ?: ext.uppercase(),
                    videoUrl = variant.url,
                    audioUrl = null,
                    backupUrlsJson = json.encodeToString(variant.backupUrls),
                    headersJson = json.encodeToString(variant.httpHeaders),
                    deliveryType = delivery.name,
                    watermarkStatus = variant.watermarkStatus.name,
                    targetFileName = stillFileName,
                    tempFilePath = stagingFile.absolutePath,
                    outputUriOrPath = null,
                    status = DownloadStatus.QUEUED.name,
                    downloadedBytes = 0L,
                    totalBytes = listOfNotNull(variant.fileSizeBytes, bestMotion?.fileSizeBytes).takeIf { it.isNotEmpty() }?.sum(),
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    errorMessage = null,
                    recoverableVideoTempPath = null,
                    recoverableAudioTempPath = null,
                    createdAtEpochMs = baseNow + batchPos,
                    updatedAtEpochMs = baseNow + batchPos,
                    mediaType = MEDIA_TYPE_MOTION_PHOTO,
                    batchId = batchId,
                    batchLabel = if (useBatch) batchLabel else null,
                    batchIndex = if (useBatch) batchPos + 1 else null,
                    batchTotal = if (useBatch) sortedPhotos.size else null,
                    mimeType = mime,
                    description = fullCopy,
                    pairId = pairId,
                    motionType = photo.motionType.name,
                    motionOutputMode = effectiveOutputMode.name,
                    motionVideoUrl = motionVideoUrl,
                    motionBackupUrlsJson = json.encodeToString(motionBackups)
                )
                taskDao.upsert(entity)
                createdIds += taskId
                enqueued++
                continue
            }

            // Static image OR single-file animated image (GIF / animated WebP / APNG downloaded verbatim!)
            // OR MOTION_UNAVAILABLE (honestly flagged with fallbackNotice!)
            val formatKey = "${photo.id}:${variant.id}"
            val activeDup = taskDao.findActiveDuplicate(item.platform.name, item.id, formatKey)
            if (activeDup != null) {
                skipped++
                continue
            }
            if (!allowDuplicateHistory) {
                val histDup = historyDao.findByPlatformItemAndFormat(item.platform.name, item.id, formatKey)
                if (histDup != null) {
                    skipped++
                    continue
                }
            }

            val ext = ImageHeaderParser.extensionForFormat(variant.format, variant.mimeType, variant.url)
            val mime = variant.mimeType ?: ImageHeaderParser.mimeForExtension(ext)
            val fileName = FilenameFormatter.formatPhotoFilename(item, photo, totalInPost, ext)
            val taskId = UUID.randomUUID().toString()
            val stagingFile = File(tempDir, "${taskId}_$fileName")
            val photoLabel = if (photo.isSingleAnimatedImage) {
                "#${photo.index + 1} · ${locStr(R.string.motion_animated_badge)} · ${variant.label}"
            } else {
                "#${photo.index + 1} · ${variant.label}"
            }
            val resTier = variant.resolutionText ?: ext.uppercase()
            val unavailableNotice = if (photo.isMotionUnavailable) {
                photo.motionUnavailableReason ?: locStr(R.string.motion_unavailable_fallback_notice)
            } else null

            val entity = DownloadTaskEntity(
                taskId = taskId,
                platform = item.platform.name,
                itemId = item.id,
                formatId = formatKey,
                sourceUrl = item.sourceUrl,
                canonicalUrl = item.canonicalUrl,
                title = "${item.title} [#${photo.index + 1}/$totalInPost]",
                authorName = item.authorName,
                coverUrl = photo.previewUrl ?: item.coverUrl,
                formatLabel = photoLabel,
                qualityTier = resTier,
                videoUrl = variant.url,
                audioUrl = null,
                backupUrlsJson = json.encodeToString(variant.backupUrls),
                headersJson = json.encodeToString(variant.httpHeaders),
                deliveryType = StreamDeliveryType.IMAGE_ASSET.name,
                watermarkStatus = variant.watermarkStatus.name,
                targetFileName = fileName,
                tempFilePath = stagingFile.absolutePath,
                outputUriOrPath = null,
                status = DownloadStatus.QUEUED.name,
                downloadedBytes = 0L,
                totalBytes = variant.fileSizeBytes,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                errorMessage = null,
                recoverableVideoTempPath = null,
                recoverableAudioTempPath = null,
                createdAtEpochMs = baseNow + batchPos,
                updatedAtEpochMs = baseNow + batchPos,
                mediaType = if (photo.isSingleAnimatedImage) MEDIA_TYPE_MOTION_PHOTO else MEDIA_TYPE_IMAGE,
                batchId = batchId,
                batchLabel = if (useBatch) batchLabel else null,
                batchIndex = if (useBatch) batchPos + 1 else null,
                batchTotal = if (useBatch) sortedPhotos.size else null,
                mimeType = mime,
                description = fullCopy,
                fallbackNotice = unavailableNotice,
                pairId = pairId,
                motionType = photo.motionType.name
            )
            taskDao.upsert(entity)
            createdIds += taskId
            enqueued++
        }

        createdIds.forEach { startTask(it) }
        return BatchEnqueueOutcome(batchId = batchId, enqueuedCount = enqueued, skippedDuplicateCount = skipped)
    }

    suspend fun enqueueAudioTrack(
        item: MediaItem,
        audio: AudioAsset,
        allowDuplicateHistory: Boolean = false
    ): EnqueueOutcome {
        val activeDup = taskDao.findActiveDuplicate(item.platform.name, item.id, audio.id)
        if (activeDup != null) {
            return EnqueueOutcome.DuplicateInQueue(activeDup.taskId)
        }
        if (!allowDuplicateHistory) {
            val histDup = historyDao.findByPlatformItemAndFormat(item.platform.name, item.id, audio.id)
            if (histDup != null) {
                return EnqueueOutcome.DuplicateInHistory(histDup.id, histDup.fileName)
            }
        }

        val ext = ImageHeaderParser.extensionForFormat(audio.container, audio.mimeType, audio.url)
            .takeIf { it in setOf("m4a", "mp3", "aac", "ogg", "flac") } ?: "m4a"
        val mime = audio.mimeType ?: ImageHeaderParser.mimeForExtension(ext)
        val fileName = FilenameFormatter.formatAudioFilename(item, audio, ext)
        val taskId = UUID.randomUUID().toString()
        val stagingFile = File(tempDir, "${taskId}_$fileName")
        val now = System.currentTimeMillis()
        val fullCopy = item.description.ifBlank { item.title }

        val label = buildString {
            append(audio.audioCodec.displayName)
            append(" · ")
            append(ext.uppercase())
            audio.bitrateBps?.takeIf { it > 0 }?.let { append(" · ${it / 1000} kbps") }
        }

        val entity = DownloadTaskEntity(
            taskId = taskId,
            platform = item.platform.name,
            itemId = item.id,
            formatId = audio.id,
            sourceUrl = item.sourceUrl,
            canonicalUrl = item.canonicalUrl,
            title = audio.title.ifBlank { item.title },
            authorName = audio.author.ifBlank { item.authorName },
            coverUrl = audio.coverUrl ?: item.coverUrl,
            formatLabel = label,
            qualityTier = ext.uppercase(),
            videoUrl = audio.url,
            audioUrl = null,
            backupUrlsJson = json.encodeToString(audio.backupUrls),
            headersJson = json.encodeToString(audio.httpHeaders),
            deliveryType = StreamDeliveryType.AUDIO_ASSET.name,
            watermarkStatus = WatermarkStatus.NO_WATERMARK.name,
            targetFileName = fileName,
            tempFilePath = stagingFile.absolutePath,
            outputUriOrPath = null,
            status = DownloadStatus.QUEUED.name,
            downloadedBytes = 0L,
            totalBytes = audio.fileSizeBytes,
            speedBytesPerSec = 0L,
            etaSeconds = null,
            errorMessage = null,
            recoverableVideoTempPath = null,
            recoverableAudioTempPath = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            mediaType = MEDIA_TYPE_AUDIO,
            mimeType = mime,
            description = fullCopy
        )

        taskDao.upsert(entity)
        startTask(taskId)
        return EnqueueOutcome.Enqueued(taskId)
    }

    suspend fun enqueueLocalSlideshow(
        item: MediaItem,
        photos: List<PhotoAsset>,
        variantOverrides: Map<String, ImageVariant> = emptyMap(),
        audio: AudioAsset?,
        options: SlideshowComposeOptions
    ): EnqueueOutcome {
        val sortedPhotos = photos.sortedBy { it.index }
        require(sortedPhotos.isNotEmpty()) { "At least one photo is required" }

        val fallbackTag = if (options.allowDownscaleFallback) {
            "fb_${options.approvedFallbackCanvasWidth ?: 0}x${options.approvedFallbackCanvasHeight ?: 0}"
        } else {
            "nofb"
        }
        val formatKey = "synth_${sortedPhotos.size}p_${options.resolutionPreset.name}_${options.canvasFitMode.name}_${options.canvasOrientation.name}_${options.autoAspectStrategy.name}_${options.videoCodec.name}_${options.fps}fps_${(options.secondsPerPhoto * 10).roundToInt()}_${options.musicPolicy.name}_$fallbackTag"
        val activeDup = taskDao.findActiveDuplicate(item.platform.name, item.id, formatKey)
        if (activeDup != null) {
            return EnqueueOutcome.DuplicateInQueue(activeDup.taskId)
        }

        val photoSpecs = sortedPhotos.mapNotNull { photo ->
            val v = variantOverrides[photo.id] ?: photo.bestVariant ?: return@mapNotNull null
            val ext = ImageHeaderParser.extensionForFormat(v.format, v.mimeType, v.url)
            val secondaryUrls = photo.variants
                .filter { it.id != v.id }
                .flatMap { listOf(it.url) + it.backupUrls }
            val allUrls = (listOf(v.url) + v.backupUrls + secondaryUrls).distinct()
            val bestMotion = photo.bestMotionVariant
            val motionUrls = if (photo.motionType == MotionAssetType.LIVE_PHOTO_PAIR && photo.hasMotionVideo) {
                buildList {
                    bestMotion?.url?.let { add(it) }
                    bestMotion?.backupUrls?.let { addAll(it) }
                    photo.livePhotoVideoUrl?.let { add(it) }
                }.distinct()
            } else emptyList()
            SlideshowPhotoSpec(
                index = photo.index,
                urls = allUrls,
                headers = v.httpHeaders,
                ext = ext,
                isUnresizedOriginal = v.isUnresizedOriginal,
                declaredWidth = v.width ?: photo.effectiveWidth,
                declaredHeight = v.height ?: photo.effectiveHeight,
                platform = item.platform.name,
                itemId = item.id,
                variantId = v.id,
                motionType = photo.motionType.name,
                motionVideoUrls = motionUrls,
                motionHeaders = bestMotion?.httpHeaders?.takeIf { it.isNotEmpty() } ?: photo.livePhotoHeaders.ifEmpty { v.httpHeaders },
                motionVariantId = bestMotion?.id ?: "default"
            )
        }
        val audioUrls = if (audio != null) listOf(audio.url) + audio.backupUrls else emptyList()
        val audioExt = audio?.let { ImageHeaderParser.extensionForFormat(it.container, it.mimeType, it.url) } ?: "m4a"
        val payload = SlideshowTaskPayload(
            photos = photoSpecs,
            audioUrls = audioUrls,
            audioHeaders = audio?.httpHeaders.orEmpty(),
            audioExt = audioExt,
            options = options
        )

        val estDurationMs = when {
            options.musicPolicy == MusicLengthPolicy.MATCH_MUSIC_DURATION && (audio?.durationMs ?: 0L) > 0L ->
                audio!!.durationMs!!
            else -> (photoSpecs.size * options.secondsPerPhoto * 1000.0).toLong().coerceAtLeast(1000L)
        }
        val estDurationSec = DurationRounding.msToDisplaySeconds(estDurationMs).coerceAtLeast(1L).toInt()
        val fileName = FilenameFormatter.formatSlideshowFilename(item, photoSpecs.size, estDurationSec)
        val taskId = UUID.randomUUID().toString()
        val stagingFile = File(tempDir, "${taskId}_$fileName")
        val workDir = File(tempDir, "synth_$taskId")
        val now = System.currentTimeMillis()
        val codecTag = options.videoCodec.name
        val label = "${locStr(R.string.slideshow_task_label, photoSpecs.size)} · $codecTag · ${options.fps}fps"
        val fullCopy = item.description.ifBlank { item.title }

        val entity = DownloadTaskEntity(
            taskId = taskId,
            platform = item.platform.name,
            itemId = item.id,
            formatId = formatKey,
            sourceUrl = item.sourceUrl,
            canonicalUrl = item.canonicalUrl,
            title = item.title,
            authorName = item.authorName,
            coverUrl = sortedPhotos.firstOrNull()?.previewUrl ?: item.coverUrl,
            formatLabel = label,
            qualityTier = "${options.resolutionPreset.name} · $codecTag",
            videoUrl = photoSpecs.first().urls.first(),
            audioUrl = audio?.url,
            backupUrlsJson = "[]",
            headersJson = "{}",
            deliveryType = StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name,
            watermarkStatus = WatermarkStatus.NO_WATERMARK.name,
            targetFileName = fileName,
            tempFilePath = stagingFile.absolutePath,
            outputUriOrPath = null,
            status = DownloadStatus.QUEUED.name,
            downloadedBytes = 0L,
            totalBytes = 100L,
            speedBytesPerSec = 0L,
            etaSeconds = null,
            errorMessage = null,
            recoverableVideoTempPath = null,
            recoverableAudioTempPath = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            mediaType = MEDIA_TYPE_SYNTH_VIDEO,
            mimeType = "video/mp4",
            composerPayloadJson = json.encodeToString(payload),
            description = fullCopy,
            stagingDirPath = workDir.absolutePath
        )

        taskDao.upsert(entity)
        startTask(taskId)
        return EnqueueOutcome.Enqueued(taskId)
    }

    fun recoverInterruptedTasksOnStartup() {
        scope.launch {
            recordGlobalLifecycleEvent("PROCESS_STARTUP_RECOVERY", "YuaApplication.onCreate")
            runStartupStagingMaintenance()
            val settings = settingsRepository.settingsFlow.first()
            val snap = BackgroundHealthDiagnostics.collectSnapshot(context)
            // Strictly excludes user-paused (`PAUSED`) tasks!
            val recoverable = taskDao.getAutoRecoverableTasks()
            val now = System.currentTimeMillis()
            var hasWaiting = false
            for (task in recoverable) {
                val updatedEvents = BackgroundHealthDiagnostics.appendEventJson(
                    task.backgroundEventsJson,
                    "PROCESS_RECOVERED",
                    "prevStatus=${task.status} net=${snap.networkTransport}"
                )
                if (task.status == DownloadStatus.WAITING_FOR_NETWORK.name &&
                    (!snap.networkConnected || (settings.wifiOnlyDownloads && !snap.networkUnmetered))
                ) {
                    taskDao.updateBackgroundEvents(task.taskId, updatedEvents, now)
                    hasWaiting = true
                    continue
                }
                if (task.status == DownloadStatus.WAITING_FOR_SYSTEM.name &&
                    task.waitReason == WAIT_REASON_BACKGROUND_CODEC &&
                    !snap.screenInteractive
                ) {
                    taskDao.updateBackgroundEvents(task.taskId, updatedEvents, now)
                    hasWaiting = true
                    continue
                }
                taskDao.updateWaitState(
                    taskId = task.taskId,
                    status = DownloadStatus.QUEUED.name,
                    waitReason = null,
                    errorMessage = null,
                    autoRetryCount = task.autoRetryCount,
                    nextRetryAtEpochMs = null,
                    lastHttpStatus = task.lastHttpStatus,
                    expectedValidator = task.expectedValidator,
                    backgroundEventsJson = updatedEvents,
                    diagnosticReport = task.diagnosticReport,
                    updatedAt = now
                )
                startTask(task.taskId, isUserInitiatedForeground = false)
            }
            if (hasWaiting) {
                DownloadRecoveryWorker.schedule(context, wifiOnly = settings.wifiOnlyDownloads, initialDelayMs = 5_000L)
            }
        }
    }

    /**
     * Executed inside [DownloadRecoveryWorker] or [DownloadTransferJobService]: launches all eligible
     * auto-recoverable tasks (strictly respecting user-paused tasks and single-owner deduplication),
     * AWAITS their settlement, and returns true iff waiting tasks still remain to be rescheduled.
     */
    suspend fun runBackgroundRecoveryUntilSettled(trigger: String): Boolean {
        val settings = settingsRepository.settingsFlow.first()
        val snap = BackgroundHealthDiagnostics.collectSnapshot(context)
        val now = System.currentTimeMillis()
        recordGlobalLifecycleEvent("RECOVERY_RUN_START", "trigger=$trigger ${snap.toSanitizedDiagnosticLine()}")

        val candidates = taskDao.getAutoRecoverableTasks()
        if (candidates.isEmpty()) return false

        val launchedJobs = mutableListOf<Job>()
        for (task in candidates) {
            if (task.status == DownloadStatus.WAITING_FOR_SYSTEM.name &&
                task.waitReason == WAIT_REASON_BACKGROUND_CODEC &&
                !snap.screenInteractive
            ) {
                continue
            }
            if (settings.wifiOnlyDownloads && !snap.networkUnmetered) {
                continue
            }
            if (!snap.networkConnected && task.status == DownloadStatus.WAITING_FOR_NETWORK.name) {
                continue
            }
            val existingJob = activeJobs[task.taskId]
            if (existingJob != null && existingJob.isActive) {
                launchedJobs += existingJob
                continue
            }
            val updatedEvents = BackgroundHealthDiagnostics.appendEventJson(
                task.backgroundEventsJson,
                "BG_RECOVERY_START",
                "trigger=$trigger prev=${task.status}"
            )
            taskDao.updateWaitState(
                taskId = task.taskId,
                status = DownloadStatus.RECOVERING.name,
                waitReason = null,
                errorMessage = null,
                autoRetryCount = task.autoRetryCount,
                nextRetryAtEpochMs = null,
                lastHttpStatus = task.lastHttpStatus,
                expectedValidator = task.expectedValidator,
                backgroundEventsJson = updatedEvents,
                diagnosticReport = task.diagnosticReport,
                updatedAt = now
            )
            startTask(task.taskId, isUserInitiatedForeground = false)?.let { launchedJobs += it }
        }

        // Wait for all currently active / launched tasks to finish or settle cleanly!
        launchedJobs.forEach { job -> runCatching { job.join() } }
        activeJobs.values.toList().forEach { job -> runCatching { job.join() } }

        val remaining = taskDao.getAutoRecoverableTasks()
        val hasRecoverableLeft = remaining.any {
            it.status == DownloadStatus.WAITING_FOR_NETWORK.name ||
                it.status == DownloadStatus.WAITING_FOR_SYSTEM.name ||
                it.status == DownloadStatus.QUEUED.name
        }
        return hasRecoverableLeft
    }

    /**
     * Called by [DownloadTransferJobService.onStopJob]: moves active tasks safely into
     * `WAITING_FOR_SYSTEM` without deleting partial files and reports whether rescheduling is needed.
     */
    fun handleBackgroundJobStopped(stopReason: Int): Boolean {
        recordGlobalLifecycleEvent("UIDT_JOB_STOPPED", "stopReason=$stopReason")
        val ids = activeHandles.keys.toList()
        if (ids.isEmpty()) return false
        ids.forEach { id ->
            systemDeferringTaskIds.add(id)
            activeHandles[id]?.pause()
        }
        scope.launch {
            val now = System.currentTimeMillis()
            val msg = locStr(R.string.download_wait_system_resume)
            for (id in ids) {
                val existing = taskDao.getById(id) ?: continue
                if (existing.status in IN_FLIGHT_STATUS_NAMES || existing.status == DownloadStatus.QUEUED.name) {
                    val events = BackgroundHealthDiagnostics.appendEventJson(existing.backgroundEventsJson, "JOB_STOPPED", "stopReason=$stopReason")
                    taskDao.updateWaitState(
                        taskId = id,
                        status = DownloadStatus.WAITING_FOR_SYSTEM.name,
                        waitReason = "JOB_STOPPED_$stopReason",
                        errorMessage = msg,
                        autoRetryCount = existing.autoRetryCount,
                        nextRetryAtEpochMs = now + 10_000L,
                        lastHttpStatus = existing.lastHttpStatus,
                        expectedValidator = existing.expectedValidator,
                        backgroundEventsJson = events,
                        diagnosticReport = existing.diagnosticReport,
                        updatedAt = now
                    )
                }
            }
        }
        return true
    }

    /**
     * Startup TTL & capacity hygiene for internal `download_staging` ONLY.
     * NEVER touches exported MediaStore/SAF media!
     * - Removes orphaned `synth_*` dirs with no matching task or for COMPLETED/CANCELLED tasks
     * - Evicts failed slideshow staging older than 7 days
     * - Enforces 1.5 GB total cap across inactive staging dirs (oldest evicted first)
     */
    private suspend fun runStartupStagingMaintenance() {
        runCatching {
            val allTasks = taskDao.getAllSnapshot()
            val taskById = allTasks.associateBy { it.taskId }
            val now = System.currentTimeMillis()

            val activeTaskIds = allTasks
                .filter { it.status in ACTIVE_STATUS_NAMES }
                .map { it.taskId }
                .toSet()

            val inactiveSynthDirs = mutableListOf<Pair<File, Long>>()

            tempDir.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith("synth_")) {
                    val tid = child.name.removePrefix("synth_")
                    val task = taskById[tid]
                    when {
                        task == null || task.status == DownloadStatus.COMPLETED.name || task.status == DownloadStatus.CANCELLED.name -> {
                            child.deleteRecursively()
                        }
                        tid in activeTaskIds -> Unit // Keep active staging untouched
                        (now - task.updatedAtEpochMs) > STAGING_TTL_MS -> {
                            child.deleteRecursively()
                        }
                        else -> {
                            inactiveSynthDirs += child to task.updatedAtEpochMs
                        }
                    }
                }
            }

            // Enforce 1.5 GB capacity ceiling across inactive staging dirs (evict oldest first)
            var totalBytes = inactiveSynthDirs.sumOf { directorySizeBytes(it.first) }
            if (totalBytes > MAX_STAGING_CACHE_BYTES) {
                for ((dir, _) in inactiveSynthDirs.sortedBy { it.second }) {
                    if (totalBytes <= MAX_STAGING_CACHE_BYTES) break
                    val sz = directorySizeBytes(dir)
                    dir.deleteRecursively()
                    totalBytes -= sz
                }
            }

            verifiedAssetCache.evictExpiredAndEnforceCap()
        }
    }

    suspend fun getStagingCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        directorySizeBytes(tempDir) + verifiedAssetCache.stats().totalBytes
    }

    /**
     * Clears all internal staging & verified caches EXCEPT active in-progress tasks.
     * Guaranteed NEVER to touch exported MediaStore or SAF user media!
     */
    suspend fun cleanupStagingCache(): Long = withContext(Dispatchers.IO) {
        val activeTaskIds = taskDao.getAllSnapshot()
            .filter { it.status in ACTIVE_STATUS_NAMES }
            .map { it.taskId }
            .toSet()

        var freed = 0L
        tempDir.listFiles()?.forEach { child ->
            val belongsToActive = activeTaskIds.any { id ->
                child.name == "synth_$id" || child.name.startsWith("${id}_")
            }
            if (!belongsToActive) {
                freed += directorySizeBytes(child)
                child.deleteRecursively()
            }
        }
        if (activeTaskIds.isEmpty()) {
            freed += verifiedAssetCache.stats().totalBytes
            verifiedAssetCache.clearAll()
        }
        freed
    }

    fun startTask(taskId: String, isUserInitiatedForeground: Boolean = true): Job? {
        activeJobs[taskId]?.takeIf { it.isActive }?.let { return it }
        if (!startingTaskIds.add(taskId)) return activeJobs[taskId]

        val fgsStarted = DownloadForegroundService.startOrUpdate(context)
        if (!fgsStarted) {
            recordGlobalLifecycleEvent("FGS_START_RESTRICTED", "taskId=$taskId userFg=$isUserInitiatedForeground")
            scope.launch {
                val settings = settingsRepository.settingsFlow.first()
                DownloadRecoveryWorker.schedule(context, wifiOnly = settings.wifiOnlyDownloads, initialDelayMs = 2_000L)
            }
        } else if (isUserInitiatedForeground) {
            scope.launch {
                val settings = settingsRepository.settingsFlow.first()
                val estBytes = taskDao.getById(taskId)?.totalBytes ?: (16L * 1024L * 1024L)
                val scheduledUidt = DownloadTransferJobService.scheduleUserInitiatedIfSupported(
                    context = context,
                    estimatedBytes = estBytes,
                    wifiOnly = settings.wifiOnlyDownloads
                )
                if (scheduledUidt) {
                    recordGlobalLifecycleEvent("UIDT_JOB_SCHEDULED", "taskId=$taskId estBytes=$estBytes")
                }
            }
        }

        val handle = DownloadControlHandle()
        activeHandles[taskId] = handle
        systemDeferringTaskIds.remove(taskId)

        val job = scope.launch {
            try {
                executeTask(taskId, handle)
            } finally {
                activeHandles.remove(taskId)
                activeJobs.remove(taskId)
                startingTaskIds.remove(taskId)
                systemDeferringTaskIds.remove(taskId)
                urlRefreshedThisAttempt.remove(taskId)
                cancelBackgroundAnchorsIfNoAutoRecoverableTasks()
            }
        }
        activeJobs[taskId] = job
        return job
    }

    fun pauseTask(taskId: String) {
        systemDeferringTaskIds.remove(taskId)
        activeHandles[taskId]?.pause()
        scope.launch {
            val existing = taskDao.getById(taskId) ?: return@launch
            if (existing.status in IN_FLIGHT_STATUS_NAMES ||
                existing.status == DownloadStatus.QUEUED.name ||
                existing.status == DownloadStatus.WAITING_FOR_NETWORK.name ||
                existing.status == DownloadStatus.WAITING_FOR_SYSTEM.name
            ) {
                val events = BackgroundHealthDiagnostics.appendEventJson(existing.backgroundEventsJson, "USER_PAUSED", "manual")
                taskDao.updateWaitState(
                    taskId = taskId,
                    status = DownloadStatus.PAUSED.name,
                    waitReason = WAIT_REASON_USER_PAUSED,
                    errorMessage = null,
                    autoRetryCount = existing.autoRetryCount,
                    nextRetryAtEpochMs = null,
                    lastHttpStatus = existing.lastHttpStatus,
                    expectedValidator = existing.expectedValidator,
                    backgroundEventsJson = events,
                    diagnosticReport = existing.diagnosticReport,
                    updatedAt = System.currentTimeMillis()
                )
            }
            cancelBackgroundAnchorsIfNoAutoRecoverableTasks()
        }
    }

    fun pauseAllActiveByUser() {
        scope.launch {
            val targets = taskDao.getAutoRecoverableTasks()
            targets.forEach { pauseTask(it.taskId) }
        }
    }

    fun cancelAllActiveByUser() {
        scope.launch {
            val targets = taskDao.getRecoverableTasks()
            targets.forEach { cancelTask(it.taskId) }
            DownloadRecoveryWorker.cancelScheduled(context)
            DownloadTransferJobService.cancelScheduled(context)
        }
    }

    fun resumeTask(taskId: String) {
        scope.launch {
            val existing = taskDao.getById(taskId) ?: return@launch
            val events = BackgroundHealthDiagnostics.appendEventJson(existing.backgroundEventsJson, "USER_RESUMED", "manual")
            taskDao.updateWaitState(
                taskId = taskId,
                status = DownloadStatus.QUEUED.name,
                waitReason = null,
                errorMessage = null,
                autoRetryCount = 0,
                nextRetryAtEpochMs = null,
                lastHttpStatus = null,
                expectedValidator = existing.expectedValidator,
                backgroundEventsJson = events,
                diagnosticReport = existing.diagnosticReport,
                updatedAt = System.currentTimeMillis()
            )
            startTask(taskId, isUserInitiatedForeground = true)
        }
    }

    /**
     * Retries a failed/cancelled task safely.
     * Detects legacy Beta.4 misclassified Douyin photo-note VIDEO records so they are NEVER
     * retried as video (which would re-download audio as broken MP4); returns RequiresReparse instead.
     */
    suspend fun retryTaskSafely(taskId: String): RetryOutcome {
        val existing = taskDao.getById(taskId) ?: return RetryOutcome.NotFound
        if (isLegacyMisclassifiedPhotoNoteVideo(existing)) {
            val msg = locStr(R.string.error_legacy_misclassified_photo_note)
            val report = buildSimpleDiagnosticReport(existing, "LEGACY_MISCLASSIFIED_VIDEO", msg)
            taskDao.updateFailureWithDiagnostics(
                taskId = taskId,
                status = DownloadStatus.FAILED.name,
                errorMessage = msg,
                errorStage = "LEGACY_MISCLASSIFIED_VIDEO",
                diagnosticReport = report,
                recVideo = null,
                recAudio = null,
                stagingDirPath = null,
                updatedAt = System.currentTimeMillis()
            )
            return RetryOutcome.RequiresReparse(existing.sourceUrl.ifBlank { existing.canonicalUrl })
        }
        val events = BackgroundHealthDiagnostics.appendEventJson(existing.backgroundEventsJson, "USER_RETRY", "manual")
        taskDao.updateWaitState(
            taskId = taskId,
            status = DownloadStatus.QUEUED.name,
            waitReason = null,
            errorMessage = null,
            autoRetryCount = 0,
            nextRetryAtEpochMs = null,
            lastHttpStatus = null,
            expectedValidator = existing.expectedValidator,
            backgroundEventsJson = events,
            diagnosticReport = existing.diagnosticReport,
            updatedAt = System.currentTimeMillis()
        )
        startTask(taskId, isUserInitiatedForeground = true)
        return RetryOutcome.Restarted
    }

    fun retryTask(taskId: String) {
        scope.launch { retryTaskSafely(taskId) }
    }

    fun cancelTask(taskId: String) {
        activeHandles[taskId]?.cancel()
        val runningJob = activeJobs[taskId]
        runningJob?.cancel()
        scope.launch {
            runCatching { runningJob?.join() }
            val existing = taskDao.getById(taskId)
            if (existing != null) {
                deleteInternalTempFilesForTask(existing)
                taskDao.updateFailureWithDiagnostics(
                    taskId = taskId,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = null,
                    errorStage = null,
                    diagnosticReport = existing.diagnosticReport,
                    recVideo = null,
                    recAudio = null,
                    stagingDirPath = null,
                    updatedAt = System.currentTimeMillis()
                )
            }
            cancelBackgroundAnchorsIfNoAutoRecoverableTasks()
        }
    }

    /**
     * Atomically cancels any active tasks in `taskIds`, waits for coroutine release to avoid file races,
     * cleans up all internal staging / `.part` / `synth_*` files (zero orphans), and deletes DB records.
     * NEVER touches already-exported MediaStore/SAF files!
     */
    suspend fun deleteTasks(taskIds: List<String>) = withContext(Dispatchers.IO) {
        if (taskIds.isEmpty()) return@withContext
        val targets = taskDao.getByIds(taskIds)
        for (id in taskIds) {
            activeHandles[id]?.cancel()
            val job = activeJobs[id]
            job?.cancel()
            runCatching { job?.join() }
        }
        for (task in targets) {
            deleteInternalTempFilesForTask(task)
        }
        taskDao.deleteByIds(taskIds)
    }

    suspend fun clearFailedTasks(): Int = withContext(Dispatchers.IO) {
        val failed = taskDao.getFailedTasks()
        if (failed.isEmpty()) return@withContext 0
        failed.forEach { deleteInternalTempFilesForTask(it) }
        taskDao.deleteFailed()
        failed.size
    }

    fun cancelBatch(batchId: String) {
        scope.launch {
            val tasks = taskDao.getByBatchId(batchId)
            tasks.filter { it.status in ACTIVE_STATUS_NAMES }
                .forEach { cancelTask(it.taskId) }
        }
    }

    fun retryFailedInBatch(batchId: String) {
        scope.launch {
            val tasks = taskDao.getByBatchId(batchId)
            tasks.filter {
                it.status == DownloadStatus.FAILED.name || it.status == DownloadStatus.CANCELLED.name
            }.forEach { retryTaskSafely(it.taskId) }
        }
    }

    fun handleForegroundServiceTimeout(fgsType: Int) {
        recordGlobalLifecycleEvent("FGS_TIMEOUT", "fgsType=$fgsType active=${activeHandles.size}")
        val ids = activeHandles.keys.toList()
        ids.forEach { id ->
            systemDeferringTaskIds.add(id)
            activeHandles[id]?.pause()
        }
        scope.launch {
            val now = System.currentTimeMillis()
            val settings = settingsRepository.settingsFlow.first()
            val msg = locStr(R.string.download_wait_system_timeout)
            for (id in ids) {
                val existing = taskDao.getById(id) ?: continue
                if (existing.status in IN_FLIGHT_STATUS_NAMES || existing.status == DownloadStatus.QUEUED.name) {
                    val events = BackgroundHealthDiagnostics.appendEventJson(existing.backgroundEventsJson, "FGS_TIMEOUT", "fgsType=$fgsType")
                    taskDao.updateWaitState(
                        taskId = id,
                        status = DownloadStatus.WAITING_FOR_SYSTEM.name,
                        waitReason = WAIT_REASON_FGS_TIMEOUT,
                        errorMessage = msg,
                        autoRetryCount = existing.autoRetryCount,
                        nextRetryAtEpochMs = now + 15_000L,
                        lastHttpStatus = existing.lastHttpStatus,
                        expectedValidator = existing.expectedValidator,
                        backgroundEventsJson = events,
                        diagnosticReport = existing.diagnosticReport,
                        updatedAt = now
                    )
                }
            }
            DownloadRecoveryWorker.schedule(context, wifiOnly = settings.wifiOnlyDownloads, initialDelayMs = 15_000L, replaceExisting = true)
        }
    }

    fun pauseAllActiveForTimeoutAndHandoffToWorkManager() = handleForegroundServiceTimeout(0)

    private suspend fun cancelBackgroundAnchorsIfNoAutoRecoverableTasks() {
        val remaining = runCatching { taskDao.getAutoRecoverableTasks() }.getOrDefault(emptyList())
        if (remaining.isEmpty()) {
            DownloadRecoveryWorker.cancelScheduled(context)
            DownloadTransferJobService.cancelScheduled(context)
        }
    }

    private fun deleteInternalTempFilesForTask(task: DownloadTaskEntity) {
        val staging = File(task.tempFilePath)
        val part = File(tempDir, "${staging.name}.yuadl.part")
        part.delete()
        File(tempDir, "${part.name}.partmeta.json").delete()
        File(tempDir, "${part.name}.segmeta.json").delete()
        staging.delete()
        File(tempDir, "synth_${task.taskId}").deleteRecursively()
        task.stagingDirPath?.takeIf { it.isNotBlank() }?.let { path ->
            val f = File(path)
            // Safety guard: only delete inside internal tempDir!
            if (f.canonicalPath.startsWith(tempDir.canonicalPath)) {
                f.deleteRecursively()
            }
        }
        task.recoverableVideoTempPath?.let { File(it).delete() }
        task.recoverableAudioTempPath?.let { File(it).delete() }
    }

    private fun locStr(resId: Int, vararg args: Any): String =
        ContextCompat.getContextForLanguage(context).getString(resId, *args)

    private suspend fun executeTask(taskId: String, handle: DownloadControlHandle) {
        val task = taskDao.getById(taskId) ?: return
        val settings = settingsRepository.settingsFlow.first()
        val snap = BackgroundHealthDiagnostics.collectSnapshot(context)

        if (!snap.networkConnected && task.deliveryType != StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name) {
            deferTaskForRecovery(
                task = task,
                settings = settings,
                targetStatus = DownloadStatus.WAITING_FOR_NETWORK,
                waitReason = WAIT_REASON_NO_NETWORK,
                displayMessage = locStr(R.string.download_wait_network_offline),
                stage = "NETWORK_CHECK",
                rawDetail = "No active internet connectivity before transfer start",
                httpStatus = null,
                retryAfterSec = null,
                observedValidator = task.expectedValidator,
                incrementRetry = false
            )
            return
        }

        if (settings.wifiOnlyDownloads && !isOnUnmeteredWifi()) {
            deferTaskForRecovery(
                task = task,
                settings = settings,
                targetStatus = DownloadStatus.WAITING_FOR_NETWORK,
                waitReason = WAIT_REASON_WIFI_ONLY,
                displayMessage = locStr(R.string.error_wifi_only_paused),
                stage = "WIFI_ONLY_CHECK",
                rawDetail = "Waiting for unmetered Wi-Fi per user preference",
                httpStatus = null,
                retryAfterSec = null,
                observedValidator = task.expectedValidator,
                incrementRetry = false
            )
            return
        }

        when (task.deliveryType) {
            StreamDeliveryType.MOTION_PHOTO_PAIR.name,
            StreamDeliveryType.MOTION_PHOTO_SINGLE.name -> executeMotionPhotoTask(task, settings, handle)
            StreamDeliveryType.IMAGE_ASSET.name -> executeImageTask(task, settings, handle)
            StreamDeliveryType.AUDIO_ASSET.name -> executeAudioTask(task, settings, handle)
            StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name -> executeSlideshowTask(task, settings, handle)
            else -> executeVideoTask(task, settings, handle)
        }
    }

    /**
     * Central Beta.9 recovery router:
     * 1. On HTTP 403/410 expired signed CDN URLs, attempts one legal re-parse of the EXACT same asset
     *    via [assetRefresher], updating URLs in Room and cleanly resetting incompatible partial bytes.
     * 2. On transient/recoverable network, Doze, screen-off, or 429/503 failures within budget,
     *    preserves partial `.part` / `.segmeta.json` / verified staging assets, moves task into
     *    `WAITING_FOR_NETWORK` or `WAITING_FOR_SYSTEM` (never marking as permanent `FAILED`), and
     *    schedules WorkManager recovery with exponential backoff + jitter.
     * 3. On unrecoverable failures or exhausted retry budget, records permanent `FAILED` with full
     *    sanitized system snapshot + lifecycle event trail.
     *
     * Returns true if the caller should immediately re-run the task with refreshed URLs.
     */
    private suspend fun handleFailureOrScheduleRecovery(
        task: DownloadTaskEntity,
        settings: AppSettings,
        stage: String,
        localizedFailureMsg: String,
        rawDetail: String,
        httpStatus: Int?,
        isRecoverable: Boolean,
        isUrlExpired: Boolean,
        retryAfterSec: Long?,
        observedValidator: String?,
        recoverableVideoPath: String?,
        recoverableAudioPath: String?,
        stagingDirPath: String?
    ): Boolean {
        val now = System.currentTimeMillis()
        // 1. Legal expired-URL refresh (HTTP 403 / 410 after long sleep/Doze)
        if (isUrlExpired && assetRefresher != null && urlRefreshedThisAttempt.add(task.taskId)) {
            val evStart = BackgroundHealthDiagnostics.appendEventJson(task.backgroundEventsJson, "URL_REFRESH_START", "http=$httpStatus stage=$stage")
            taskDao.updateWaitState(
                taskId = task.taskId,
                status = DownloadStatus.RECOVERING.name,
                waitReason = WAIT_REASON_URL_REFRESH,
                errorMessage = locStr(R.string.download_recovering_url_refresh),
                autoRetryCount = task.autoRetryCount,
                nextRetryAtEpochMs = null,
                lastHttpStatus = httpStatus,
                expectedValidator = observedValidator ?: task.expectedValidator,
                backgroundEventsJson = evStart,
                diagnosticReport = task.diagnosticReport,
                updatedAt = now
            )
            val refreshed = runCatching { assetRefresher?.invoke(task) }.getOrNull()
            if (refreshed != null && refreshed.videoUrl.isNotBlank()) {
                val urlChanged = refreshed.videoUrl != task.videoUrl
                if (urlChanged) {
                    // Never stitch bytes across an incompatible refreshed asset unless validator confirms match
                    val staging = File(task.tempFilePath)
                    val part = File(tempDir, "${staging.name}.yuadl.part")
                    val hasValidator = !observedValidator.isNullOrBlank() || !task.expectedValidator.isNullOrBlank()
                    if (!hasValidator) {
                        part.delete()
                        File(tempDir, "${part.name}.partmeta.json").delete()
                        File(tempDir, "${part.name}.segmeta.json").delete()
                    }
                }
                taskDao.updateRefreshedUrls(
                    taskId = task.taskId,
                    videoUrl = refreshed.videoUrl,
                    backupUrlsJson = json.encodeToString(refreshed.backupUrls),
                    motionVideoUrl = refreshed.motionVideoUrl ?: task.motionVideoUrl,
                    motionBackupUrlsJson = if (refreshed.motionBackupUrls.isNotEmpty()) {
                        json.encodeToString(refreshed.motionBackupUrls)
                    } else task.motionBackupUrlsJson,
                    expectedValidator = observedValidator ?: task.expectedValidator,
                    updatedAt = System.currentTimeMillis()
                )
                val evOk = BackgroundHealthDiagnostics.appendEventJson(evStart, "URL_REFRESHED", "matched=true")
                taskDao.updateBackgroundEvents(task.taskId, evOk, System.currentTimeMillis())
                recordGlobalLifecycleEvent("URL_REFRESHED", "taskId=${task.taskId}")
                return true
            }
        }

        // 2. Recoverable network / screen-off / Doze / 429 / 503 -> WAITING_FOR_NETWORK or WAITING_FOR_SYSTEM
        val snap = BackgroundHealthDiagnostics.collectSnapshot(context)
        val canAutoDefer = isRecoverable && task.autoRetryCount < MAX_AUTO_RECOVERY_ATTEMPTS
        if (canAutoDefer) {
            val isOfflineOrWifiBlocked = !snap.networkConnected || !snap.networkValidated ||
                (settings.wifiOnlyDownloads && !snap.networkUnmetered)
            val isPowerOrBgConstrained = snap.deviceIdleDoze || !snap.screenInteractive ||
                snap.powerSaveMode || snap.isBackgroundRestricted
            val targetStatus = when {
                isOfflineOrWifiBlocked -> DownloadStatus.WAITING_FOR_NETWORK
                isPowerOrBgConstrained -> DownloadStatus.WAITING_FOR_SYSTEM
                else -> DownloadStatus.WAITING_FOR_NETWORK
            }
            val waitReason = when {
                settings.wifiOnlyDownloads && !snap.networkUnmetered -> WAIT_REASON_WIFI_ONLY
                !snap.networkConnected || !snap.networkValidated -> WAIT_REASON_NO_NETWORK
                snap.deviceIdleDoze -> WAIT_REASON_DOZE_IDLE
                !snap.screenInteractive || snap.powerSaveMode || snap.isBackgroundRestricted -> WAIT_REASON_SCREEN_OFF_POWER
                httpStatus == 429 || httpStatus == 503 -> "HTTP_${httpStatus}_BACKOFF"
                else -> WAIT_REASON_TRANSIENT_NETWORK
            }
            val displayMsg = when (targetStatus) {
                DownloadStatus.WAITING_FOR_NETWORK ->
                    if (waitReason == WAIT_REASON_WIFI_ONLY) locStr(R.string.error_wifi_only_paused)
                    else locStr(R.string.download_wait_network_auto_retry, task.autoRetryCount + 1, MAX_AUTO_RECOVERY_ATTEMPTS)
                DownloadStatus.WAITING_FOR_SYSTEM ->
                    locStr(R.string.download_wait_system_auto_retry, task.autoRetryCount + 1, MAX_AUTO_RECOVERY_ATTEMPTS)
                else -> locStr(R.string.download_wait_network_auto_retry, task.autoRetryCount + 1, MAX_AUTO_RECOVERY_ATTEMPTS)
            }
            deferTaskForRecovery(
                task = task,
                settings = settings,
                targetStatus = targetStatus,
                waitReason = waitReason,
                displayMessage = displayMsg,
                stage = stage,
                rawDetail = rawDetail,
                httpStatus = httpStatus,
                retryAfterSec = retryAfterSec,
                observedValidator = observedValidator,
                incrementRetry = true
            )
            return false
        }

        // 3. Unrecoverable failure or auto-recovery budget exhausted -> permanent FAILED with full diagnostics
        val evFail = BackgroundHealthDiagnostics.appendEventJson(task.backgroundEventsJson, "FAILED_TERMINAL", "stage=$stage http=$httpStatus retry=${task.autoRetryCount}")
        taskDao.updateBackgroundEvents(task.taskId, evFail, now)
        val diag = buildEnrichedDiagnosticReport(task.copy(backgroundEventsJson = evFail, lastHttpStatus = httpStatus), stage, rawDetail, snap)
        taskDao.updateFailureWithDiagnostics(
            taskId = task.taskId,
            status = DownloadStatus.FAILED.name,
            errorMessage = localizedFailureMsg,
            errorStage = stage,
            diagnosticReport = diag,
            recVideo = recoverableVideoPath,
            recAudio = recoverableAudioPath,
            stagingDirPath = stagingDirPath,
            updatedAt = now
        )
        return false
    }

    private suspend fun deferTaskForRecovery(
        task: DownloadTaskEntity,
        settings: AppSettings,
        targetStatus: DownloadStatus,
        waitReason: String,
        displayMessage: String,
        stage: String,
        rawDetail: String,
        httpStatus: Int?,
        retryAfterSec: Long?,
        observedValidator: String?,
        incrementRetry: Boolean
    ) {
        val now = System.currentTimeMillis()
        val nextRetryCount = if (incrementRetry) task.autoRetryCount + 1 else task.autoRetryCount
        val baseDelayMs = if (retryAfterSec != null && retryAfterSec > 0L) {
            retryAfterSec.coerceIn(5L, 180L) * 1000L
        } else {
            minOf(300_000L, 10_000L * (1L shl nextRetryCount.coerceIn(0, 5)))
        }
        val jitterMs = (baseDelayMs * (0.85 + (Math.random() * 0.30))).toLong().coerceAtLeast(5_000L)
        val snap = BackgroundHealthDiagnostics.collectSnapshot(context)
        val events = BackgroundHealthDiagnostics.appendEventJson(
            task.backgroundEventsJson,
            targetStatus.name,
            "reason=$waitReason http=$httpStatus attempt=$nextRetryCount delayMs=$jitterMs ${snap.toSanitizedDiagnosticLine()}"
        )
        val diag = buildEnrichedDiagnosticReport(
            task.copy(backgroundEventsJson = events, waitReason = waitReason, autoRetryCount = nextRetryCount, lastHttpStatus = httpStatus),
            stage,
            rawDetail,
            snap
        )
        taskDao.updateWaitState(
            taskId = task.taskId,
            status = targetStatus.name,
            waitReason = waitReason,
            errorMessage = displayMessage,
            autoRetryCount = nextRetryCount,
            nextRetryAtEpochMs = now + jitterMs,
            lastHttpStatus = httpStatus,
            expectedValidator = observedValidator ?: task.expectedValidator,
            backgroundEventsJson = events,
            diagnosticReport = diag,
            updatedAt = now
        )
        recordGlobalLifecycleEvent(targetStatus.name, "taskId=${task.taskId} reason=$waitReason delayMs=$jitterMs")
        DownloadRecoveryWorker.schedule(
            context = context,
            wifiOnly = settings.wifiOnlyDownloads,
            initialDelayMs = jitterMs,
            replaceExisting = false
        )
    }

    private fun updateThrottledProgress(
        taskId: String,
        status: String,
        stageLabel: String?,
        downloadedBytes: Long,
        totalBytes: Long?,
        speed: Long,
        eta: Long?,
        force: Boolean = false
    ) {
        val nowNs = System.nanoTime()
        val stateSig = "$status|${stageLabel.orEmpty()}"
        val prevNs = lastDbProgressWriteNs[taskId] ?: 0L
        val prevSig = lastDbProgressState[taskId]
        if (!force && prevSig == stateSig && (nowNs - prevNs) < DB_PROGRESS_THROTTLE_NS) return
        lastDbProgressWriteNs[taskId] = nowNs
        lastDbProgressState[taskId] = stateSig
        scope.launch {
            taskDao.updateStagedProgress(
                taskId = taskId,
                status = status,
                progressStage = stageLabel,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                speed = speed,
                eta = eta,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    private fun phaseToStatusName(phase: DownloadPhase): String = when (phase) {
        DownloadPhase.RESOLVING -> DownloadStatus.RESOLVING.name
        DownloadPhase.PROBING -> DownloadStatus.PROBING.name
        DownloadPhase.DOWNLOADING -> DownloadStatus.DOWNLOADING.name
        DownloadPhase.MUXING -> DownloadStatus.MUXING.name
        DownloadPhase.PACKAGING -> DownloadStatus.PACKAGING.name
        DownloadPhase.VERIFYING -> DownloadStatus.VERIFYING.name
        DownloadPhase.SAVING -> DownloadStatus.SAVING.name
    }

    /**
     * Executes a complete Live Photo download (both highest-quality still image AND highest-quality
     * motion MP4 video), reusing [VerifiedAssetCache] when available, verifying both files strictly,
     * and exporting either:
     * - Paired still image + motion MP4 (reliable default, matching pairId & sortable filenames), OR
     * - Experimental lossless Android Motion Photo 1.0 single-file JPEG (with automatic fallback to
     *   paired export if source image is non-JPEG or oversized).
     *
     * Never marks static-only as a motion success!
     */
    private suspend fun executeMotionPhotoTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val wallStartNs = System.nanoTime()
        val stillBackups = runCatching { json.decodeFromString<List<String>>(task.backupUrlsJson) }.getOrDefault(emptyList())
        val motionBackups = task.motionBackupUrlsJson?.let {
            runCatching { json.decodeFromString<List<String>>(it) }.getOrDefault(emptyList())
        }.orEmpty()
        val headers = runCatching { json.decodeFromString<Map<String, String>>(task.headersJson) }.getOrDefault(emptyMap())
        val motionUrl = task.motionVideoUrl?.takeIf { it.isNotBlank() }

        if (motionUrl == null) {
            val msg = locStr(R.string.motion_unavailable_fallback_notice)
            taskDao.updateFailureWithDiagnostics(
                task.taskId, DownloadStatus.FAILED.name, msg, "MOTION_SOURCE_MISSING",
                buildSimpleDiagnosticReport(task, "MOTION_SOURCE_MISSING", msg), null, null, null, System.currentTimeMillis()
            )
            return
        }

        val slotIndex = (task.batchIndex ?: 1) - 1
        val stillCacheKey = VerifiedAssetCache.buildAssetKey(task.platform, task.itemId, slotIndex, "photo", task.formatId.substringBefore(":motion"))
        val motionCacheKey = VerifiedAssetCache.buildAssetKey(task.platform, task.itemId, slotIndex, "motion_video", task.pairId ?: "default")

        val stillStaging = File(task.tempFilePath)
        val motionStaging = File(tempDir, "${task.taskId}_motion.mp4")
        val packedStaging = File(tempDir, "${task.taskId}_motion_packed.jpg")
        var cacheHits = 0
        var totalReqCount = 0
        var totalRetries = 0
        var netMs = 0L

        try {
            // Step 1: Acquire verified still photo (cache hit or network fetch)
            updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, "1/2", 0L, task.totalBytes, 0L, null, force = true)
            val cachedStill = verifiedAssetCache.lookup(stillCacheKey)
            val verifiedStillMeta = if (cachedStill != null && verifiedAssetCache.copyToDestination(cachedStill, stillStaging)) {
                cacheHits++
                mediaInspector.inspectLocalImage(stillStaging)
            } else {
                val imgRes = downloadEngine.downloadImageAsset(
                    urls = listOf(task.videoUrl) + stillBackups,
                    headers = headers,
                    destinationFile = stillStaging,
                    tempDir = tempDir,
                    control = handle,
                    verifyIntegrity = true,
                    onProgress = { p ->
                        updateThrottledProgress(task.taskId, phaseToStatusName(p.phase), "1/2", p.downloadedBytes, p.totalBytes, p.speedBytesPerSec, p.etaSeconds)
                    }
                )
                when (imgRes) {
                    is ImageDownloadResult.Completed -> {
                        totalReqCount += imgRes.telemetry.requestCount
                        totalRetries += imgRes.telemetry.retryCount
                        netMs += imgRes.telemetry.networkTransferMs
                        verifiedAssetCache.putVerified(
                            assetKey = stillCacheKey,
                            verifiedSourceFile = imgRes.outputFile,
                            kind = "photo",
                            extension = ImageHeaderParser.extensionForFormat(imgRes.verifiedImage.format, imgRes.verifiedImage.mimeType, task.targetFileName),
                            etag = imgRes.etag,
                            lastModified = imgRes.lastModified,
                            width = imgRes.verifiedImage.width,
                            height = imgRes.verifiedImage.height,
                            format = imgRes.verifiedImage.format
                        )
                        imgRes.verifiedImage
                    }
                    is ImageDownloadResult.Paused -> {
                        if (task.taskId !in systemDeferringTaskIds) {
                            taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, imgRes.downloadedBytes, imgRes.totalBytes, 0L, null, System.currentTimeMillis())
                        }
                        return
                    }
                    is ImageDownloadResult.Cancelled -> {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                        return
                    }
                    is ImageDownloadResult.InsufficientStorage -> {
                        val msg = locStr(R.string.error_insufficient_storage, imgRes.requiredBytes / (1024 * 1024), imgRes.availableBytes / (1024 * 1024))
                        taskDao.updateFailureWithDiagnostics(task.taskId, DownloadStatus.FAILED.name, msg, "STORAGE_CHECK", buildSimpleDiagnosticReport(task, "STORAGE_CHECK", msg), null, null, null, System.currentTimeMillis())
                        return
                    }
                    is ImageDownloadResult.Failed -> {
                        val refreshed = handleFailureOrScheduleRecovery(
                            task = task,
                            settings = settings,
                            stage = "DOWNLOAD",
                            localizedFailureMsg = imgRes.reason,
                            rawDetail = imgRes.reason + "\n" + imgRes.telemetry.toSanitizedDiagnosticBlock(),
                            httpStatus = imgRes.httpStatus,
                            isRecoverable = imgRes.isRecoverable,
                            isUrlExpired = imgRes.isUrlExpired,
                            retryAfterSec = imgRes.retryAfterSec,
                            observedValidator = imgRes.observedValidator,
                            recoverableVideoPath = imgRes.recoverableTempFile?.absolutePath,
                            recoverableAudioPath = null,
                            stagingDirPath = null
                        )
                        if (refreshed) {
                            taskDao.getById(task.taskId)?.let { executeMotionPhotoTask(it, settings, handle) }
                        }
                        return
                    }
                }
            }

            if (handle.isCancelled) {
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                return
            }

            // Step 2: Acquire verified Live Photo motion MP4 (cache hit or network fetch)
            val stillSize = stillStaging.length()
            updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, "2/2", stillSize, task.totalBytes, 0L, null, force = true)
            val cachedMotion = verifiedAssetCache.lookup(motionCacheKey)
            val verifiedMotionMeta = if (cachedMotion != null && verifiedAssetCache.copyToDestination(cachedMotion, motionStaging)) {
                cacheHits++
                mediaInspector.inspectLocalFile(motionStaging)
            } else {
                val vidRes = downloadEngine.downloadMotionVideoAsset(
                    urls = listOf(motionUrl) + motionBackups,
                    headers = headers,
                    destinationFile = motionStaging,
                    tempDir = tempDir,
                    control = handle,
                    verifyIntegrity = true,
                    onProgress = { p ->
                        val segNote = if (p.activeSegments > 1) "2/2 · ${p.activeSegments}seg" else "2/2"
                        updateThrottledProgress(task.taskId, phaseToStatusName(p.phase), segNote, stillSize + p.downloadedBytes, p.totalBytes?.let { stillSize + it }, p.speedBytesPerSec, p.etaSeconds)
                    }
                )
                when (vidRes) {
                    is DownloadResult.Completed -> {
                        totalReqCount += vidRes.telemetry.requestCount
                        totalRetries += vidRes.telemetry.retryCount
                        netMs += vidRes.telemetry.networkTransferMs
                        verifiedAssetCache.putVerified(
                            assetKey = motionCacheKey,
                            verifiedSourceFile = vidRes.outputFile,
                            kind = "motion_video",
                            extension = "mp4",
                            etag = vidRes.etag,
                            lastModified = vidRes.lastModified,
                            width = vidRes.verifiedMetadata.width,
                            height = vidRes.verifiedMetadata.height,
                            format = "mp4",
                            durationMs = vidRes.verifiedMetadata.durationMs
                        )
                        vidRes.verifiedMetadata
                    }
                    is DownloadResult.Paused -> {
                        if (task.taskId !in systemDeferringTaskIds) {
                            taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, stillSize + vidRes.downloadedBytes, task.totalBytes, 0L, null, System.currentTimeMillis())
                        }
                        return
                    }
                    is DownloadResult.Cancelled -> {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                        return
                    }
                    is DownloadResult.InsufficientStorage -> {
                        val msg = locStr(R.string.error_insufficient_storage, vidRes.requiredBytes / (1024 * 1024), vidRes.availableBytes / (1024 * 1024))
                        taskDao.updateFailureWithDiagnostics(task.taskId, DownloadStatus.FAILED.name, msg, "STORAGE_CHECK", buildSimpleDiagnosticReport(task, "STORAGE_CHECK", msg), null, null, null, System.currentTimeMillis())
                        return
                    }
                    is DownloadResult.Failed -> {
                        // NEVER mark static-only as motion success! Surface failure cleanly or defer recovery while verified still remains cached.
                        val msg = locStr(R.string.motion_video_download_failed, vidRes.reason)
                        val refreshed = handleFailureOrScheduleRecovery(
                            task = task,
                            settings = settings,
                            stage = "MOTION_VIDEO_DOWNLOAD",
                            localizedFailureMsg = msg,
                            rawDetail = vidRes.reason + "\n" + vidRes.telemetry.toSanitizedDiagnosticBlock(),
                            httpStatus = vidRes.httpStatus,
                            isRecoverable = vidRes.isRecoverable,
                            isUrlExpired = vidRes.isUrlExpired,
                            retryAfterSec = vidRes.retryAfterSec,
                            observedValidator = vidRes.observedValidator,
                            recoverableVideoPath = null,
                            recoverableAudioPath = vidRes.recoverableTempFile?.absolutePath,
                            stagingDirPath = null
                        )
                        if (refreshed) {
                            taskDao.getById(task.taskId)?.let { executeMotionPhotoTask(it, settings, handle) }
                        }
                        return
                    }
                    else -> {
                        val msg = locStr(R.string.error_integrity_failed)
                        taskDao.updateFailureWithDiagnostics(task.taskId, DownloadStatus.FAILED.name, msg, "VERIFY", buildSimpleDiagnosticReport(task, "VERIFY", msg), null, null, null, System.currentTimeMillis())
                        return
                    }
                }
            }

            if (!verifiedMotionMeta.isIntegrityValid) {
                val msg = locStr(R.string.motion_video_download_failed, verifiedMotionMeta.integrityDetails ?: "corrupt MP4")
                taskDao.updateFailureWithDiagnostics(task.taskId, DownloadStatus.FAILED.name, msg, "VERIFY", buildSimpleDiagnosticReport(task, "VERIFY", msg), null, null, null, System.currentTimeMillis())
                return
            }

            val totalBytes = stillStaging.length() + motionStaging.length()
            val realStillExt = ImageHeaderParser.extensionForFormat(verifiedStillMeta.format, verifiedStillMeta.mimeType, task.targetFileName)
            val realStillMime = verifiedStillMeta.mimeType ?: ImageHeaderParser.mimeForExtension(realStillExt)
            val baseName = task.targetFileName.substringBeforeLast('.')
            val wantSingleFile = task.deliveryType == StreamDeliveryType.MOTION_PHOTO_SINGLE.name ||
                task.motionOutputMode == MotionPhotoOutputMode.EXPERIMENTAL_SINGLE_FILE_MOTION_PHOTO.name

            var pkgMs = 0L
            var saveMs = 0L
            var exportedPrimaryUri: String? = null
            var exportedPrimaryPath: String? = null
            var exportedPrimaryName: String = "$baseName.$realStillExt"
            var exportedCompanionUri: String? = null
            var exportedCompanionName: String? = null
            var finalSize = totalBytes
            var outputNotice: String? = null

            val saveStartNs = System.nanoTime()
            if (wantSingleFile) {
                updateThrottledProgress(task.taskId, DownloadStatus.PACKAGING.name, "Motion Photo 1.0", totalBytes, totalBytes, 0L, 0L, force = true)
                val pkgStartNs = System.nanoTime()
                val packRes = runCatching {
                    MotionPhotoPackager.packageLosslessJpegMotionPhoto(stillStaging, motionStaging, packedStaging)
                }.getOrNull()
                pkgMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - pkgStartNs)

                if (packRes is com.hmy0901.yuadl.core.media.MotionPhotoPackageResult.Success &&
                    packedStaging.exists() && packedStaging.length() > stillStaging.length()
                ) {
                    updateThrottledProgress(task.taskId, DownloadStatus.SAVING.name, "Motion Photo 1.0", packedStaging.length(), packedStaging.length(), 0L, 0L, force = true)
                    val exp = storageExporter.exportImageFile(packedStaging, "image/jpeg", "${baseName}_motion.jpg", settings)
                    exportedPrimaryUri = exp.contentUri
                    exportedPrimaryPath = exp.filePath
                    exportedPrimaryName = exp.finalFileName
                    finalSize = packedStaging.length()
                    outputNotice = locStr(R.string.motion_single_file_experimental_notice)
                } else {
                    outputNotice = locStr(R.string.motion_single_file_fallback_paired_notice)
                }
            }

            if (exportedPrimaryUri == null && exportedPrimaryPath == null) {
                // Default reliable paired export: Pictures/YuaDL/<base>.<ext> + Movies/YuaDL/<base>_motion.mp4
                updateThrottledProgress(task.taskId, DownloadStatus.SAVING.name, "2/2", totalBytes, totalBytes, 0L, 0L, force = true)
                val expStill = storageExporter.exportImageFile(stillStaging, realStillMime, "$baseName.$realStillExt", settings)
                val expMotion = storageExporter.exportVideo(motionStaging, "${baseName}_motion.mp4", settings)
                exportedPrimaryUri = expStill.contentUri
                exportedPrimaryPath = expStill.filePath
                exportedPrimaryName = expStill.finalFileName
                exportedCompanionUri = expMotion.contentUri
                exportedCompanionName = expMotion.finalFileName
            }
            saveMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - saveStartNs)

            val totalWallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wallStartNs).coerceAtLeast(1L)
            val telemetry = TransferTelemetrySummary(
                totalWallMs = totalWallMs,
                networkTransferMs = netMs,
                packageOrComposeMs = pkgMs,
                saveExportMs = saveMs,
                bytesTransferred = finalSize,
                effectiveThroughputBytesPerSec = (finalSize * 1000L) / totalWallMs,
                requestCount = totalReqCount,
                retryCount = totalRetries,
                cacheHitCount = cacheHits
            )
            val diagText = DiagnosticsSanitizer.sanitize(
                buildString {
                    appendLine(buildSimpleDiagnosticReport(task, "SUCCESS", "pairId=${task.pairId}, mode=${task.motionOutputMode}, companion=$exportedCompanionName"))
                    appendLine("still=${verifiedStillMeta.width}x${verifiedStillMeta.height} (${verifiedStillMeta.format})")
                    appendLine("motionVideo=${verifiedMotionMeta.width}x${verifiedMotionMeta.height} ${verifiedMotionMeta.fps}fps ${verifiedMotionMeta.videoCodec} durMs=${verifiedMotionMeta.durationMs}")
                    appendLine(telemetry.toSanitizedDiagnosticBlock())
                }
            )

            val now = System.currentTimeMillis()
            val history = HistoryEntity(
                id = task.taskId,
                platform = task.platform,
                itemId = task.itemId,
                formatId = task.formatId,
                sourceUrl = task.sourceUrl,
                canonicalUrl = task.canonicalUrl,
                title = task.title,
                authorName = task.authorName,
                coverUrl = task.coverUrl,
                fileName = exportedPrimaryName,
                contentUri = exportedPrimaryUri,
                filePath = exportedPrimaryPath,
                fileSizeBytes = finalSize,
                durationMs = verifiedMotionMeta.durationMs,
                width = verifiedMotionMeta.width ?: verifiedStillMeta.width,
                height = verifiedMotionMeta.height ?: verifiedStillMeta.height,
                fps = verifiedMotionMeta.fps,
                videoCodec = verifiedMotionMeta.videoCodec.name,
                audioCodec = verifiedMotionMeta.audioCodec.name,
                videoBitrateBps = verifiedMotionMeta.videoBitrateBps,
                audioBitrateBps = verifiedMotionMeta.audioBitrateBps,
                totalBitrateBps = verifiedMotionMeta.totalBitrateBps,
                dynamicRange = verifiedMotionMeta.dynamicRange.name,
                container = if (exportedCompanionUri != null) "$realStillExt+mp4" else "jpg(motion)",
                watermarkStatus = task.watermarkStatus,
                metadataVerified = verifiedStillMeta.isIntegrityValid && verifiedMotionMeta.isIntegrityValid,
                completedAtEpochMs = now,
                mediaType = MEDIA_TYPE_MOTION_PHOTO,
                mimeType = realStillMime,
                isLocallySynthesized = false,
                description = task.description,
                diagnosticReport = diagText,
                pairId = task.pairId,
                motionType = task.motionType ?: MotionAssetType.LIVE_PHOTO_PAIR.name,
                companionUri = exportedCompanionUri,
                companionFileName = exportedCompanionName
            )
            historyDao.insert(history)
            taskDao.upsert(
                task.copy(
                    status = DownloadStatus.COMPLETED.name,
                    targetFileName = exportedPrimaryName,
                    downloadedBytes = finalSize,
                    totalBytes = finalSize,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    outputUriOrPath = exportedPrimaryUri ?: exportedPrimaryPath,
                    mimeType = realStillMime,
                    errorMessage = null,
                    errorStage = null,
                    diagnosticReport = diagText,
                    telemetrySummary = telemetry.toSanitizedDiagnosticBlock(),
                    progressStage = null,
                    verifiedWidth = verifiedMotionMeta.width ?: verifiedStillMeta.width,
                    verifiedHeight = verifiedMotionMeta.height ?: verifiedStillMeta.height,
                    verifiedFps = verifiedMotionMeta.fps,
                    verifiedVideoCodec = verifiedMotionMeta.videoCodec.name,
                    verifiedAudioCodec = verifiedMotionMeta.audioCodec.name,
                    verifiedBitrateBps = verifiedMotionMeta.videoBitrateBps ?: verifiedMotionMeta.totalBitrateBps,
                    verifiedDurationMs = verifiedMotionMeta.durationMs,
                    fallbackNotice = outputNotice,
                    updatedAtEpochMs = now
                )
            )
        } catch (e: Exception) {
            val msg = locStr(R.string.error_export_failed, e.message ?: "IO")
            taskDao.updateFailureWithDiagnostics(
                task.taskId, DownloadStatus.FAILED.name, msg, "EXPORT",
                buildSimpleDiagnosticReport(task, "EXPORT", e.stackTraceToString()),
                null, null, null, System.currentTimeMillis()
            )
        } finally {
            stillStaging.delete()
            motionStaging.delete()
            packedStaging.delete()
        }
    }

    private suspend fun executeImageTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val wallStartNs = System.nanoTime()
        val backupUrls = runCatching { json.decodeFromString<List<String>>(task.backupUrlsJson) }.getOrDefault(emptyList())
        val headers = runCatching { json.decodeFromString<Map<String, String>>(task.headersJson) }.getOrDefault(emptyMap())
        val stagingDest = File(task.tempFilePath)
        val slotIndex = (task.batchIndex ?: 1) - 1
        val cacheKey = VerifiedAssetCache.buildAssetKey(task.platform, task.itemId, slotIndex, "photo", task.formatId)

        updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, null, task.downloadedBytes, task.totalBytes, 0L, null, force = true)

        // Check shared verified asset cache first (0 network requests on retry/re-download!)
        val cached = verifiedAssetCache.lookup(cacheKey)
        val result: ImageDownloadResult = if (cached != null && verifiedAssetCache.copyToDestination(cached, stagingDest)) {
            val verified = mediaInspector.inspectLocalImage(stagingDest)
            if (verified.isIntegrityValid) {
                val wallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wallStartNs).coerceAtLeast(1L)
                ImageDownloadResult.Completed(
                    outputFile = stagingDest,
                    fileSizeBytes = stagingDest.length(),
                    verifiedImage = verified,
                    usedUrl = "cache://$cacheKey",
                    telemetry = TransferTelemetrySummary(
                        totalWallMs = wallMs,
                        bytesTransferred = stagingDest.length(),
                        cacheHitCount = 1
                    )
                )
            } else {
                verifiedAssetCache.evictKey(cacheKey)
                downloadEngine.downloadImageAsset(
                    urls = listOf(task.videoUrl) + backupUrls,
                    headers = headers,
                    destinationFile = stagingDest,
                    tempDir = tempDir,
                    expectedSize = task.totalBytes,
                    control = handle,
                    verifyIntegrity = true,
                    onProgress = { p ->
                        updateThrottledProgress(task.taskId, phaseToStatusName(p.phase), null, p.downloadedBytes, p.totalBytes, p.speedBytesPerSec, p.etaSeconds)
                    }
                )
            }
        } else {
            downloadEngine.downloadImageAsset(
                urls = listOf(task.videoUrl) + backupUrls,
                headers = headers,
                destinationFile = stagingDest,
                tempDir = tempDir,
                expectedSize = task.totalBytes,
                control = handle,
                verifyIntegrity = true,
                onProgress = { p ->
                    updateThrottledProgress(task.taskId, phaseToStatusName(p.phase), null, p.downloadedBytes, p.totalBytes, p.speedBytesPerSec, p.etaSeconds)
                }
            )
        }

        val now = System.currentTimeMillis()
        when (result) {
            is ImageDownloadResult.Completed -> {
                try {
                    val imgMeta = result.verifiedImage
                    val realExt = ImageHeaderParser.extensionForFormat(imgMeta.format, imgMeta.mimeType, task.targetFileName)
                    val realMime = imgMeta.mimeType ?: task.mimeType ?: ImageHeaderParser.mimeForExtension(realExt)
                    val baseTarget = task.targetFileName.substringBeforeLast('.')
                    val finalTargetName = "$baseTarget.$realExt"

                    if (result.telemetry.cacheHitCount == 0) {
                        verifiedAssetCache.putVerified(
                            assetKey = cacheKey,
                            verifiedSourceFile = result.outputFile,
                            kind = "photo",
                            extension = realExt,
                            etag = result.etag,
                            lastModified = result.lastModified,
                            width = imgMeta.width,
                            height = imgMeta.height,
                            format = imgMeta.format
                        )
                    }

                    updateThrottledProgress(task.taskId, DownloadStatus.SAVING.name, null, result.fileSizeBytes, result.fileSizeBytes, 0L, 0L, force = true)
                    val saveStartNs = System.nanoTime()
                    val exported = storageExporter.exportImageFile(result.outputFile, realMime, finalTargetName, settings)
                    val saveMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - saveStartNs)
                    result.outputFile.delete()

                    val finalTelemetry = result.telemetry.copy(
                        saveExportMs = saveMs,
                        totalWallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wallStartNs).coerceAtLeast(1L)
                    )
                    val inferredMotion = imgMeta.inferMotionAssetType()
                    val resolvedMotionType = if (inferredMotion != MotionAssetType.STATIC_IMAGE) inferredMotion.name else task.motionType
                    val resolvedMediaType = if (inferredMotion != MotionAssetType.STATIC_IMAGE) MEDIA_TYPE_MOTION_PHOTO else task.mediaType

                    val history = HistoryEntity(
                        id = task.taskId,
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
                        durationMs = imgMeta.durationMs,
                        width = imgMeta.width,
                        height = imgMeta.height,
                        fps = null,
                        videoCodec = "NA",
                        audioCodec = "NA",
                        videoBitrateBps = null,
                        audioBitrateBps = null,
                        totalBitrateBps = null,
                        dynamicRange = "UNKNOWN",
                        container = imgMeta.format ?: realExt,
                        watermarkStatus = task.watermarkStatus,
                        metadataVerified = imgMeta.isIntegrityValid,
                        completedAtEpochMs = now,
                        mediaType = resolvedMediaType,
                        mimeType = realMime,
                        isLocallySynthesized = false,
                        description = task.description,
                        diagnosticReport = finalTelemetry.toSanitizedDiagnosticBlock(),
                        pairId = task.pairId,
                        motionType = resolvedMotionType
                    )
                    historyDao.insert(history)
                    taskDao.upsert(
                        task.copy(
                            status = DownloadStatus.COMPLETED.name,
                            mediaType = resolvedMediaType,
                            motionType = resolvedMotionType,
                            downloadedBytes = result.fileSizeBytes,
                            totalBytes = result.fileSizeBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = 0L,
                            outputUriOrPath = exported.contentUri ?: exported.filePath,
                            mimeType = realMime,
                            errorMessage = null,
                            errorStage = null,
                            progressStage = null,
                            telemetrySummary = finalTelemetry.toSanitizedDiagnosticBlock(),
                            verifiedWidth = imgMeta.width,
                            verifiedHeight = imgMeta.height,
                            updatedAtEpochMs = now
                        )
                    )
                } catch (e: Exception) {
                    val msg = locStr(R.string.error_export_failed, e.message ?: "IO")
                    taskDao.updateFailureWithDiagnostics(
                        taskId = task.taskId,
                        status = DownloadStatus.FAILED.name,
                        errorMessage = msg,
                        errorStage = "EXPORT",
                        diagnosticReport = buildSimpleDiagnosticReport(task, "EXPORT", e.stackTraceToString()),
                        recVideo = result.outputFile.absolutePath,
                        recAudio = null,
                        stagingDirPath = null,
                        updatedAt = now
                    )
                }
            }
            is ImageDownloadResult.Paused -> {
                if (task.taskId !in systemDeferringTaskIds) {
                    taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, result.downloadedBytes, result.totalBytes, 0L, null, now)
                }
            }
            is ImageDownloadResult.Cancelled -> {
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
            }
            is ImageDownloadResult.InsufficientStorage -> {
                val needMb = result.requiredBytes / (1024 * 1024)
                val availMb = result.availableBytes / (1024 * 1024)
                val msg = locStr(R.string.error_insufficient_storage, needMb, availMb)
                taskDao.updateFailureWithDiagnostics(
                    task.taskId, DownloadStatus.FAILED.name, msg, "STORAGE_CHECK",
                    buildSimpleDiagnosticReport(task, "STORAGE_CHECK", msg), null, null, null, now
                )
            }
            is ImageDownloadResult.Failed -> {
                val isIntegrity = result.reason.startsWith("Image integrity verification failed")
                val stage = if (isIntegrity) "VERIFY" else "DOWNLOAD"
                val msg = if (isIntegrity) locStr(R.string.error_image_integrity_failed) else result.reason
                val refreshed = handleFailureOrScheduleRecovery(
                    task = task,
                    settings = settings,
                    stage = stage,
                    localizedFailureMsg = msg,
                    rawDetail = result.reason + "\n" + result.telemetry.toSanitizedDiagnosticBlock(),
                    httpStatus = result.httpStatus,
                    isRecoverable = !isIntegrity && result.isRecoverable,
                    isUrlExpired = !isIntegrity && result.isUrlExpired,
                    retryAfterSec = result.retryAfterSec,
                    observedValidator = result.observedValidator,
                    recoverableVideoPath = result.recoverableTempFile?.absolutePath,
                    recoverableAudioPath = null,
                    stagingDirPath = null
                )
                if (refreshed) {
                    taskDao.getById(task.taskId)?.let { executeImageTask(it, settings, handle) }
                }
            }
        }
    }

    private suspend fun executeAudioTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val wallStartNs = System.nanoTime()
        val backupUrls = runCatching { json.decodeFromString<List<String>>(task.backupUrlsJson) }.getOrDefault(emptyList())
        val headers = runCatching { json.decodeFromString<Map<String, String>>(task.headersJson) }.getOrDefault(emptyMap())
        val stagingDest = File(task.tempFilePath)
        val audioCacheKey = VerifiedAssetCache.buildAssetKey(task.platform, task.itemId, 0, "audio", task.formatId)

        updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, null, task.downloadedBytes, task.totalBytes, 0L, null, force = true)

        val cached = verifiedAssetCache.lookup(audioCacheKey)
        val result: DownloadResult = if (cached != null && verifiedAssetCache.copyToDestination(cached, stagingDest)) {
            val verified = mediaInspector.inspectLocalAudio(stagingDest)
            if (verified.isIntegrityValid) {
                DownloadResult.Completed(
                    outputFile = stagingDest,
                    fileSizeBytes = stagingDest.length(),
                    verifiedMetadata = verified,
                    telemetry = TransferTelemetrySummary(
                        totalWallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wallStartNs).coerceAtLeast(1L),
                        bytesTransferred = stagingDest.length(),
                        cacheHitCount = 1
                    )
                )
            } else {
                verifiedAssetCache.evictKey(audioCacheKey)
                downloadEngine.downloadAudioAsset(
                    urls = listOf(task.videoUrl) + backupUrls,
                    headers = headers,
                    destinationFile = stagingDest,
                    tempDir = tempDir,
                    expectedSize = task.totalBytes,
                    control = handle,
                    verifyIntegrity = true,
                    onProgress = { p ->
                        updateThrottledProgress(task.taskId, phaseToStatusName(p.phase), null, p.downloadedBytes, p.totalBytes, p.speedBytesPerSec, p.etaSeconds)
                    }
                )
            }
        } else {
            downloadEngine.downloadAudioAsset(
                urls = listOf(task.videoUrl) + backupUrls,
                headers = headers,
                destinationFile = stagingDest,
                tempDir = tempDir,
                expectedSize = task.totalBytes,
                control = handle,
                verifyIntegrity = true,
                onProgress = { p ->
                    updateThrottledProgress(task.taskId, phaseToStatusName(p.phase), null, p.downloadedBytes, p.totalBytes, p.speedBytesPerSec, p.etaSeconds)
                }
            )
        }

        val now = System.currentTimeMillis()
        when (result) {
            is DownloadResult.Completed -> {
                try {
                    val meta = result.verifiedMetadata
                    val realExt = ImageHeaderParser.extensionForFormat(meta.container, task.mimeType, task.targetFileName)
                        .takeIf { it in setOf("m4a", "mp3", "aac", "ogg", "flac") } ?: "m4a"
                    val realMime = ImageHeaderParser.mimeForExtension(realExt)
                    val baseTarget = task.targetFileName.substringBeforeLast('.')
                    val finalTargetName = "$baseTarget.$realExt"

                    if (result.telemetry.cacheHitCount == 0) {
                        verifiedAssetCache.putVerified(
                            assetKey = audioCacheKey,
                            verifiedSourceFile = result.outputFile,
                            kind = "audio",
                            extension = realExt,
                            etag = result.etag,
                            lastModified = result.lastModified,
                            format = meta.container ?: realExt,
                            durationMs = meta.durationMs
                        )
                    }

                    updateThrottledProgress(task.taskId, DownloadStatus.SAVING.name, null, result.fileSizeBytes, result.fileSizeBytes, 0L, 0L, force = true)
                    val exported = storageExporter.exportAudioFile(result.outputFile, realMime, finalTargetName, settings)
                    result.outputFile.delete()

                    val history = HistoryEntity(
                        id = task.taskId,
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
                        width = null,
                        height = null,
                        fps = null,
                        videoCodec = "NA",
                        audioCodec = meta.audioCodec.name,
                        videoBitrateBps = null,
                        audioBitrateBps = meta.audioBitrateBps ?: meta.totalBitrateBps,
                        totalBitrateBps = meta.totalBitrateBps,
                        dynamicRange = "UNKNOWN",
                        container = meta.container ?: realExt,
                        watermarkStatus = task.watermarkStatus,
                        metadataVerified = meta.isIntegrityValid,
                        completedAtEpochMs = now,
                        mediaType = MEDIA_TYPE_AUDIO,
                        mimeType = realMime,
                        isLocallySynthesized = false,
                        description = task.description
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
                            mimeType = realMime,
                            errorMessage = null,
                            errorStage = null,
                            verifiedAudioCodec = meta.audioCodec.name,
                            verifiedBitrateBps = meta.audioBitrateBps ?: meta.totalBitrateBps,
                            verifiedDurationMs = meta.durationMs,
                            updatedAtEpochMs = now
                        )
                    )
                } catch (e: Exception) {
                    val msg = locStr(R.string.error_export_failed, e.message ?: "IO")
                    taskDao.updateFailureWithDiagnostics(
                        task.taskId, DownloadStatus.FAILED.name, msg, "EXPORT",
                        buildSimpleDiagnosticReport(task, "EXPORT", e.stackTraceToString()),
                        result.outputFile.absolutePath, null, null, now
                    )
                }
            }
            is DownloadResult.Paused -> {
                if (task.taskId !in systemDeferringTaskIds) {
                    taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, result.downloadedBytes, result.totalBytes, 0L, null, now)
                }
            }
            is DownloadResult.Cancelled -> taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
            is DownloadResult.InsufficientStorage -> {
                val needMb = result.requiredBytes / (1024 * 1024)
                val availMb = result.availableBytes / (1024 * 1024)
                val msg = locStr(R.string.error_insufficient_storage, needMb, availMb)
                taskDao.updateFailureWithDiagnostics(
                    task.taskId, DownloadStatus.FAILED.name, msg, "STORAGE_CHECK",
                    buildSimpleDiagnosticReport(task, "STORAGE_CHECK", msg), null, null, null, now
                )
            }
            is DownloadResult.Failed -> {
                val isIntegrity = result.reason.startsWith("Media integrity verification failed")
                val stage = if (isIntegrity) "VERIFY" else "DOWNLOAD"
                val msg = if (isIntegrity) locStr(R.string.error_integrity_failed) else result.reason
                val refreshed = handleFailureOrScheduleRecovery(
                    task = task,
                    settings = settings,
                    stage = stage,
                    localizedFailureMsg = msg,
                    rawDetail = result.reason + "\n" + result.telemetry.toSanitizedDiagnosticBlock(),
                    httpStatus = result.httpStatus,
                    isRecoverable = !isIntegrity && result.isRecoverable,
                    isUrlExpired = !isIntegrity && result.isUrlExpired,
                    retryAfterSec = result.retryAfterSec,
                    observedValidator = result.observedValidator,
                    recoverableVideoPath = result.recoverableTempFile?.absolutePath,
                    recoverableAudioPath = null,
                    stagingDirPath = null
                )
                if (refreshed) {
                    taskDao.getById(task.taskId)?.let { executeAudioTask(it, settings, handle) }
                }
            }
            else -> {
                val msg = locStr(R.string.error_integrity_failed)
                taskDao.updateFailureWithDiagnostics(
                    task.taskId, DownloadStatus.FAILED.name, msg, "VERIFY",
                    buildSimpleDiagnosticReport(task, "VERIFY", msg), null, null, null, now
                )
            }
        }
    }

    /**
     * Local Slideshow synthesis with:
     * - Persistent verified staging (`staging/synth_<taskId>/` + `manifest.json`) preserved across failures
     *   so retry verifies SHA-256 + integrity and REUSES intact photos/audio without re-downloading 58 photos!
     * - Dynamic MediaCodec HEVC/H.264 capability check before downloading
     * - Stage-by-stage privacy-sanitized diagnostic report persisted to Room on both failure and success
     * - Distinct phases: DOWNLOADING (0..35%) -> COMPOSING (35..92%) -> VERIFYING (93..99%) -> COMPLETED (100%)
     * - Deletes staging ONLY on successful verified export or explicit cancel!
     */
    private suspend fun executeSlideshowTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val payload = task.composerPayloadJson?.let {
            runCatching { json.decodeFromString<SlideshowTaskPayload>(it) }.getOrNull()
        }
        if (payload == null || payload.photos.isEmpty()) {
            val msg = locStr(R.string.slideshow_error_invalid_payload)
            taskDao.updateFailureWithDiagnostics(
                task.taskId, DownloadStatus.FAILED.name, msg, "INIT",
                buildSimpleDiagnosticReport(task, "INIT", msg), null, null, null, System.currentTimeMillis()
            )
            return
        }

        // Pre-flight check: ensure device has at least one HEVC or H.264 hardware/software encoder
        val deviceCaps = slideshowComposer.queryDeviceCapabilities()
        if (!deviceCaps.supportsHevc && !deviceCaps.supportsAvc) {
            val msg = locStr(R.string.slideshow_error_encoder_unsupported)
            val detail = "Scanned encoders: ${deviceCaps.allScannedEncoders.joinToString(" | ").ifBlank { "NONE" }}"
            taskDao.updateFailureWithDiagnostics(
                task.taskId, DownloadStatus.FAILED.name, msg, "CAPABILITY_QUERY",
                buildSimpleDiagnosticReport(task, "CAPABILITY_QUERY", detail), null, null, null, System.currentTimeMillis()
            )
            return
        }

        val workDir = File(tempDir, "synth_${task.taskId}").apply { mkdirs() }
        val manifestFile = File(workDir, "manifest.json")
        val optionsSig = "${payload.options.resolutionPreset}_${payload.options.canvasFitMode}_${payload.options.canvasOrientation}_${payload.options.autoAspectStrategy}_${payload.options.videoCodec}_${payload.options.fps}_${payload.options.bitrateMode}_${payload.options.manualBitrateMbps}_${payload.options.motionPolicy}_${payload.options.allowDownscaleFallback}_${payload.options.approvedFallbackCanvasWidth}x${payload.options.approvedFallbackCanvasHeight}"
        var manifest = loadStagingManifest(manifestFile)
            ?.takeIf { it.taskId == task.taskId }
            ?: SlideshowStagingManifest(taskId = task.taskId, optionsSignature = optionsSig)
        val photoEntries = ConcurrentHashMap(manifest.photos)
        val motionEntries = ConcurrentHashMap(manifest.motionVideos)
        var audioEntry = manifest.audio

        val stagingOut = File(task.tempFilePath)
        var preserveStagingOnExit = true
        val wallStartNs = System.nanoTime()
        val reusedPhotoCount = AtomicInteger(0)
        val cacheHitCount = AtomicInteger(0)
        val fallbackCount = AtomicInteger(0)
        val fetchRequests = AtomicInteger(0)
        val fetchRetries = AtomicInteger(0)
        val fetchedBytes = AtomicLong(0L)

        try {
            // Phase 1 (0..35%): Bounded CONCURRENT fetch (honoring settings.maxConcurrentDownloads 1..8)
            // + shared VerifiedAssetCache reuse across download/preview/slideshow/retry!
            val wantMotionClips = payload.options.motionPolicy == MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION
            val totalMotionAssets = if (wantMotionClips) payload.photos.count { it.motionVideoUrls.isNotEmpty() } else 0
            val hasAudioAsset = payload.audioUrls.isNotEmpty() && payload.options.musicPolicy != MusicLengthPolicy.NO_AUDIO
            val totalAssets = payload.photos.size + totalMotionAssets + if (hasAudioAsset) 1 else 0
            val completedAssets = AtomicInteger(0)
            val fetchStartNs = System.nanoTime()

            updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, "0/$totalAssets", 0L, 100L, 0L, null, force = true)

            val galleryConcurrency = settings.maxConcurrentDownloads.coerceIn(1, 8)
            val fetchSemaphore = Semaphore(galleryConcurrency)
            val orderedSlides = arrayOfNulls<SlideshowAssetInput>(payload.photos.size)
            val fetchFailure = java.util.concurrent.atomic.AtomicReference<SlideshowFetchFailure?>(null)

            coroutineScope {
                payload.photos.mapIndexed { idx, spec ->
                    async(Dispatchers.IO) {
                        fetchSemaphore.withPermit {
                            if (handle.isCancelled || fetchFailure.get() != null) return@withPermit

                            val photoFile = File(workDir, "p_${idx.toString().padStart(4, '0')}.${spec.ext}")
                            val platformKey = spec.platform.ifBlank { task.platform }
                            val itemKey = spec.itemId.ifBlank { task.itemId }
                            val photoCacheKey = VerifiedAssetCache.buildAssetKey(platformKey, itemKey, spec.index, "photo", spec.variantId)

                            var resolvedStill: File? = null
                            // 1a. Staging manifest reuse (retry of same task)
                            val stagedEntry = photoEntries[idx]
                            val stagedFile = stagedEntry?.let { File(workDir, it.fileName) }
                            if (stagedEntry != null &&
                                stagedFile != null &&
                                stagedEntry.sourceUrl in spec.urls &&
                                stagedFile.exists() &&
                                stagedFile.length() == stagedEntry.sizeBytes &&
                                sha256Hex(stagedFile) == stagedEntry.sha256 &&
                                ImageHeaderParser.parseImageFile(stagedFile).isIntegrityValid
                            ) {
                                resolvedStill = stagedFile
                                reusedPhotoCount.incrementAndGet()
                                cacheHitCount.incrementAndGet()
                                fetchedBytes.addAndGet(stagedFile.length())
                                if (stagedEntry.usedFallbackUrl) fallbackCount.incrementAndGet()
                            }

                            // 1b. Shared VerifiedAssetCache hit (zero network transfer!)
                            if (resolvedStill == null) {
                                val cached = verifiedAssetCache.lookup(photoCacheKey)
                                if (cached != null && verifiedAssetCache.copyToDestination(cached, photoFile)) {
                                    if (ImageHeaderParser.parseImageFile(photoFile).isIntegrityValid) {
                                        resolvedStill = photoFile
                                        reusedPhotoCount.incrementAndGet()
                                        cacheHitCount.incrementAndGet()
                                        fetchedBytes.addAndGet(photoFile.length())
                                        photoEntries[idx] = StagingAssetEntry(
                                            fileName = photoFile.name,
                                            sourceUrl = spec.urls.firstOrNull().orEmpty(),
                                            sizeBytes = photoFile.length(),
                                            sha256 = cached.metadata.sha256,
                                            width = cached.metadata.width,
                                            height = cached.metadata.height
                                        )
                                    } else {
                                        verifiedAssetCache.evictKey(photoCacheKey)
                                    }
                                }
                            }

                            // 1c. Network fetch with mirror-first failover + verify + cache admission
                            if (resolvedStill == null) {
                                val res = downloadEngine.downloadImageAsset(
                                    urls = spec.urls,
                                    headers = spec.headers,
                                    destinationFile = photoFile,
                                    tempDir = workDir,
                                    control = handle,
                                    verifyIntegrity = true
                                )
                                when (res) {
                                    is ImageDownloadResult.Completed -> {
                                        resolvedStill = res.outputFile
                                        fetchRequests.addAndGet(res.telemetry.requestCount)
                                        fetchRetries.addAndGet(res.telemetry.retryCount)
                                        fetchedBytes.addAndGet(res.fileSizeBytes)
                                        val sha = sha256Hex(res.outputFile)
                                        val usedFallback = spec.isUnresizedOriginal && res.usedUrl != spec.urls.firstOrNull() &&
                                            (res.verifiedImage.width != null && spec.declaredWidth != null && res.verifiedImage.width!! < spec.declaredWidth)
                                        if (usedFallback) fallbackCount.incrementAndGet()
                                        verifiedAssetCache.putVerified(
                                            assetKey = photoCacheKey,
                                            verifiedSourceFile = res.outputFile,
                                            kind = "photo",
                                            extension = spec.ext,
                                            sha256 = sha,
                                            etag = res.etag,
                                            lastModified = res.lastModified,
                                            width = res.verifiedImage.width,
                                            height = res.verifiedImage.height,
                                            format = res.verifiedImage.format
                                        )
                                        photoEntries[idx] = StagingAssetEntry(
                                            fileName = res.outputFile.name,
                                            sourceUrl = res.usedUrl,
                                            sizeBytes = res.fileSizeBytes,
                                            sha256 = sha,
                                            width = res.verifiedImage.width,
                                            height = res.verifiedImage.height,
                                            usedFallbackUrl = usedFallback
                                        )
                                    }
                                    is ImageDownloadResult.Cancelled -> {
                                        preserveStagingOnExit = false
                                        return@withPermit
                                    }
                                    is ImageDownloadResult.Paused -> {
                                        fetchFailure.compareAndSet(null, SlideshowFetchFailure("PAUSED", "", ""))
                                        return@withPermit
                                    }
                                    is ImageDownloadResult.InsufficientStorage -> {
                                        val msg = locStr(R.string.error_insufficient_storage, res.requiredBytes / (1024 * 1024), res.availableBytes / (1024 * 1024))
                                        fetchFailure.compareAndSet(null, SlideshowFetchFailure("STORAGE_CHECK", msg, "$msg (photo ${idx + 1}/${payload.photos.size})"))
                                        return@withPermit
                                    }
                                    is ImageDownloadResult.Failed -> {
                                        val msg = locStr(R.string.slideshow_error_fetch_photo, idx + 1, res.reason)
                                        fetchFailure.compareAndSet(
                                            null,
                                            SlideshowFetchFailure(
                                                stage = "ASSET_DOWNLOAD",
                                                message = msg,
                                                detail = "photoIndex=${idx + 1}/${payload.photos.size}, reason=${res.reason}",
                                                httpStatus = res.httpStatus,
                                                isRecoverable = res.isRecoverable,
                                                isUrlExpired = res.isUrlExpired,
                                                retryAfterSec = res.retryAfterSec
                                            )
                                        )
                                        return@withPermit
                                    }
                                }
                            }

                            val donePhoto = completedAssets.incrementAndGet()
                            val elapsedSec = ((System.nanoTime() - fetchStartNs).coerceAtLeast(1L)) / 1_000_000_000.0
                            val aggSpeed = (fetchedBytes.get().toDouble() / elapsedSec).toLong()
                            val dlPct = ((donePhoto.toDouble() / totalAssets.coerceAtLeast(1)) * 35.0).roundToInt().toLong().coerceIn(0L, 35L)
                            updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, "$donePhoto/$totalAssets", dlPct, 100L, aggSpeed, null)

                            // Optional: Acquire Live Photo motion MP4 when motion playback is enabled
                            var resolvedMotionFile: File? = null
                            if (wantMotionClips && spec.motionVideoUrls.isNotEmpty() && !handle.isCancelled && fetchFailure.get() == null) {
                                val motionFile = File(workDir, "m_${idx.toString().padStart(4, '0')}.mp4")
                                val motionCacheKey = VerifiedAssetCache.buildAssetKey(platformKey, itemKey, spec.index, "motion_video", spec.motionVariantId)
                                val stagedMotion = motionEntries[idx]
                                val stagedMotionFile = stagedMotion?.let { File(workDir, it.fileName) }
                                if (stagedMotion != null &&
                                    stagedMotionFile != null &&
                                    stagedMotionFile.exists() &&
                                    stagedMotionFile.length() == stagedMotion.sizeBytes &&
                                    sha256Hex(stagedMotionFile) == stagedMotion.sha256
                                ) {
                                    resolvedMotionFile = stagedMotionFile
                                    cacheHitCount.incrementAndGet()
                                } else {
                                    val cachedMotion = verifiedAssetCache.lookup(motionCacheKey)
                                    if (cachedMotion != null && verifiedAssetCache.copyToDestination(cachedMotion, motionFile)) {
                                        resolvedMotionFile = motionFile
                                        cacheHitCount.incrementAndGet()
                                    } else {
                                        val mRes = downloadEngine.downloadMotionVideoAsset(
                                            urls = spec.motionVideoUrls,
                                            headers = spec.motionHeaders.ifEmpty { spec.headers },
                                            destinationFile = motionFile,
                                            tempDir = workDir,
                                            control = handle,
                                            verifyIntegrity = true
                                        )
                                        when (mRes) {
                                            is DownloadResult.Completed -> {
                                                resolvedMotionFile = mRes.outputFile
                                                fetchRequests.addAndGet(mRes.telemetry.requestCount)
                                                fetchRetries.addAndGet(mRes.telemetry.retryCount)
                                                fetchedBytes.addAndGet(mRes.fileSizeBytes)
                                                val mSha = sha256Hex(mRes.outputFile)
                                                verifiedAssetCache.putVerified(
                                                    assetKey = motionCacheKey,
                                                    verifiedSourceFile = mRes.outputFile,
                                                    kind = "motion_video",
                                                    extension = "mp4",
                                                    sha256 = mSha,
                                                    etag = mRes.etag,
                                                    lastModified = mRes.lastModified,
                                                    width = mRes.verifiedMetadata.width,
                                                    height = mRes.verifiedMetadata.height,
                                                    format = "mp4",
                                                    durationMs = mRes.verifiedMetadata.durationMs
                                                )
                                                motionEntries[idx] = StagingAssetEntry(
                                                    fileName = mRes.outputFile.name,
                                                    sourceUrl = mRes.usedUrl,
                                                    sizeBytes = mRes.fileSizeBytes,
                                                    sha256 = mSha
                                                )
                                            }
                                            is DownloadResult.Paused -> {
                                                fetchFailure.compareAndSet(null, SlideshowFetchFailure("PAUSED", "", ""))
                                                return@withPermit
                                            }
                                            is DownloadResult.Cancelled -> {
                                                preserveStagingOnExit = false
                                                return@withPermit
                                            }
                                            is DownloadResult.Failed -> {
                                                if (mRes.isRecoverable) {
                                                    val msg = locStr(R.string.motion_video_download_failed, mRes.reason)
                                                    fetchFailure.compareAndSet(
                                                        null,
                                                        SlideshowFetchFailure(
                                                            stage = "ASSET_DOWNLOAD",
                                                            message = msg,
                                                            detail = "motionIndex=${idx + 1}/${payload.photos.size}, reason=${mRes.reason}",
                                                            httpStatus = mRes.httpStatus,
                                                            isRecoverable = true,
                                                            isUrlExpired = mRes.isUrlExpired,
                                                            retryAfterSec = mRes.retryAfterSec
                                                        )
                                                    )
                                                    return@withPermit
                                                }
                                            }
                                            else -> Unit
                                        }
                                    }
                                }
                                val doneM = completedAssets.incrementAndGet()
                                val pctM = ((doneM.toDouble() / totalAssets.coerceAtLeast(1)) * 35.0).roundToInt().toLong().coerceIn(0L, 35L)
                                updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, "$doneM/$totalAssets", pctM, 100L, aggSpeed, null)
                            }

                            orderedSlides[idx] = SlideshowAssetInput(
                                stillFile = resolvedStill!!,
                                motionVideoFile = resolvedMotionFile,
                                motionType = runCatching { MotionAssetType.valueOf(spec.motionType) }.getOrDefault(MotionAssetType.STATIC_IMAGE),
                                sourceIndex = spec.index
                            )
                        }
                    }
                }.awaitAll()
            }

            // Persist updated staging manifest atomically after parallel fetch
            manifest = manifest.copy(
                optionsSignature = optionsSig,
                photos = photoEntries.toMap(),
                motionVideos = motionEntries.toMap(),
                audio = audioEntry,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            saveStagingManifest(manifestFile, manifest)

            if (handle.isCancelled) {
                preserveStagingOnExit = false
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                return
            }
            fetchFailure.get()?.let { f ->
                if (f.stage == "PAUSED") {
                    if (task.taskId !in systemDeferringTaskIds) {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.PAUSED.name, null, null, null, System.currentTimeMillis())
                    }
                } else {
                    handleFailureOrScheduleRecovery(
                        task = task,
                        settings = settings,
                        stage = f.stage,
                        localizedFailureMsg = f.message,
                        rawDetail = "${f.detail}, reused=${reusedPhotoCount.get()}/${payload.photos.size}, cacheHits=${cacheHitCount.get()}",
                        httpStatus = f.httpStatus,
                        isRecoverable = f.isRecoverable,
                        isUrlExpired = false, // Multi-asset slideshow payload uses preserved staging on auto-retry
                        retryAfterSec = f.retryAfterSec,
                        observedValidator = null,
                        recoverableVideoPath = null,
                        recoverableAudioPath = null,
                        stagingDirPath = workDir.absolutePath
                    )
                }
                return
            }

            val slideInputs = orderedSlides.filterNotNull()
            if (slideInputs.size != payload.photos.size) {
                val msg = locStr(R.string.slideshow_error_invalid_payload)
                taskDao.updateFailureWithDiagnostics(
                    task.taskId, DownloadStatus.FAILED.name, msg, "ASSET_DOWNLOAD",
                    buildSimpleDiagnosticReport(task, "ASSET_DOWNLOAD", "Incomplete slide assembly ${slideInputs.size}/${payload.photos.size}"),
                    null, null, workDir.absolutePath, System.currentTimeMillis()
                )
                return
            }

            var audioFile: File? = null
            var audioFallbackNote: String? = null
            if (hasAudioAsset) {
                val audioCacheKey = VerifiedAssetCache.buildAssetKey(task.platform, task.itemId, 0, "audio", "bgm")
                val cachedAudioFile = audioEntry?.let { File(workDir, it.fileName) }
                val canReuseAudio = audioEntry != null &&
                    cachedAudioFile != null &&
                    audioEntry!!.sourceUrl in payload.audioUrls &&
                    cachedAudioFile.exists() &&
                    cachedAudioFile.length() == audioEntry!!.sizeBytes &&
                    sha256Hex(cachedAudioFile) == audioEntry!!.sha256

                if (canReuseAudio) {
                    audioFile = cachedAudioFile
                    cacheHitCount.incrementAndGet()
                } else {
                    val destAudio = File(workDir, "bgm.${payload.audioExt}")
                    val cachedSharedAudio = verifiedAssetCache.lookup(audioCacheKey)
                    if (cachedSharedAudio != null && verifiedAssetCache.copyToDestination(cachedSharedAudio, destAudio)) {
                        audioFile = destAudio
                        cacheHitCount.incrementAndGet()
                    } else {
                        val aRes = downloadEngine.downloadAudioAsset(
                            urls = payload.audioUrls,
                            headers = payload.audioHeaders,
                            destinationFile = destAudio,
                            tempDir = workDir,
                            control = handle,
                            verifyIntegrity = true
                        )
                        when (aRes) {
                            is DownloadResult.Completed -> {
                                audioFile = aRes.outputFile
                                fetchRequests.addAndGet(aRes.telemetry.requestCount)
                                fetchRetries.addAndGet(aRes.telemetry.retryCount)
                                fetchedBytes.addAndGet(aRes.fileSizeBytes)
                                val aSha = sha256Hex(aRes.outputFile)
                                verifiedAssetCache.putVerified(
                                    assetKey = audioCacheKey,
                                    verifiedSourceFile = aRes.outputFile,
                                    kind = "audio",
                                    extension = payload.audioExt,
                                    sha256 = aSha,
                                    etag = aRes.etag,
                                    lastModified = aRes.lastModified,
                                    format = payload.audioExt,
                                    durationMs = aRes.verifiedMetadata.durationMs
                                )
                                audioEntry = StagingAssetEntry(
                                    fileName = aRes.outputFile.name,
                                    sourceUrl = payload.audioUrls.first(),
                                    sizeBytes = aRes.fileSizeBytes,
                                    sha256 = aSha
                                )
                                manifest = manifest.copy(audio = audioEntry, updatedAtEpochMs = System.currentTimeMillis())
                                saveStagingManifest(manifestFile, manifest)
                            }
                            is DownloadResult.Paused -> {
                                if (task.taskId !in systemDeferringTaskIds) {
                                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.PAUSED.name, null, null, null, System.currentTimeMillis())
                                }
                                return
                            }
                            is DownloadResult.Cancelled -> {
                                preserveStagingOnExit = false
                                taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                                return
                            }
                            else -> {
                                audioFallbackNote = locStr(R.string.slideshow_notice_audio_unavailable)
                            }
                        }
                    }
                }
                updateThrottledProgress(task.taskId, DownloadStatus.DOWNLOADING.name, "$totalAssets/$totalAssets", 35L, 100L, 0L, null, force = true)
            }
            val fetchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - fetchStartNs)

            // Phase 2 (35..92%): Native MediaCodec + Surface (1:1 / GPU Catmull-Rom Bicubic / Live Photo OES / GIF) encoding
            val composeStartNs = System.nanoTime()
            updateThrottledProgress(task.taskId, DownloadStatus.COMPOSING.name, "0%", 35L, 100L, 0L, null, force = true)
            val composeResult = slideshowComposer.composeAssets(
                assets = slideInputs,
                audioFile = audioFile,
                outputFile = stagingOut,
                options = payload.options,
                control = handle,
                onProgress = { pct ->
                    val scaled = (35 + (pct * 0.57)).roundToInt().toLong().coerceIn(35L, 92L)
                    updateThrottledProgress(task.taskId, DownloadStatus.COMPOSING.name, "$pct%", scaled, 100L, 0L, null)
                }
            )
            val composeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - composeStartNs)

            val now = System.currentTimeMillis()
            when (composeResult) {
                is SlideshowComposeResult.Cancelled -> {
                    preserveStagingOnExit = false
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
                }
                is SlideshowComposeResult.EncoderUnsupported -> {
                    val msg = locStr(R.string.slideshow_error_encoder_unsupported)
                    taskDao.updateFailureWithDiagnostics(
                        task.taskId, DownloadStatus.FAILED.name, msg, composeResult.stage,
                        composeResult.diagnosticReport, null, null, workDir.absolutePath, now
                    )
                }
                is SlideshowComposeResult.CanvasUnsupported -> {
                    val reqW = composeResult.blockInfo.requestedCanvasWidth
                    val reqH = composeResult.blockInfo.requestedCanvasHeight
                    val topCand = composeResult.blockInfo.candidates.firstOrNull()
                    val candHint = if (topCand != null) {
                        "${topCand.canvasWidth}x${topCand.canvasHeight} (${(topCand.minPixelRetentionRatio * 100.0).roundToInt()}%)"
                    } else {
                        "-"
                    }
                    val msg = locStr(R.string.slideshow_error_canvas_unsupported, "${reqW}x${reqH}", candHint)
                    val fullDiag = buildString {
                        appendLine(composeResult.diagnosticReport)
                        appendLine("stagingReusedPhotos=${reusedPhotoCount.get()}/${payload.photos.size} cacheHits=${cacheHitCount.get()}")
                        appendLine("stagingPreserved=true")
                    }
                    taskDao.updateFailureWithDiagnostics(
                        task.taskId, DownloadStatus.FAILED.name, msg, "CANVAS_UNSUPPORTED",
                        DiagnosticsSanitizer.sanitize(fullDiag), null, null, workDir.absolutePath, now
                    )
                }
                is SlideshowComposeResult.Failed -> {
                    val snap = BackgroundHealthDiagnostics.collectSnapshot(context)
                    val fullDiag = buildString {
                        appendLine(composeResult.diagnosticReport)
                        appendLine("stagingReusedPhotos=${reusedPhotoCount.get()}/${payload.photos.size} cacheHits=${cacheHitCount.get()}")
                        appendLine("stagingPreserved=true")
                    }
                    if (task.taskId in systemDeferringTaskIds) {
                        // System timeout/job stop already transitioned state to WAITING_FOR_SYSTEM; preserve staging!
                        return
                    }
                    val isBackgroundCodecRestricted = (!snap.screenInteractive || snap.deviceIdleDoze || snap.isBackgroundRestricted || snap.powerSaveMode) &&
                        task.autoRetryCount < MAX_AUTO_RECOVERY_ATTEMPTS
                    if (isBackgroundCodecRestricted) {
                        deferTaskForRecovery(
                            task = task,
                            settings = settings,
                            targetStatus = DownloadStatus.WAITING_FOR_SYSTEM,
                            waitReason = WAIT_REASON_BACKGROUND_CODEC,
                            displayMessage = locStr(R.string.download_wait_background_codec),
                            stage = composeResult.stage,
                            rawDetail = fullDiag,
                            httpStatus = null,
                            retryAfterSec = 30L,
                            observedValidator = null,
                            incrementRetry = true
                        )
                    } else {
                        val msg = locStr(R.string.slideshow_error_failed, composeResult.reason)
                        val enriched = buildEnrichedDiagnosticReport(task, composeResult.stage, fullDiag, snap)
                        taskDao.updateFailureWithDiagnostics(
                            task.taskId, DownloadStatus.FAILED.name, msg, composeResult.stage,
                            enriched, null, null, workDir.absolutePath, now
                        )
                    }
                }
                is SlideshowComposeResult.Success -> {
                    // Phase 3 (93..99%): Strict post-encode container, duration & track integrity verification
                    val verifyStartNs = System.nanoTime()
                    updateThrottledProgress(task.taskId, DownloadStatus.VERIFYING.name, null, 95L, 100L, 0L, null, force = true)
                    val verified = mediaInspector.inspectLocalFile(composeResult.outputFile)
                    val verifyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - verifyStartNs)
                    if (!verified.isIntegrityValid) {
                        val msg = locStr(R.string.error_integrity_failed)
                        val diag = buildString {
                            appendLine(composeResult.diagnosticReport)
                            appendLine("verifyFailed=isIntegrityValid=false, verified=$verified")
                        }
                        taskDao.updateFailureWithDiagnostics(
                            task.taskId, DownloadStatus.FAILED.name, msg, "VERIFY",
                            DiagnosticsSanitizer.sanitize(diag), composeResult.outputFile.absolutePath,
                            null, workDir.absolutePath, System.currentTimeMillis()
                        )
                        return
                    }

                    // Authoritative post-mux measured duration & dimensions -> generate final filename BEFORE export!
                    val actualDurationMs = verified.durationMs ?: composeResult.plan.totalDurationMs
                    val actualWidth = verified.width ?: composeResult.plan.canvasWidth
                    val actualHeight = verified.height ?: composeResult.plan.canvasHeight
                    val actualDisplaySec = DurationRounding.msToDisplaySeconds(actualDurationMs)
                    val finalDesiredName = FilenameFormatter.formatSlideshowFilenameFromActual(
                        platformName = task.platform,
                        authorName = task.authorName,
                        title = task.title,
                        itemId = task.itemId,
                        photoCount = payload.photos.size,
                        actualDurationMs = actualDurationMs,
                        canvasWidth = actualWidth,
                        canvasHeight = actualHeight
                    )

                    updateThrottledProgress(task.taskId, DownloadStatus.SAVING.name, null, 98L, 100L, 0L, null, force = true)
                    val saveStartNs = System.nanoTime()
                    val exported = storageExporter.exportVideo(composeResult.outputFile, finalDesiredName, settings)
                    val saveMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - saveStartNs)
                    val finalSize = composeResult.outputFile.length()
                    composeResult.outputFile.delete()
                    preserveStagingOnExit = false

                    val totalWallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wallStartNs).coerceAtLeast(1L)
                    val telemetry = TransferTelemetrySummary(
                        totalWallMs = totalWallMs,
                        networkTransferMs = fetchMs,
                        verifyMs = verifyMs,
                        packageOrComposeMs = composeMs,
                        saveExportMs = saveMs,
                        bytesTransferred = fetchedBytes.get(),
                        effectiveThroughputBytesPerSec = if (fetchMs > 0L) (fetchedBytes.get() * 1000L) / fetchMs else 0L,
                        requestCount = fetchRequests.get(),
                        retryCount = fetchRetries.get(),
                        cacheHitCount = cacheHitCount.get(),
                        stages = listOf(
                            TransferStageTiming("FETCH_CONC_$galleryConcurrency", fetchMs, fetchedBytes.get()),
                            TransferStageTiming("COMPOSING", composeMs, finalSize),
                            TransferStageTiming("VERIFYING", verifyMs, finalSize),
                            TransferStageTiming("SAVING", saveMs, finalSize)
                        )
                    )

                    val notes = buildList {
                        if (composeResult.plan.usedApprovedDownscaleFallback) {
                            add(
                                locStr(
                                    R.string.slideshow_notice_approved_downscale,
                                    "${composeResult.plan.requestedCanvasWidth}x${composeResult.plan.requestedCanvasHeight}",
                                    "${actualWidth}x${actualHeight}"
                                )
                            )
                        }
                        if (fallbackCount.get() > 0) add(locStr(R.string.slideshow_notice_photo_fallback, fallbackCount.get()))
                        if (composeResult.audioTranscoded) add(locStr(R.string.slideshow_notice_audio_transcoded))
                        audioFallbackNote?.let { add(it) }
                    }.joinToString(" · ").takeIf { it.isNotBlank() }

                    val successDiag = DiagnosticsSanitizer.sanitize(
                        buildString {
                            appendLine(composeResult.diagnosticReport)
                            appendLine("stagingReusedPhotos=${reusedPhotoCount.get()}/${payload.photos.size} cacheHits=${cacheHitCount.get()} fetchConcurrency=$galleryConcurrency")
                            appendLine("exportedFileName=${exported.finalFileName}")
                            appendLine(
                                "verifiedOutput=${actualWidth}x${actualHeight} fps=${verified.fps} " +
                                    "v=${verified.videoCodec} a=${verified.audioCodec} br=${verified.totalBitrateBps} " +
                                    "size=$finalSize durationMs=$actualDurationMs displaySec=${actualDisplaySec}s " +
                                    "videoTrackDurMs=${verified.videoTrackDurationMs} audioTrackDurMs=${verified.audioTrackDurationMs} " +
                                    "emittedFrames=${composeResult.emittedVideoFrames} muxedVideoSamples=${composeResult.muxedVideoSamples} " +
                                    "lastVideoPtsUs=${composeResult.lastVideoPtsUs} lastAudioPtsUs=${composeResult.lastAudioPtsUs} " +
                                    "maxTilesPerPhoto=${composeResult.maxTilesPerPhoto} " +
                                    "motionSegments=${composeResult.renderedMotionSegments} motionFrames=${composeResult.renderedMotionFrames} " +
                                    "bicubicUpscaling=${composeResult.usedBicubicUpscaling}"
                            )
                            appendLine(telemetry.toSanitizedDiagnosticBlock())
                        }
                    )

                    val history = HistoryEntity(
                        id = task.taskId,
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
                        fileSizeBytes = finalSize,
                        durationMs = actualDurationMs,
                        width = actualWidth,
                        height = actualHeight,
                        fps = verified.fps ?: composeResult.plan.fps.toDouble(),
                        videoCodec = verified.videoCodec.name,
                        audioCodec = verified.audioCodec.name,
                        videoBitrateBps = verified.videoBitrateBps,
                        audioBitrateBps = verified.audioBitrateBps,
                        totalBitrateBps = verified.totalBitrateBps,
                        dynamicRange = verified.dynamicRange.name,
                        container = "mp4",
                        watermarkStatus = WatermarkStatus.NO_WATERMARK.name,
                        metadataVerified = verified.isIntegrityValid,
                        completedAtEpochMs = System.currentTimeMillis(),
                        mediaType = MEDIA_TYPE_SYNTH_VIDEO,
                        mimeType = "video/mp4",
                        isLocallySynthesized = true,
                        description = task.description,
                        diagnosticReport = successDiag
                    )
                    historyDao.insert(history)
                    taskDao.upsert(
                        task.copy(
                            status = DownloadStatus.COMPLETED.name,
                            targetFileName = exported.finalFileName,
                            downloadedBytes = finalSize,
                            totalBytes = finalSize,
                            speedBytesPerSec = 0L,
                            etaSeconds = 0L,
                            outputUriOrPath = exported.contentUri ?: exported.filePath,
                            errorMessage = null,
                            errorStage = null,
                            diagnosticReport = successDiag,
                            telemetrySummary = telemetry.toSanitizedDiagnosticBlock(),
                            progressStage = null,
                            stagingDirPath = null,
                            verifiedWidth = actualWidth,
                            verifiedHeight = actualHeight,
                            verifiedFps = verified.fps ?: composeResult.plan.fps.toDouble(),
                            verifiedVideoCodec = verified.videoCodec.name,
                            verifiedAudioCodec = verified.audioCodec.name,
                            verifiedBitrateBps = verified.videoBitrateBps ?: verified.totalBitrateBps,
                            verifiedDurationMs = actualDurationMs,
                            fallbackNotice = notes,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
            }
        } catch (e: Exception) {
            val msg = locStr(R.string.slideshow_error_failed, "${e::class.simpleName}: ${e.message ?: "IO"}")
            taskDao.updateFailureWithDiagnostics(
                task.taskId, DownloadStatus.FAILED.name, msg, "UNEXPECTED",
                buildSimpleDiagnosticReport(task, "UNEXPECTED", e.stackTraceToString()),
                null, null, workDir.absolutePath, System.currentTimeMillis()
            )
        } finally {
            if (!preserveStagingOnExit) {
                workDir.deleteRecursively()
            }
        }
    }

    private suspend fun executeVideoTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val taskId = task.taskId
        // Guard against legacy Beta.4 misclassified photo-note video records!
        if (isLegacyMisclassifiedPhotoNoteVideo(task)) {
            val msg = locStr(R.string.error_legacy_misclassified_photo_note)
            taskDao.updateFailureWithDiagnostics(
                taskId = taskId,
                status = DownloadStatus.FAILED.name,
                errorMessage = msg,
                errorStage = "LEGACY_MISCLASSIFIED_VIDEO",
                diagnosticReport = buildSimpleDiagnosticReport(task, "LEGACY_MISCLASSIFIED_VIDEO", msg),
                recVideo = null,
                recAudio = null,
                stagingDirPath = null,
                updatedAt = System.currentTimeMillis()
            )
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
                val status = phaseToStatusName(progress.phase)
                val segHint = if (progress.activeSegments > 1 && progress.phase == DownloadPhase.DOWNLOADING) {
                    "${progress.activeSegments}seg"
                } else null
                updateThrottledProgress(
                    taskId = taskId,
                    status = status,
                    stageLabel = segHint,
                    downloadedBytes = progress.downloadedBytes,
                    totalBytes = progress.totalBytes,
                    speed = progress.speedBytesPerSec,
                    eta = progress.etaSeconds
                )
            }
        )

        val now = System.currentTimeMillis()
        when (result) {
            is DownloadResult.Completed -> {
                try {
                    updateThrottledProgress(taskId, DownloadStatus.SAVING.name, null, result.fileSizeBytes, result.fileSizeBytes, 0L, 0L, force = true)
                    val saveStartNs = System.nanoTime()
                    val exported = storageExporter.exportVideo(result.outputFile, task.targetFileName, settings)
                    val saveMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - saveStartNs)
                    result.outputFile.delete()
                    val meta = result.verifiedMetadata
                    val finalTelemetry = result.telemetry.copy(saveExportMs = saveMs).toSanitizedDiagnosticBlock()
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
                        completedAtEpochMs = now,
                        mediaType = MEDIA_TYPE_VIDEO,
                        mimeType = ImageHeaderParser.mimeForExtension(exported.finalFileName.substringAfterLast('.', "mp4")),
                        isLocallySynthesized = false,
                        description = task.description,
                        diagnosticReport = finalTelemetry,
                        pairId = task.pairId,
                        motionType = task.motionType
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
                            errorStage = null,
                            progressStage = null,
                            telemetrySummary = finalTelemetry,
                            diagnosticReport = finalTelemetry,
                            verifiedWidth = meta.width,
                            verifiedHeight = meta.height,
                            verifiedFps = meta.fps,
                            verifiedVideoCodec = meta.videoCodec.name,
                            verifiedAudioCodec = meta.audioCodec.name,
                            verifiedBitrateBps = meta.videoBitrateBps ?: meta.totalBitrateBps,
                            verifiedDurationMs = meta.durationMs,
                            updatedAtEpochMs = now
                        )
                    )
                } catch (e: Exception) {
                    val msg = locStr(R.string.error_export_failed, e.message ?: "IO")
                    taskDao.updateFailureWithDiagnostics(
                        taskId = taskId,
                        status = DownloadStatus.FAILED.name,
                        errorMessage = msg,
                        errorStage = "EXPORT",
                        diagnosticReport = buildSimpleDiagnosticReport(task, "EXPORT", e.stackTraceToString()),
                        recVideo = result.outputFile.absolutePath,
                        recAudio = null,
                        stagingDirPath = null,
                        updatedAt = now
                    )
                }
            }
            is DownloadResult.QualityMismatchDetected -> {
                val msg = locStr(R.string.error_quality_mismatch, result.expectedResolution, result.actualResolution)
                taskDao.updateFailureWithDiagnostics(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = msg,
                    errorStage = "QUALITY_VERIFY",
                    diagnosticReport = buildSimpleDiagnosticReport(task, "QUALITY_VERIFY", msg),
                    recVideo = result.outputFile.absolutePath,
                    recAudio = null,
                    stagingDirPath = null,
                    updatedAt = now
                )
            }
            is DownloadResult.Paused -> {
                if (task.taskId !in systemDeferringTaskIds) {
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
            }
            is DownloadResult.Cancelled -> {
                taskDao.updateStatusAndError(taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
            }
            is DownloadResult.InsufficientStorage -> {
                val needMb = result.requiredBytes / (1024 * 1024)
                val availMb = result.availableBytes / (1024 * 1024)
                val msg = locStr(R.string.error_insufficient_storage, needMb, availMb)
                taskDao.updateFailureWithDiagnostics(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = msg,
                    errorStage = "STORAGE_CHECK",
                    diagnosticReport = buildSimpleDiagnosticReport(task, "STORAGE_CHECK", msg),
                    recVideo = null,
                    recAudio = null,
                    stagingDirPath = null,
                    updatedAt = now
                )
            }
            is DownloadResult.MuxFailedRecoverable -> {
                val msg = locStr(R.string.error_mux_failed, result.reason)
                taskDao.updateFailureWithDiagnostics(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = msg,
                    errorStage = "MUX",
                    diagnosticReport = buildSimpleDiagnosticReport(task, "MUX", result.reason),
                    recVideo = result.videoTempFile.absolutePath,
                    recAudio = result.audioTempFile.absolutePath,
                    stagingDirPath = null,
                    updatedAt = now
                )
            }
            is DownloadResult.Failed -> {
                val isIntegrity = result.reason.startsWith("Media integrity verification failed")
                val stage = if (isIntegrity) "VERIFY" else "DOWNLOAD"
                val localizedReason = if (isIntegrity) locStr(R.string.error_integrity_failed) else result.reason
                val refreshed = handleFailureOrScheduleRecovery(
                    task = task,
                    settings = settings,
                    stage = stage,
                    localizedFailureMsg = localizedReason,
                    rawDetail = result.reason + "\n" + result.telemetry.toSanitizedDiagnosticBlock(),
                    httpStatus = result.httpStatus,
                    isRecoverable = !isIntegrity && result.isRecoverable,
                    isUrlExpired = !isIntegrity && result.isUrlExpired,
                    retryAfterSec = result.retryAfterSec,
                    observedValidator = result.observedValidator,
                    recoverableVideoPath = result.recoverableTempFile?.absolutePath,
                    recoverableAudioPath = null,
                    stagingDirPath = null
                )
                if (refreshed) {
                    taskDao.getById(task.taskId)?.let { executeVideoTask(it, settings, handle) }
                }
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

    /**
     * Safely deletes 1..N history records.
     * - Default (`alsoDeleteFiles = false`) deletes ONLY DB records.
     * - When `alsoDeleteFiles = true`, checks whether ANY remaining history record shares the same
     *   `contentUri` or `filePath` so shared media files are NEVER accidentally deleted.
     */
    suspend fun deleteHistoryItems(ids: List<String>, alsoDeleteFiles: Boolean): HistoryDeleteReport = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext HistoryDeleteReport(0, 0, 0, 0)
        val entities = historyDao.getByIds(ids)
        if (entities.isEmpty()) return@withContext HistoryDeleteReport(0, 0, 0, 0)

        var deletedFiles = 0
        var skippedShared = 0
        var failedFiles = 0

        if (alsoDeleteFiles) {
            val idsToDeleteByUri = entities.mapNotNull { it.contentUri }.groupingBy { it }.eachCount()
            val idsToDeleteByPath = entities.mapNotNull { it.filePath }.groupingBy { it }.eachCount()
            val processedTargets = hashSetOf<String>()

            for (entity in entities) {
                val targetKey = entity.contentUri ?: entity.filePath ?: continue
                if (!processedTargets.add(targetKey)) continue

                val externalUriRefs = entity.contentUri?.let { uri ->
                    (historyDao.countByContentUri(uri) - (idsToDeleteByUri[uri] ?: 0)).coerceAtLeast(0)
                } ?: 0
                val externalPathRefs = entity.filePath?.let { path ->
                    (historyDao.countByFilePath(path) - (idsToDeleteByPath[path] ?: 0)).coerceAtLeast(0)
                } ?: 0

                if (externalUriRefs > 0 || externalPathRefs > 0) {
                    skippedShared++
                } else {
                    val ok = storageExporter.deleteExportedMedia(entity.contentUri, entity.filePath)
                    if (ok) deletedFiles++ else failedFiles++
                    entity.companionUri?.takeIf { it.isNotBlank() }?.let { compUri ->
                        val compRefs = historyDao.countByContentUri(compUri)
                        if (compRefs <= 0) {
                            storageExporter.deleteExportedMedia(compUri, null)
                        }
                    }
                }
            }
        }

        historyDao.deleteByIds(ids)
        HistoryDeleteReport(
            deletedRecords = entities.size,
            deletedFiles = deletedFiles,
            skippedSharedFiles = skippedShared,
            failedFileDeletes = failedFiles
        )
    }

    suspend fun deleteHistoryItem(historyId: String, alsoDeleteFile: Boolean): HistoryDeleteReport =
        deleteHistoryItems(listOf(historyId), alsoDeleteFile)

    suspend fun clearCompletedTasks() {
        taskDao.clearFinished()
    }

    private fun loadStagingManifest(file: File): SlideshowStagingManifest? {
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<SlideshowStagingManifest>(file.readText()) }.getOrNull()
    }

    private fun saveStagingManifest(file: File, manifest: SlideshowStagingManifest) {
        runCatching { file.writeText(json.encodeToString(manifest)) }
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun directorySizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { directorySizeBytes(it) } ?: 0L
    }

    private fun buildEnrichedDiagnosticReport(
        task: DownloadTaskEntity,
        stage: String,
        rawDetail: String,
        snap: BackgroundSystemSnapshot
    ): String {
        val raw = buildString {
            appendLine(buildSimpleDiagnosticReport(task, stage, rawDetail))
            appendLine("--- Background & Power Health Snapshot ---")
            appendLine(snap.toSanitizedDiagnosticLine())
            appendLine("autoRetryCount=${task.autoRetryCount} waitReason=${task.waitReason ?: "none"} lastHttpStatus=${task.lastHttpStatus ?: "none"}")
            val taskEv = BackgroundHealthDiagnostics.formatEventsBlock(task.backgroundEventsJson)
            if (taskEv.isNotBlank()) append(taskEv)
            val globalEv = formatGlobalEventsBlock()
            if (globalEv.isNotBlank()) append(globalEv)
        }
        return DiagnosticsSanitizer.sanitize(raw)
    }

    private fun buildSimpleDiagnosticReport(task: DownloadTaskEntity, stage: String, rawDetail: String): String {
        val raw = buildString {
            appendLine("=== YuaDL Task Diagnostic Report (Sanitized) ===")
            appendLine("appVersion=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
            appendLine("platform=${task.platform}")
            appendLine("itemId=${task.itemId}")
            appendLine("mediaType=${task.mediaType}")
            appendLine("deliveryType=${task.deliveryType}")
            appendLine("formatLabel=${task.formatLabel}")
            appendLine("canonicalUrl=${task.canonicalUrl}")
            appendLine("stage=$stage")
            appendLine("detail=$rawDetail")
        }
        return DiagnosticsSanitizer.sanitize(raw)
    }

    companion object {
        const val MEDIA_TYPE_VIDEO = "VIDEO"
        const val MEDIA_TYPE_IMAGE = "IMAGE"
        const val MEDIA_TYPE_AUDIO = "AUDIO"
        const val MEDIA_TYPE_SYNTH_VIDEO = "SYNTH_VIDEO"
        const val MEDIA_TYPE_MOTION_PHOTO = "MOTION_PHOTO"

        private val IN_FLIGHT_STATUS_NAMES = setOf(
            DownloadStatus.RESOLVING.name,
            DownloadStatus.PROBING.name,
            DownloadStatus.DOWNLOADING.name,
            DownloadStatus.RECOVERING.name,
            DownloadStatus.MUXING.name,
            DownloadStatus.PACKAGING.name,
            DownloadStatus.COMPOSING.name,
            DownloadStatus.VERIFYING.name,
            DownloadStatus.SAVING.name
        )

        private val ACTIVE_STATUS_NAMES = IN_FLIGHT_STATUS_NAMES + setOf(
            DownloadStatus.QUEUED.name,
            DownloadStatus.PAUSED.name,
            DownloadStatus.WAITING_FOR_NETWORK.name,
            DownloadStatus.WAITING_FOR_SYSTEM.name
        )

        const val MAX_AUTO_RECOVERY_ATTEMPTS = 5
        const val WAIT_REASON_NO_NETWORK = "NO_NETWORK"
        const val WAIT_REASON_WIFI_ONLY = "WIFI_ONLY"
        const val WAIT_REASON_DOZE_IDLE = "DOZE_IDLE"
        const val WAIT_REASON_SCREEN_OFF_POWER = "SCREEN_OFF_POWER"
        const val WAIT_REASON_TRANSIENT_NETWORK = "TRANSIENT_NETWORK"
        const val WAIT_REASON_FGS_TIMEOUT = "FGS_TIMEOUT"
        const val WAIT_REASON_BACKGROUND_CODEC = "BACKGROUND_CODEC"
        const val WAIT_REASON_URL_REFRESH = "URL_REFRESH"
        const val WAIT_REASON_USER_PAUSED = "USER_PAUSED"

        private const val DB_PROGRESS_THROTTLE_NS = 400_000_000L // 400ms SQLite write throttling
        private const val STAGING_TTL_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
        private const val MAX_STAGING_CACHE_BYTES = 1536L * 1024L * 1024L // 1.5 GB
        private val RESOLUTION_REGEX = Regex("""(\d{3,4})x(\d{3,4})""")

        /**
         * Identifies legacy Beta.4 failed Douyin VIDEO records that mistakenly pointed to a photo-note
         * audio URL (e.g. `tos-cn-ve-2774` / `/playwm/?video_id=http...` / `/note/`).
         * Prevents blind retry from downloading audio as a corrupt MP4!
         */
        fun isLegacyMisclassifiedPhotoNoteVideo(task: DownloadTaskEntity): Boolean {
            if (task.mediaType != MEDIA_TYPE_VIDEO) return false
            if (task.deliveryType == StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name) return false
            if (!task.platform.equals("DOUYIN", ignoreCase = true)) return false
            val urlLower = task.videoUrl.lowercase()
            if (urlLower.contains("tos-cn-ve-2774")) return true
            if (urlLower.contains("video_id=http")) return true
            if (task.canonicalUrl.contains("/note/", ignoreCase = true)) return true
            if (task.qualityTier.equals("Unknown", ignoreCase = true) &&
                (task.errorMessage?.contains("integrity", ignoreCase = true) == true ||
                    task.errorMessage?.contains("完整性", ignoreCase = true) == true ||
                    task.errorMessage?.contains("容器", ignoreCase = true) == true)
            ) {
                return true
            }
            return false
        }
    }
}
