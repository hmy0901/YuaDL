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
import com.hmy0901.yuadl.core.downloader.ImageDownloadResult
import com.hmy0901.yuadl.core.media.ImageHeaderParser
import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.DownloadStatus
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.media.AndroidSlideshowComposer
import com.hmy0901.yuadl.media.SlideshowComposeResult
import com.hmy0901.yuadl.media.StorageExporter
import com.hmy0901.yuadl.settings.AppSettings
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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

data class ActiveTransferSummary(
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val currentTitle: String = "",
    val progressPercent: Int = 0,
    val totalSpeedBytesPerSec: Long = 0L,
    val minEtaSeconds: Long? = null
)

@Serializable
internal data class SlideshowPhotoSpec(
    val index: Int,
    val urls: List<String>,
    val headers: Map<String, String> = emptyMap(),
    val ext: String = "jpg"
)

@Serializable
internal data class SlideshowTaskPayload(
    val photos: List<SlideshowPhotoSpec>,
    val audioUrls: List<String> = emptyList(),
    val audioHeaders: Map<String, String> = emptyMap(),
    val audioExt: String = "m4a",
    val options: SlideshowComposeOptions = SlideshowComposeOptions()
)

class DownloadOrchestrator(
    private val context: Context,
    private val taskDao: DownloadTaskDao,
    private val historyDao: HistoryDao,
    private val settingsRepository: SettingsRepository,
    private val downloadEngine: DownloadEngine,
    private val storageExporter: StorageExporter,
    private val mediaInspector: MediaInspector,
    private val slideshowComposer: AndroidSlideshowComposer = AndroidSlideshowComposer()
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
                val active = list.filter {
                    it.status == DownloadStatus.DOWNLOADING.name ||
                        it.status == DownloadStatus.MUXING.name ||
                        it.status == DownloadStatus.COMPOSING.name ||
                        it.status == DownloadStatus.VERIFYING.name
                }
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
            mimeType = ImageHeaderParser.mimeForExtension(fileName.substringAfterLast('.', "mp4"))
        )

        taskDao.upsert(entity)
        startTask(taskId)
        return EnqueueOutcome.Enqueued(taskId)
    }

    /**
     * Enqueues 1..N selected photos in original order.
     * When multiple photos are selected, assigns a shared `batchId` so Downloads UI can display
     * live batch progress, partial success summary, batch cancel, and one-tap failed-item retry.
     */
    suspend fun enqueuePhotoBatch(
        item: MediaItem,
        photos: List<PhotoAsset>,
        variantOverrides: Map<String, ImageVariant> = emptyMap(),
        allowDuplicateHistory: Boolean = true
    ): BatchEnqueueOutcome {
        if (photos.isEmpty()) return BatchEnqueueOutcome(null, 0, 0)
        val sortedPhotos = photos.sortedBy { it.index }
        val totalInPost = maxOf(item.photos.size, sortedPhotos.size)
        val useBatch = sortedPhotos.size > 1
        val batchId = if (useBatch) UUID.randomUUID().toString() else null
        val batchLabel = item.title.ifBlank { "${item.platform.name}_${item.id}" }

        var enqueued = 0
        var skipped = 0
        val createdIds = mutableListOf<String>()
        val baseNow = System.currentTimeMillis()

        for ((batchPos, photo) in sortedPhotos.withIndex()) {
            val variant = variantOverrides[photo.id] ?: photo.bestVariant ?: continue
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
            val photoLabel = "#${photo.index + 1} · ${variant.label}"
            val resTier = variant.resolutionText ?: ext.uppercase()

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
                mediaType = MEDIA_TYPE_IMAGE,
                batchId = batchId,
                batchLabel = if (useBatch) batchLabel else null,
                batchIndex = if (useBatch) batchPos + 1 else null,
                batchTotal = if (useBatch) sortedPhotos.size else null,
                mimeType = mime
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
            mimeType = mime
        )

        taskDao.upsert(entity)
        startTask(taskId)
        return EnqueueOutcome.Enqueued(taskId)
    }

    /**
     * Enqueues an EXPLICIT, optional local slideshow video synthesis job (MediaCodec + MediaMuxer).
     * Clearly tagged as `MEDIA_TYPE_SYNTH_VIDEO` (`isLocallySynthesized = true`) — never disguised as an original stream.
     */
    suspend fun enqueueLocalSlideshow(
        item: MediaItem,
        photos: List<PhotoAsset>,
        variantOverrides: Map<String, ImageVariant> = emptyMap(),
        audio: AudioAsset?,
        options: SlideshowComposeOptions
    ): EnqueueOutcome {
        val sortedPhotos = photos.sortedBy { it.index }
        require(sortedPhotos.isNotEmpty()) { "At least one photo is required" }

        val formatKey = "synth_${sortedPhotos.size}p_${(options.secondsPerPhoto * 10).roundToInt()}_${options.musicPolicy.name}"
        val activeDup = taskDao.findActiveDuplicate(item.platform.name, item.id, formatKey)
        if (activeDup != null) {
            return EnqueueOutcome.DuplicateInQueue(activeDup.taskId)
        }

        val photoSpecs = sortedPhotos.mapNotNull { photo ->
            val v = variantOverrides[photo.id] ?: photo.bestVariant ?: return@mapNotNull null
            val ext = ImageHeaderParser.extensionForFormat(v.format, v.mimeType, v.url)
            SlideshowPhotoSpec(
                index = photo.index,
                urls = listOf(v.url) + v.backupUrls,
                headers = v.httpHeaders,
                ext = ext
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

        val estDurationSec = (photoSpecs.size * options.secondsPerPhoto).roundToInt().coerceAtLeast(1)
        val fileName = FilenameFormatter.formatSlideshowFilename(item, photoSpecs.size, estDurationSec)
        val taskId = UUID.randomUUID().toString()
        val stagingFile = File(tempDir, "${taskId}_$fileName")
        val now = System.currentTimeMillis()
        val label = locStr(R.string.slideshow_task_label, photoSpecs.size)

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
            qualityTier = "MP4",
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
            totalBytes = 100L, // Percentage scale (0..100) for compose progress
            speedBytesPerSec = 0L,
            etaSeconds = null,
            errorMessage = null,
            recoverableVideoTempPath = null,
            recoverableAudioTempPath = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            mediaType = MEDIA_TYPE_SYNTH_VIDEO,
            mimeType = "video/mp4",
            composerPayloadJson = json.encodeToString(payload)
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
                    task.status == DownloadStatus.COMPOSING.name ||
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
                File(tempDir, "synth_${existing.taskId}").deleteRecursively()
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

    fun cancelBatch(batchId: String) {
        scope.launch {
            val tasks = taskDao.getByBatchId(batchId)
            tasks.filter {
                it.status == DownloadStatus.QUEUED.name ||
                    it.status == DownloadStatus.DOWNLOADING.name ||
                    it.status == DownloadStatus.PAUSED.name ||
                    it.status == DownloadStatus.VERIFYING.name
            }.forEach { cancelTask(it.taskId) }
        }
    }

    fun retryFailedInBatch(batchId: String) {
        scope.launch {
            val tasks = taskDao.getByBatchId(batchId)
            tasks.filter {
                it.status == DownloadStatus.FAILED.name || it.status == DownloadStatus.CANCELLED.name
            }.forEach { retryTask(it.taskId) }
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

        when (task.deliveryType) {
            StreamDeliveryType.IMAGE_ASSET.name -> executeImageTask(task, settings, handle)
            StreamDeliveryType.AUDIO_ASSET.name -> executeAudioTask(task, settings, handle)
            StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name -> executeSlideshowTask(task, settings, handle)
            else -> executeVideoTask(task, settings, handle)
        }
    }

    private suspend fun executeImageTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val backupUrls = runCatching { json.decodeFromString<List<String>>(task.backupUrlsJson) }.getOrDefault(emptyList())
        val headers = runCatching { json.decodeFromString<Map<String, String>>(task.headersJson) }.getOrDefault(emptyMap())
        val stagingDest = File(task.tempFilePath)

        taskDao.updateProgress(
            taskId = task.taskId,
            status = DownloadStatus.DOWNLOADING.name,
            downloadedBytes = task.downloadedBytes,
            totalBytes = task.totalBytes,
            speed = 0L,
            eta = null,
            updatedAt = System.currentTimeMillis()
        )

        val result = downloadEngine.downloadImageAsset(
            urls = listOf(task.videoUrl) + backupUrls,
            headers = headers,
            destinationFile = stagingDest,
            tempDir = tempDir,
            expectedSize = task.totalBytes,
            control = handle,
            verifyIntegrity = true,
            onProgress = { progress ->
                val status = if (progress.phase == DownloadPhase.VERIFYING) DownloadStatus.VERIFYING.name else DownloadStatus.DOWNLOADING.name
                scope.launch {
                    taskDao.updateProgress(
                        taskId = task.taskId,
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
            is ImageDownloadResult.Completed -> {
                try {
                    val imgMeta = result.verifiedImage
                    val realExt = ImageHeaderParser.extensionForFormat(imgMeta.format, imgMeta.mimeType, task.targetFileName)
                    val realMime = imgMeta.mimeType ?: task.mimeType ?: ImageHeaderParser.mimeForExtension(realExt)
                    val baseTarget = task.targetFileName.substringBeforeLast('.')
                    val finalTargetName = "$baseTarget.$realExt"

                    val exported = storageExporter.exportImageFile(result.outputFile, realMime, finalTargetName, settings)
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
                        durationMs = null,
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
                        mediaType = MEDIA_TYPE_IMAGE,
                        mimeType = realMime,
                        isLocallySynthesized = false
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
                            updatedAtEpochMs = now
                        )
                    )
                } catch (e: Exception) {
                    taskDao.updateStatusAndError(
                        taskId = task.taskId,
                        status = DownloadStatus.FAILED.name,
                        errorMessage = locStr(R.string.error_export_failed, e.message ?: "IO"),
                        recVideo = result.outputFile.absolutePath,
                        recAudio = null,
                        updatedAt = now
                    )
                }
            }
            is ImageDownloadResult.Paused -> {
                taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, result.downloadedBytes, result.totalBytes, 0L, null, now)
            }
            is ImageDownloadResult.Cancelled -> {
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
            }
            is ImageDownloadResult.InsufficientStorage -> {
                val needMb = result.requiredBytes / (1024 * 1024)
                val availMb = result.availableBytes / (1024 * 1024)
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.error_insufficient_storage, needMb, availMb), null, null, now)
            }
            is ImageDownloadResult.Failed -> {
                val msg = if (result.reason.startsWith("Image integrity verification failed")) {
                    locStr(R.string.error_image_integrity_failed)
                } else {
                    result.reason
                }
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, msg, result.recoverableTempFile?.absolutePath, null, now)
            }
        }
    }

    private suspend fun executeAudioTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val backupUrls = runCatching { json.decodeFromString<List<String>>(task.backupUrlsJson) }.getOrDefault(emptyList())
        val headers = runCatching { json.decodeFromString<Map<String, String>>(task.headersJson) }.getOrDefault(emptyMap())
        val stagingDest = File(task.tempFilePath)

        taskDao.updateProgress(task.taskId, DownloadStatus.DOWNLOADING.name, task.downloadedBytes, task.totalBytes, 0L, null, System.currentTimeMillis())

        val result = downloadEngine.downloadAudioAsset(
            urls = listOf(task.videoUrl) + backupUrls,
            headers = headers,
            destinationFile = stagingDest,
            tempDir = tempDir,
            expectedSize = task.totalBytes,
            control = handle,
            verifyIntegrity = true,
            onProgress = { progress ->
                val status = if (progress.phase == DownloadPhase.VERIFYING) DownloadStatus.VERIFYING.name else DownloadStatus.DOWNLOADING.name
                scope.launch {
                    taskDao.updateProgress(task.taskId, status, progress.downloadedBytes, progress.totalBytes, progress.speedBytesPerSec, progress.etaSeconds, System.currentTimeMillis())
                }
            }
        )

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
                        isLocallySynthesized = false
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
                            updatedAtEpochMs = now
                        )
                    )
                } catch (e: Exception) {
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.error_export_failed, e.message ?: "IO"), result.outputFile.absolutePath, null, now)
                }
            }
            is DownloadResult.Paused -> taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, result.downloadedBytes, result.totalBytes, 0L, null, now)
            is DownloadResult.Cancelled -> taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
            is DownloadResult.InsufficientStorage -> {
                val needMb = result.requiredBytes / (1024 * 1024)
                val availMb = result.availableBytes / (1024 * 1024)
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.error_insufficient_storage, needMb, availMb), null, null, now)
            }
            is DownloadResult.Failed -> {
                val msg = if (result.reason.startsWith("Media integrity verification failed")) locStr(R.string.error_integrity_failed) else result.reason
                taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, msg, result.recoverableTempFile?.absolutePath, null, now)
            }
            else -> taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.error_integrity_failed), null, null, now)
        }
    }

    private suspend fun executeSlideshowTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val payload = task.composerPayloadJson?.let {
            runCatching { json.decodeFromString<SlideshowTaskPayload>(it) }.getOrNull()
        }
        if (payload == null || payload.photos.isEmpty()) {
            taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.slideshow_error_invalid_payload), null, null, System.currentTimeMillis())
            return
        }

        // Check device H.264 encoder availability BEFORE downloading anything
        if (slideshowComposer.findCompatibleAvcEncoderName() == null) {
            taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.slideshow_error_encoder_unsupported), null, null, System.currentTimeMillis())
            return
        }

        val workDir = File(tempDir, "synth_${task.taskId}").apply { mkdirs() }
        val stagingOut = File(task.tempFilePath)
        try {
            // Phase 1 (0..40%): Download source photos + optional audio into temp workDir
            val downloadedPhotos = mutableListOf<File>()
            val totalAssets = payload.photos.size + if (payload.audioUrls.isNotEmpty()) 1 else 0

            for ((idx, spec) in payload.photos.withIndex()) {
                if (handle.isCancelled) {
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                    return
                }
                val photoFile = File(workDir, "p_${idx.toString().padStart(4, '0')}.${spec.ext}")
                val res = downloadEngine.downloadImageAsset(
                    urls = spec.urls,
                    headers = spec.headers,
                    destinationFile = photoFile,
                    tempDir = workDir,
                    control = handle,
                    verifyIntegrity = true
                )
                when (res) {
                    is ImageDownloadResult.Completed -> downloadedPhotos += res.outputFile
                    is ImageDownloadResult.Cancelled -> {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                        return
                    }
                    is ImageDownloadResult.Paused -> {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.PAUSED.name, null, null, null, System.currentTimeMillis())
                        return
                    }
                    is ImageDownloadResult.InsufficientStorage -> {
                        val needMb = res.requiredBytes / (1024 * 1024)
                        val availMb = res.availableBytes / (1024 * 1024)
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.error_insufficient_storage, needMb, availMb), null, null, System.currentTimeMillis())
                        return
                    }
                    is ImageDownloadResult.Failed -> {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.slideshow_error_fetch_photo, idx + 1, res.reason), null, null, System.currentTimeMillis())
                        return
                    }
                }
                val dlPct = (((idx + 1).toDouble() / totalAssets) * 40.0).roundToInt().toLong()
                taskDao.updateProgress(task.taskId, DownloadStatus.DOWNLOADING.name, dlPct, 100L, 0L, null, System.currentTimeMillis())
            }

            var audioFile: File? = null
            if (payload.audioUrls.isNotEmpty() && payload.options.musicPolicy != com.hmy0901.yuadl.core.model.MusicLengthPolicy.NO_AUDIO) {
                val destAudio = File(workDir, "bgm.${payload.audioExt}")
                val aRes = downloadEngine.downloadAudioAsset(
                    urls = payload.audioUrls,
                    headers = payload.audioHeaders,
                    destinationFile = destAudio,
                    tempDir = workDir,
                    control = handle,
                    verifyIntegrity = true
                )
                if (aRes is DownloadResult.Completed) {
                    audioFile = aRes.outputFile
                }
            }

            // Phase 2 (40..95%): Native MediaCodec + MediaMuxer slideshow encoding
            taskDao.updateProgress(task.taskId, DownloadStatus.COMPOSING.name, 40L, 100L, 0L, null, System.currentTimeMillis())
            val composeResult = slideshowComposer.compose(
                photoFiles = downloadedPhotos,
                audioFile = audioFile,
                outputFile = stagingOut,
                options = payload.options,
                control = handle,
                onProgress = { pct ->
                    val scaled = (40 + (pct * 0.55)).roundToInt().toLong().coerceIn(40L, 95L)
                    scope.launch {
                        taskDao.updateProgress(task.taskId, DownloadStatus.COMPOSING.name, scaled, 100L, 0L, null, System.currentTimeMillis())
                    }
                }
            )

            val now = System.currentTimeMillis()
            when (composeResult) {
                is SlideshowComposeResult.Cancelled -> {
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, now)
                }
                is SlideshowComposeResult.EncoderUnsupported -> {
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.slideshow_error_encoder_unsupported), null, null, now)
                }
                is SlideshowComposeResult.Failed -> {
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.slideshow_error_failed, composeResult.reason), null, null, now)
                }
                is SlideshowComposeResult.Success -> {
                    taskDao.updateProgress(task.taskId, DownloadStatus.VERIFYING.name, 96L, 100L, 0L, null, now)
                    val verified = mediaInspector.inspectLocalFile(composeResult.outputFile)
                    if (!verified.isIntegrityValid) {
                        taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.error_integrity_failed), composeResult.outputFile.absolutePath, null, System.currentTimeMillis())
                        return
                    }
                    val exported = storageExporter.exportVideo(composeResult.outputFile, task.targetFileName, settings)
                    val finalSize = composeResult.outputFile.length()
                    composeResult.outputFile.delete()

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
                        durationMs = verified.durationMs ?: composeResult.plan.totalDurationMs,
                        width = verified.width ?: composeResult.plan.canvasWidth,
                        height = verified.height ?: composeResult.plan.canvasHeight,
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
                        isLocallySynthesized = true
                    )
                    historyDao.insert(history)
                    taskDao.upsert(
                        task.copy(
                            status = DownloadStatus.COMPLETED.name,
                            downloadedBytes = 100L,
                            totalBytes = 100L,
                            speedBytesPerSec = 0L,
                            etaSeconds = 0L,
                            outputUriOrPath = exported.contentUri ?: exported.filePath,
                            errorMessage = null,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
            }
        } catch (e: Exception) {
            taskDao.updateStatusAndError(task.taskId, DownloadStatus.FAILED.name, locStr(R.string.slideshow_error_failed, e.message ?: "IO"), null, null, System.currentTimeMillis())
        } finally {
            workDir.deleteRecursively()
        }
    }

    private suspend fun executeVideoTask(
        task: DownloadTaskEntity,
        settings: AppSettings,
        handle: DownloadControlHandle
    ) {
        val taskId = task.taskId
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
                        completedAtEpochMs = now,
                        mediaType = MEDIA_TYPE_VIDEO,
                        mimeType = ImageHeaderParser.mimeForExtension(exported.finalFileName.substringAfterLast('.', "mp4")),
                        isLocallySynthesized = false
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
        const val MEDIA_TYPE_VIDEO = "VIDEO"
        const val MEDIA_TYPE_IMAGE = "IMAGE"
        const val MEDIA_TYPE_AUDIO = "AUDIO"
        const val MEDIA_TYPE_SYNTH_VIDEO = "SYNTH_VIDEO"
        private val RESOLUTION_REGEX = Regex("""(\d{3,4})x(\d{3,4})""")
    }
}
