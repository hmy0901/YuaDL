package com.hmy0901.yuadl.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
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
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.ImageHeaderParser
import com.hmy0901.yuadl.core.media.MediaInspector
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
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.media.AndroidSlideshowComposer
import com.hmy0901.yuadl.media.DeviceEncoderCapabilities
import com.hmy0901.yuadl.media.RealEncoderProbeResult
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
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
    val ext: String = "jpg",
    val isUnresizedOriginal: Boolean = false,
    val declaredWidth: Int? = null,
    val declaredHeight: Int? = null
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
        allowDuplicateHistory: Boolean = true
    ): BatchEnqueueOutcome {
        if (photos.isEmpty()) return BatchEnqueueOutcome(null, 0, 0)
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
                mimeType = mime,
                description = fullCopy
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
        val formatKey = "synth_${sortedPhotos.size}p_${options.resolutionPreset.name}_${options.canvasFitMode.name}_${options.canvasOrientation.name}_${options.videoCodec.name}_${options.fps}fps_${(options.secondsPerPhoto * 10).roundToInt()}_${options.musicPolicy.name}_$fallbackTag"
        val activeDup = taskDao.findActiveDuplicate(item.platform.name, item.id, formatKey)
        if (activeDup != null) {
            return EnqueueOutcome.DuplicateInQueue(activeDup.taskId)
        }

        val photoSpecs = sortedPhotos.mapNotNull { photo ->
            val v = variantOverrides[photo.id] ?: photo.bestVariant ?: return@mapNotNull null
            val ext = ImageHeaderParser.extensionForFormat(v.format, v.mimeType, v.url)
            // Build ordered URL list: selected best variant (primary + mirrors) first,
            // followed by secondary variants ONLY as explicit fallback (tracked so UI warns if downgraded!)
            val secondaryUrls = photo.variants
                .filter { it.id != v.id }
                .flatMap { listOf(it.url) + it.backupUrls }
            val allUrls = (listOf(v.url) + v.backupUrls + secondaryUrls).distinct()
            SlideshowPhotoSpec(
                index = photo.index,
                urls = allUrls,
                headers = v.httpHeaders,
                ext = ext,
                isUnresizedOriginal = v.isUnresizedOriginal,
                declaredWidth = v.width ?: photo.effectiveWidth,
                declaredHeight = v.height ?: photo.effectiveHeight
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
            runStartupStagingMaintenance()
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
        }
    }

    suspend fun getStagingCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        directorySizeBytes(tempDir)
    }

    /**
     * Clears all internal staging caches EXCEPT active in-progress tasks.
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
        freed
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
        taskDao.updateStatusAndError(
            taskId = taskId,
            status = DownloadStatus.QUEUED.name,
            errorMessage = null,
            recVideo = existing.recoverableVideoTempPath,
            recAudio = existing.recoverableAudioTempPath,
            updatedAt = System.currentTimeMillis()
        )
        startTask(taskId)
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

    fun pauseAllActiveForTimeoutAndHandoffToWorkManager() {
        val ids = activeHandles.keys.toList()
        ids.forEach { pauseTask(it) }
        DownloadRecoveryWorker.scheduleImmediate(context)
    }

    private fun deleteInternalTempFilesForTask(task: DownloadTaskEntity) {
        val staging = File(task.tempFilePath)
        File(tempDir, "${staging.name}.yuadl.part").delete()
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
                taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, result.downloadedBytes, result.totalBytes, 0L, null, now)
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
                taskDao.updateFailureWithDiagnostics(
                    task.taskId, DownloadStatus.FAILED.name, msg, stage,
                    buildSimpleDiagnosticReport(task, stage, result.reason),
                    result.recoverableTempFile?.absolutePath, null, null, now
                )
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
            is DownloadResult.Paused -> taskDao.updateProgress(task.taskId, DownloadStatus.PAUSED.name, result.downloadedBytes, result.totalBytes, 0L, null, now)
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
                taskDao.updateFailureWithDiagnostics(
                    task.taskId, DownloadStatus.FAILED.name, msg, stage,
                    buildSimpleDiagnosticReport(task, stage, result.reason),
                    result.recoverableTempFile?.absolutePath, null, null, now
                )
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
        val optionsSig = "${payload.options.resolutionPreset}_${payload.options.canvasFitMode}_${payload.options.canvasOrientation}_${payload.options.videoCodec}_${payload.options.fps}_${payload.options.bitrateMode}_${payload.options.manualBitrateMbps}_${payload.options.allowDownscaleFallback}_${payload.options.approvedFallbackCanvasWidth}x${payload.options.approvedFallbackCanvasHeight}"
        var manifest = loadStagingManifest(manifestFile)
            ?.takeIf { it.taskId == task.taskId }
            ?: SlideshowStagingManifest(taskId = task.taskId, optionsSignature = optionsSig)
        val photoEntries = manifest.photos.toMutableMap()
        var audioEntry = manifest.audio

        val stagingOut = File(task.tempFilePath)
        var preserveStagingOnExit = true
        var reusedPhotoCount = 0
        var fallbackCount = 0

        try {
            // Phase 1 (0..35%): Download OR reuse verified staging photos & optional audio
            taskDao.updateProgress(task.taskId, DownloadStatus.DOWNLOADING.name, 0L, 100L, 0L, null, System.currentTimeMillis())
            val downloadedPhotos = mutableListOf<File>()
            val totalAssets = payload.photos.size + if (payload.audioUrls.isNotEmpty() && payload.options.musicPolicy != MusicLengthPolicy.NO_AUDIO) 1 else 0

            for ((idx, spec) in payload.photos.withIndex()) {
                if (handle.isCancelled) {
                    preserveStagingOnExit = false
                    taskDao.updateStatusAndError(task.taskId, DownloadStatus.CANCELLED.name, null, null, null, System.currentTimeMillis())
                    return
                }

                // Try reusing verified cached photo from prior attempt
                val cachedEntry = photoEntries[idx]
                val cachedFile = cachedEntry?.let { File(workDir, it.fileName) }
                val canReuse = cachedEntry != null &&
                    cachedFile != null &&
                    cachedEntry.sourceUrl in spec.urls &&
                    cachedFile.exists() &&
                    cachedFile.length() == cachedEntry.sizeBytes &&
                    sha256Hex(cachedFile) == cachedEntry.sha256 &&
                    ImageHeaderParser.parseImageFile(cachedFile).isIntegrityValid

                if (canReuse) {
                    downloadedPhotos += cachedFile!!
                    reusedPhotoCount++
                    if (cachedEntry!!.usedFallbackUrl) fallbackCount++
                } else {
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
                        is ImageDownloadResult.Completed -> {
                            downloadedPhotos += res.outputFile
                            val sha = sha256Hex(res.outputFile)
                            val usedFallback = spec.isUnresizedOriginal && res.usedUrl != spec.urls.firstOrNull() &&
                                (res.verifiedImage.width != null && spec.declaredWidth != null && res.verifiedImage.width!! < spec.declaredWidth)
                            if (usedFallback) fallbackCount++
                            photoEntries[idx] = StagingAssetEntry(
                                fileName = res.outputFile.name,
                                sourceUrl = res.usedUrl,
                                sizeBytes = res.fileSizeBytes,
                                sha256 = sha,
                                width = res.verifiedImage.width,
                                height = res.verifiedImage.height,
                                usedFallbackUrl = usedFallback
                            )
                            manifest = manifest.copy(
                                optionsSignature = optionsSig,
                                photos = photoEntries.toMap(),
                                audio = audioEntry,
                                updatedAtEpochMs = System.currentTimeMillis()
                            )
                            saveStagingManifest(manifestFile, manifest)
                        }
                        is ImageDownloadResult.Cancelled -> {
                            preserveStagingOnExit = false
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
                            val msg = locStr(R.string.error_insufficient_storage, needMb, availMb)
                            taskDao.updateFailureWithDiagnostics(
                                task.taskId, DownloadStatus.FAILED.name, msg, "STORAGE_CHECK",
                                buildSimpleDiagnosticReport(task, "STORAGE_CHECK", "$msg (photo ${idx + 1}/${payload.photos.size}, reused=$reusedPhotoCount)"),
                                null, null, workDir.absolutePath, System.currentTimeMillis()
                            )
                            return
                        }
                        is ImageDownloadResult.Failed -> {
                            val msg = locStr(R.string.slideshow_error_fetch_photo, idx + 1, res.reason)
                            taskDao.updateFailureWithDiagnostics(
                                task.taskId, DownloadStatus.FAILED.name, msg, "ASSET_DOWNLOAD",
                                buildSimpleDiagnosticReport(task, "ASSET_DOWNLOAD", "photoIndex=${idx + 1}/${payload.photos.size}, reused=$reusedPhotoCount, reason=${res.reason}"),
                                null, null, workDir.absolutePath, System.currentTimeMillis()
                            )
                            return
                        }
                    }
                }
                val dlPct = (((idx + 1).toDouble() / totalAssets) * 35.0).roundToInt().toLong().coerceIn(0L, 35L)
                taskDao.updateProgress(task.taskId, DownloadStatus.DOWNLOADING.name, dlPct, 100L, 0L, null, System.currentTimeMillis())
            }

            var audioFile: File? = null
            var audioFallbackNote: String? = null
            if (payload.audioUrls.isNotEmpty() && payload.options.musicPolicy != MusicLengthPolicy.NO_AUDIO) {
                val cachedAudioFile = audioEntry?.let { File(workDir, it.fileName) }
                val canReuseAudio = audioEntry != null &&
                    cachedAudioFile != null &&
                    audioEntry!!.sourceUrl in payload.audioUrls &&
                    cachedAudioFile.exists() &&
                    cachedAudioFile.length() == audioEntry!!.sizeBytes &&
                    sha256Hex(cachedAudioFile) == audioEntry!!.sha256

                if (canReuseAudio) {
                    audioFile = cachedAudioFile
                } else {
                    val destAudio = File(workDir, "bgm.${payload.audioExt}")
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
                            audioEntry = StagingAssetEntry(
                                fileName = aRes.outputFile.name,
                                sourceUrl = payload.audioUrls.first(),
                                sizeBytes = aRes.fileSizeBytes,
                                sha256 = sha256Hex(aRes.outputFile)
                            )
                            manifest = manifest.copy(
                                optionsSignature = optionsSig,
                                photos = photoEntries.toMap(),
                                audio = audioEntry,
                                updatedAtEpochMs = System.currentTimeMillis()
                            )
                            saveStagingManifest(manifestFile, manifest)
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
                taskDao.updateProgress(task.taskId, DownloadStatus.DOWNLOADING.name, 35L, 100L, 0L, null, System.currentTimeMillis())
            }

            // Phase 2 (35..92%): Native MediaCodec + Surface + MediaMuxer slideshow encoding
            taskDao.updateProgress(task.taskId, DownloadStatus.COMPOSING.name, 35L, 100L, 0L, null, System.currentTimeMillis())
            val composeResult = slideshowComposer.compose(
                photoFiles = downloadedPhotos,
                audioFile = audioFile,
                outputFile = stagingOut,
                options = payload.options,
                control = handle,
                onProgress = { pct ->
                    val scaled = (35 + (pct * 0.57)).roundToInt().toLong().coerceIn(35L, 92L)
                    scope.launch {
                        taskDao.updateProgress(task.taskId, DownloadStatus.COMPOSING.name, scaled, 100L, 0L, null, System.currentTimeMillis())
                    }
                }
            )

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
                        appendLine("stagingReusedPhotos=$reusedPhotoCount/${payload.photos.size}")
                        appendLine("stagingPreserved=true")
                    }
                    taskDao.updateFailureWithDiagnostics(
                        task.taskId, DownloadStatus.FAILED.name, msg, "CANVAS_UNSUPPORTED",
                        DiagnosticsSanitizer.sanitize(fullDiag), null, null, workDir.absolutePath, now
                    )
                }
                is SlideshowComposeResult.Failed -> {
                    val msg = locStr(R.string.slideshow_error_failed, composeResult.reason)
                    val fullDiag = buildString {
                        appendLine(composeResult.diagnosticReport)
                        appendLine("stagingReusedPhotos=$reusedPhotoCount/${payload.photos.size}")
                        appendLine("stagingPreserved=true")
                    }
                    taskDao.updateFailureWithDiagnostics(
                        task.taskId, DownloadStatus.FAILED.name, msg, composeResult.stage,
                        DiagnosticsSanitizer.sanitize(fullDiag), null, null, workDir.absolutePath, now
                    )
                }
                is SlideshowComposeResult.Success -> {
                    // Phase 3 (93..99%): Strict post-encode container, duration & track integrity verification
                    taskDao.updateProgress(task.taskId, DownloadStatus.VERIFYING.name, 95L, 100L, 0L, null, now)
                    val verified = mediaInspector.inspectLocalFile(composeResult.outputFile)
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

                    // Export verified MP4 to MediaStore/SAF without overwriting existing files
                    val exported = storageExporter.exportVideo(composeResult.outputFile, finalDesiredName, settings)
                    val finalSize = composeResult.outputFile.length()
                    composeResult.outputFile.delete()
                    preserveStagingOnExit = false // Success! Safe to clean staging directory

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
                        if (fallbackCount > 0) add(locStr(R.string.slideshow_notice_photo_fallback, fallbackCount))
                        if (composeResult.audioTranscoded) add(locStr(R.string.slideshow_notice_audio_transcoded))
                        audioFallbackNote?.let { add(it) }
                    }.joinToString(" · ").takeIf { it.isNotBlank() }

                    val successDiag = DiagnosticsSanitizer.sanitize(
                        buildString {
                            appendLine(composeResult.diagnosticReport)
                            appendLine("stagingReusedPhotos=$reusedPhotoCount/${payload.photos.size}")
                            appendLine("exportedFileName=${exported.finalFileName}")
                            appendLine(
                                "verifiedOutput=${actualWidth}x${actualHeight} fps=${verified.fps} " +
                                    "v=${verified.videoCodec} a=${verified.audioCodec} br=${verified.totalBitrateBps} " +
                                    "size=$finalSize durationMs=$actualDurationMs displaySec=${actualDisplaySec}s " +
                                    "videoTrackDurMs=${verified.videoTrackDurationMs} audioTrackDurMs=${verified.audioTrackDurationMs} " +
                                    "emittedFrames=${composeResult.emittedVideoFrames} muxedVideoSamples=${composeResult.muxedVideoSamples} " +
                                    "lastVideoPtsUs=${composeResult.lastVideoPtsUs} lastAudioPtsUs=${composeResult.lastAudioPtsUs} " +
                                    "maxTilesPerPhoto=${composeResult.maxTilesPerPhoto}"
                            )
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
                            errorMessage = null,
                            errorStage = null,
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
                taskDao.updateFailureWithDiagnostics(
                    taskId = taskId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = localizedReason,
                    errorStage = stage,
                    diagnosticReport = buildSimpleDiagnosticReport(task, stage, result.reason),
                    recVideo = result.recoverableTempFile?.absolutePath,
                    recAudio = null,
                    stagingDirPath = null,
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

        private val ACTIVE_STATUS_NAMES = setOf(
            DownloadStatus.QUEUED.name,
            DownloadStatus.DOWNLOADING.name,
            DownloadStatus.PAUSED.name,
            DownloadStatus.MUXING.name,
            DownloadStatus.COMPOSING.name,
            DownloadStatus.VERIFYING.name
        )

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
