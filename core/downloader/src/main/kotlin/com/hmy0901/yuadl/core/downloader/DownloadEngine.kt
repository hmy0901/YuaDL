package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.media.LosslessStreamMuxer
import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.media.MuxResult
import com.hmy0901.yuadl.core.media.ProbedImageMetadata
import com.hmy0901.yuadl.core.media.UnsupportedJvmMuxer
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.TransferStageTiming
import com.hmy0901.yuadl.core.model.TransferTelemetrySummary
import com.hmy0901.yuadl.core.network.HostHealthTracker
import com.hmy0901.yuadl.core.network.TransferMetricsCollector
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val phase: DownloadPhase = DownloadPhase.DOWNLOADING,
    val activeSegments: Int = 1
) {
    val fraction: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { (downloadedBytes.toDouble() / it.toDouble()).toFloat().coerceIn(0f, 1f) }
}

enum class DownloadPhase {
    RESOLVING,
    PROBING,
    DOWNLOADING,
    MUXING,
    PACKAGING,
    VERIFYING,
    SAVING
}

sealed class DownloadResult {
    data class Completed(
        val outputFile: File,
        val fileSizeBytes: Long,
        val verifiedMetadata: ProbedMediaMetadata,
        val usedUrl: String = "",
        val etag: String? = null,
        val lastModified: String? = null,
        val telemetry: TransferTelemetrySummary = TransferTelemetrySummary()
    ) : DownloadResult()

    data class QualityMismatchDetected(
        val outputFile: File,
        val fileSizeBytes: Long,
        val expectedResolution: String,
        val actualResolution: String,
        val verifiedMetadata: ProbedMediaMetadata,
        val telemetry: TransferTelemetrySummary = TransferTelemetrySummary()
    ) : DownloadResult()

    data class Paused(
        val tempFile: File,
        val downloadedBytes: Long,
        val totalBytes: Long?
    ) : DownloadResult()

    data class Cancelled(val message: String = "Download cancelled") : DownloadResult()

    data class InsufficientStorage(
        val requiredBytes: Long,
        val availableBytes: Long
    ) : DownloadResult()

    data class MuxFailedRecoverable(
        val videoTempFile: File,
        val audioTempFile: File,
        val reason: String
    ) : DownloadResult()

    data class Failed(
        val reason: String,
        val recoverableTempFile: File? = null,
        val cause: Throwable? = null,
        val telemetry: TransferTelemetrySummary = TransferTelemetrySummary(),
        val httpStatus: Int? = null,
        val errorCategory: String = "NETWORK_ERROR",
        val isRecoverable: Boolean = false,
        val isUrlExpired: Boolean = false,
        val retryAfterSec: Long? = null,
        val observedValidator: String? = null
    ) : DownloadResult()
}

sealed class ImageDownloadResult {
    data class Completed(
        val outputFile: File,
        val fileSizeBytes: Long,
        val verifiedImage: ProbedImageMetadata,
        val usedUrl: String = "",
        val etag: String? = null,
        val lastModified: String? = null,
        val telemetry: TransferTelemetrySummary = TransferTelemetrySummary()
    ) : ImageDownloadResult()

    data class Paused(val tempFile: File, val downloadedBytes: Long, val totalBytes: Long?) : ImageDownloadResult()
    data class Cancelled(val message: String = "Download cancelled") : ImageDownloadResult()
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : ImageDownloadResult()
    data class Failed(
        val reason: String,
        val recoverableTempFile: File? = null,
        val cause: Throwable? = null,
        val telemetry: TransferTelemetrySummary = TransferTelemetrySummary(),
        val httpStatus: Int? = null,
        val errorCategory: String = "NETWORK_ERROR",
        val isRecoverable: Boolean = false,
        val isUrlExpired: Boolean = false,
        val retryAfterSec: Long? = null,
        val observedValidator: String? = null
    ) : ImageDownloadResult()
}

class DownloadControlHandle {
    internal val paused = AtomicBoolean(false)
    internal val cancelled = AtomicBoolean(false)

    fun pause() {
        paused.set(true)
    }

    fun cancel() {
        cancelled.set(true)
    }

    val isPaused: Boolean get() = paused.get()
    val isCancelled: Boolean get() = cancelled.get()
}

@Serializable
internal data class SegmentProgressState(
    val index: Int,
    val start: Long,
    val end: Long,
    val position: Long
)

@Serializable
internal data class SegmentedDownloadState(
    val totalBytes: Long,
    val validator: String,
    val segments: List<SegmentProgressState>
)

@Serializable
internal data class SingleStreamResumeMeta(
    val totalBytes: Long? = null,
    val validator: String,
    val url: String = ""
)

/**
 * Streaming download engine supporting >4GB files (64-bit offsets), HTTP Range resume
 * (including CDNs that omit Accept-Ranges yet return 206), bounded 2-4 segment ranged
 * transfers with strong ETag/Last-Modified + If-Range consistency protection, mirror-first
 * host-health failover, adaptive 429/503 Retry-After + jitter backoff, monotonic-clock stage
 * telemetry, lossless stream-copy muxing with temp recovery, and post-download integrity verification.
 */
class DownloadEngine(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDownloadClient(),
    private val mediaInspector: MediaInspector = DefaultMediaInspector(httpClient),
    private val muxer: LosslessStreamMuxer = UnsupportedJvmMuxer(),
    maxConcurrentDownloads: Int = DEFAULT_CONCURRENCY,
    private val minFreeSpaceBufferBytes: Long = 64L * 1024L * 1024L,
    private val maxRetries: Int = 3,
    enableSegmentedDownload: Boolean = true,
    private val segmentedMinSizeBytes: Long = DEFAULT_SEGMENTED_MIN_SIZE_BYTES,
    private val maxSegmentsPerFile: Int = DEFAULT_MAX_SEGMENTS_PER_FILE,
    private val hostHealthTracker: HostHealthTracker = YuaHttpClientFactory.defaultHostHealthTracker
) {
    @Volatile
    private var concurrencySemaphore = Semaphore(maxConcurrentDownloads.coerceIn(1, 8))

    @Volatile
    private var segmentedDownloadEnabled: Boolean = enableSegmentedDownload

    // Global cap across all concurrent segmented HTTP streams so gallery concurrency x segments never explodes.
    private val globalSegmentStreamSemaphore = Semaphore(MAX_GLOBAL_SEGMENT_STREAMS)

    // Shared adaptive rate-limit throttle deadline (monotonic nanos) triggered on HTTP 429/503.
    private val adaptiveThrottleUntilNanos = AtomicLong(0L)

    private val segJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun updateConcurrency(maxConcurrent: Int) {
        concurrencySemaphore = Semaphore(maxConcurrent.coerceIn(1, 8))
    }

    fun updateSegmentedDownload(enabled: Boolean) {
        segmentedDownloadEnabled = enabled
    }

    suspend fun downloadFormat(
        format: MediaFormat,
        destinationFile: File,
        tempDir: File = destinationFile.parentFile ?: File(System.getProperty("java.io.tmpdir")),
        control: DownloadControlHandle = DownloadControlHandle(),
        verifyIntegrity: Boolean = true,
        onProgress: (DownloadProgress) -> Unit = {}
    ): DownloadResult = concurrencySemaphore.withPermit {
        withContext(Dispatchers.IO) {
            val wallStartNs = System.nanoTime()
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            val estimatedSize = format.effectiveFileSizeBytes ?: 0L
            val available = tempDir.usableSpace
            if (estimatedSize > 0 && available < estimatedSize + minFreeSpaceBufferBytes) {
                return@withContext DownloadResult.InsufficientStorage(
                    requiredBytes = estimatedSize + minFreeSpaceBufferBytes,
                    availableBytes = available
                )
            }

            if (format.deliveryType == StreamDeliveryType.SEPARATE_AV && !format.audioUrl.isNullOrBlank()) {
                return@withContext downloadAndRemuxSeparateAv(
                    format = format,
                    destinationFile = destinationFile,
                    tempDir = tempDir,
                    control = control,
                    verifyIntegrity = verifyIntegrity,
                    wallStartNs = wallStartNs,
                    onProgress = onProgress
                )
            }

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val urls = buildList {
                add(format.videoUrl)
                addAll(format.backupUrls)
            }.distinct()

            val metrics = TransferMetricsCollector()
            val streamResult = downloadWithOptionalSegmentation(
                urls = urls,
                headers = format.httpHeaders,
                partFile = partFile,
                expectedSize = format.effectiveFileSizeBytes,
                allowSegmented = segmentedDownloadEnabled,
                control = control,
                metrics = metrics,
                onProgress = onProgress
            )

            finalizeVideoStreamResult(
                streamResult = streamResult,
                partFile = partFile,
                destinationFile = destinationFile,
                requestedFormat = format,
                verifyIntegrity = verifyIntegrity,
                wallStartNs = wallStartNs,
                metrics = metrics,
                onProgress = onProgress
            )
        }
    }

    /**
     * Downloads a standalone Live Photo motion MP4 video clip with mirror failover, optional
     * bounded ranged transfer for large clips, and strict MP4 container integrity verification.
     */
    suspend fun downloadMotionVideoAsset(
        urls: List<String>,
        headers: Map<String, String>,
        destinationFile: File,
        tempDir: File = destinationFile.parentFile ?: File(System.getProperty("java.io.tmpdir")),
        expectedSize: Long? = null,
        control: DownloadControlHandle = DownloadControlHandle(),
        verifyIntegrity: Boolean = true,
        onProgress: (DownloadProgress) -> Unit = {}
    ): DownloadResult = concurrencySemaphore.withPermit {
        withContext(Dispatchers.IO) {
            val wallStartNs = System.nanoTime()
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val metrics = TransferMetricsCollector()
            val streamResult = downloadWithOptionalSegmentation(
                urls = urls.distinct(),
                headers = headers,
                partFile = partFile,
                expectedSize = expectedSize,
                allowSegmented = segmentedDownloadEnabled,
                control = control,
                metrics = metrics,
                onProgress = onProgress
            )

            finalizeVideoStreamResult(
                streamResult = streamResult,
                partFile = partFile,
                destinationFile = destinationFile,
                requestedFormat = null,
                verifyIntegrity = verifyIntegrity,
                wallStartNs = wallStartNs,
                metrics = metrics,
                onProgress = onProgress
            )
        }
    }

    /**
     * Downloads a single photo asset verbatim (zero re-encoding, zero resizing) with mirror-first
     * host-health failover and verifies real image header + trailer integrity.
     */
    suspend fun downloadImageAsset(
        urls: List<String>,
        headers: Map<String, String>,
        destinationFile: File,
        tempDir: File = destinationFile.parentFile ?: File(System.getProperty("java.io.tmpdir")),
        expectedSize: Long? = null,
        control: DownloadControlHandle = DownloadControlHandle(),
        verifyIntegrity: Boolean = true,
        onProgress: (DownloadProgress) -> Unit = {}
    ): ImageDownloadResult = concurrencySemaphore.withPermit {
        withContext(Dispatchers.IO) {
            val wallStartNs = System.nanoTime()
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val metrics = TransferMetricsCollector()
            val streamResult = downloadSingleStreamWithFailover(
                urls = urls.distinct(),
                headers = headers,
                partFile = partFile,
                expectedSize = expectedSize,
                control = control,
                metrics = metrics,
                onProgress = onProgress
            )
            when (streamResult) {
                is SingleStreamResult.Paused -> ImageDownloadResult.Paused(partFile, streamResult.downloadedBytes, streamResult.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    partFile.delete()
                    singleMetaFileFor(partFile).delete()
                    ImageDownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> ImageDownloadResult.InsufficientStorage(
                    streamResult.requiredBytes, streamResult.availableBytes
                )
                is SingleStreamResult.Failed -> ImageDownloadResult.Failed(
                    reason = streamResult.reason,
                    recoverableTempFile = partFile.takeIf { it.exists() && it.length() > 0 },
                    cause = streamResult.cause,
                    telemetry = buildTelemetry(
                        wallStartNs = wallStartNs,
                        netTransferMs = streamResult.transferMs,
                        retryWaitMs = streamResult.retryWaitMs,
                        verifyMs = 0L,
                        bytes = partFile.takeIf { it.exists() }?.length() ?: 0L,
                        retries = streamResult.retryCount,
                        segments = 1,
                        metrics = metrics,
                        errorCategory = streamResult.errorCategory
                    ),
                    httpStatus = streamResult.httpStatus,
                    errorCategory = streamResult.errorCategory,
                    isRecoverable = classifyRecoverability(streamResult.httpStatus, streamResult.cause, streamResult.errorCategory),
                    isUrlExpired = isExpiredMediaUrlHttpStatus(streamResult.httpStatus),
                    retryAfterSec = streamResult.retryAfterSec,
                    observedValidator = loadSingleResumeMeta(singleMetaFileFor(partFile))?.validator
                )
                is SingleStreamResult.Success -> {
                    onProgress(DownloadProgress(streamResult.fileSizeBytes, streamResult.fileSizeBytes, 0L, 0L, DownloadPhase.VERIFYING))
                    val verifyStartNs = System.nanoTime()
                    val verified = if (verifyIntegrity) {
                        mediaInspector.inspectLocalImage(partFile)
                    } else {
                        ProbedImageMetadata(fileSizeBytes = streamResult.fileSizeBytes, isIntegrityValid = true)
                    }
                    val verifyMs = nsToMs(System.nanoTime() - verifyStartNs)
                    if (verifyIntegrity && !verified.isIntegrityValid) {
                        partFile.delete()
                        return@withContext ImageDownloadResult.Failed(
                            reason = "Image integrity verification failed: ${verified.integrityDetails ?: "corrupt image"}",
                            telemetry = buildTelemetry(
                                wallStartNs = wallStartNs,
                                netTransferMs = streamResult.transferMs,
                                retryWaitMs = streamResult.retryWaitMs,
                                verifyMs = verifyMs,
                                bytes = streamResult.fileSizeBytes,
                                retries = streamResult.retryCount,
                                segments = streamResult.segmentCount,
                                metrics = metrics,
                                errorCategory = "INTEGRITY_FAILED"
                            )
                        )
                    }
                    if (destinationFile.exists()) destinationFile.delete()
                    if (!partFile.renameTo(destinationFile)) {
                        partFile.copyTo(destinationFile, overwrite = true)
                        partFile.delete()
                    }
                    singleMetaFileFor(partFile).delete()
                    val finalBytes = destinationFile.length()
                    ImageDownloadResult.Completed(
                        outputFile = destinationFile,
                        fileSizeBytes = finalBytes,
                        verifiedImage = verified.copy(fileSizeBytes = finalBytes),
                        usedUrl = streamResult.usedUrl,
                        etag = streamResult.etag,
                        lastModified = streamResult.lastModified,
                        telemetry = buildTelemetry(
                            wallStartNs = wallStartNs,
                            netTransferMs = streamResult.transferMs,
                            retryWaitMs = streamResult.retryWaitMs,
                            verifyMs = verifyMs,
                            bytes = finalBytes,
                            retries = streamResult.retryCount,
                            segments = streamResult.segmentCount,
                            metrics = metrics
                        )
                    )
                }
            }
        }
    }

    /**
     * Downloads a standalone audio track verbatim (M4A/MP3/AAC/OGG) with mirror-first failover
     * and verifies audio header/container integrity.
     */
    suspend fun downloadAudioAsset(
        urls: List<String>,
        headers: Map<String, String>,
        destinationFile: File,
        tempDir: File = destinationFile.parentFile ?: File(System.getProperty("java.io.tmpdir")),
        expectedSize: Long? = null,
        control: DownloadControlHandle = DownloadControlHandle(),
        verifyIntegrity: Boolean = true,
        onProgress: (DownloadProgress) -> Unit = {}
    ): DownloadResult = concurrencySemaphore.withPermit {
        withContext(Dispatchers.IO) {
            val wallStartNs = System.nanoTime()
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val metrics = TransferMetricsCollector()
            val streamResult = downloadSingleStreamWithFailover(
                urls = urls.distinct(),
                headers = headers,
                partFile = partFile,
                expectedSize = expectedSize,
                control = control,
                metrics = metrics,
                onProgress = onProgress
            )
            when (streamResult) {
                is SingleStreamResult.Paused -> DownloadResult.Paused(partFile, streamResult.downloadedBytes, streamResult.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    partFile.delete()
                    singleMetaFileFor(partFile).delete()
                    DownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> DownloadResult.InsufficientStorage(
                    streamResult.requiredBytes, streamResult.availableBytes
                )
                is SingleStreamResult.Failed -> DownloadResult.Failed(
                    reason = streamResult.reason,
                    recoverableTempFile = partFile.takeIf { it.exists() && it.length() > 0 },
                    cause = streamResult.cause,
                    telemetry = buildTelemetry(
                        wallStartNs = wallStartNs,
                        netTransferMs = streamResult.transferMs,
                        retryWaitMs = streamResult.retryWaitMs,
                        verifyMs = 0L,
                        bytes = partFile.takeIf { it.exists() }?.length() ?: 0L,
                        retries = streamResult.retryCount,
                        segments = 1,
                        metrics = metrics,
                        errorCategory = streamResult.errorCategory
                    ),
                    httpStatus = streamResult.httpStatus,
                    errorCategory = streamResult.errorCategory,
                    isRecoverable = classifyRecoverability(streamResult.httpStatus, streamResult.cause, streamResult.errorCategory),
                    isUrlExpired = isExpiredMediaUrlHttpStatus(streamResult.httpStatus),
                    retryAfterSec = streamResult.retryAfterSec,
                    observedValidator = loadSingleResumeMeta(singleMetaFileFor(partFile))?.validator
                )
                is SingleStreamResult.Success -> {
                    onProgress(DownloadProgress(streamResult.fileSizeBytes, streamResult.fileSizeBytes, 0L, 0L, DownloadPhase.VERIFYING))
                    val verifyStartNs = System.nanoTime()
                    val verified = if (verifyIntegrity) {
                        mediaInspector.inspectLocalAudio(partFile)
                    } else {
                        ProbedMediaMetadata(fileSizeBytes = streamResult.fileSizeBytes, hasAudioTrack = true, isIntegrityValid = true)
                    }
                    val verifyMs = nsToMs(System.nanoTime() - verifyStartNs)
                    if (verifyIntegrity && !verified.isIntegrityValid) {
                        return@withContext DownloadResult.Failed(
                            reason = "Media integrity verification failed: ${verified.integrityDetails ?: "corrupt audio"}",
                            recoverableTempFile = partFile,
                            telemetry = buildTelemetry(
                                wallStartNs = wallStartNs,
                                netTransferMs = streamResult.transferMs,
                                retryWaitMs = streamResult.retryWaitMs,
                                verifyMs = verifyMs,
                                bytes = streamResult.fileSizeBytes,
                                retries = streamResult.retryCount,
                                segments = streamResult.segmentCount,
                                metrics = metrics,
                                errorCategory = "INTEGRITY_FAILED"
                            )
                        )
                    }
                    if (destinationFile.exists()) destinationFile.delete()
                    if (!partFile.renameTo(destinationFile)) {
                        partFile.copyTo(destinationFile, overwrite = true)
                        partFile.delete()
                    }
                    singleMetaFileFor(partFile).delete()
                    val finalBytes = destinationFile.length()
                    DownloadResult.Completed(
                        outputFile = destinationFile,
                        fileSizeBytes = finalBytes,
                        verifiedMetadata = verified.copy(fileSizeBytes = finalBytes),
                        usedUrl = streamResult.usedUrl,
                        etag = streamResult.etag,
                        lastModified = streamResult.lastModified,
                        telemetry = buildTelemetry(
                            wallStartNs = wallStartNs,
                            netTransferMs = streamResult.transferMs,
                            retryWaitMs = streamResult.retryWaitMs,
                            verifyMs = verifyMs,
                            bytes = finalBytes,
                            retries = streamResult.retryCount,
                            segments = streamResult.segmentCount,
                            metrics = metrics
                        )
                    )
                }
            }
        }
    }

    private suspend fun finalizeVideoStreamResult(
        streamResult: SingleStreamResult,
        partFile: File,
        destinationFile: File,
        requestedFormat: MediaFormat?,
        verifyIntegrity: Boolean,
        wallStartNs: Long,
        metrics: TransferMetricsCollector,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult {
        return when (streamResult) {
        is SingleStreamResult.Paused -> DownloadResult.Paused(
            partFile, streamResult.downloadedBytes, streamResult.totalBytes
        )
        is SingleStreamResult.Cancelled -> {
            partFile.delete()
            segmentMetaFileFor(partFile).delete()
            singleMetaFileFor(partFile).delete()
            DownloadResult.Cancelled()
        }
        is SingleStreamResult.InsufficientStorage -> DownloadResult.InsufficientStorage(
            streamResult.requiredBytes, streamResult.availableBytes
        )
        is SingleStreamResult.Failed -> DownloadResult.Failed(
            reason = streamResult.reason,
            recoverableTempFile = partFile.takeIf { it.exists() && it.length() > 0 },
            cause = streamResult.cause,
            telemetry = buildTelemetry(
                wallStartNs = wallStartNs,
                netTransferMs = streamResult.transferMs,
                retryWaitMs = streamResult.retryWaitMs,
                verifyMs = 0L,
                bytes = partFile.takeIf { it.exists() }?.length() ?: 0L,
                retries = streamResult.retryCount,
                segments = 1,
                metrics = metrics,
                errorCategory = streamResult.errorCategory
            ),
            httpStatus = streamResult.httpStatus,
            errorCategory = streamResult.errorCategory,
            isRecoverable = classifyRecoverability(streamResult.httpStatus, streamResult.cause, streamResult.errorCategory),
            isUrlExpired = isExpiredMediaUrlHttpStatus(streamResult.httpStatus),
            retryAfterSec = streamResult.retryAfterSec,
            observedValidator = loadSingleResumeMeta(singleMetaFileFor(partFile))?.validator
                ?: loadSegmentState(segmentMetaFileFor(partFile))?.validator
        )
        is SingleStreamResult.Success -> {
            onProgress(
                DownloadProgress(
                    downloadedBytes = streamResult.fileSizeBytes,
                    totalBytes = streamResult.fileSizeBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    phase = DownloadPhase.VERIFYING,
                    activeSegments = streamResult.segmentCount
                )
            )
            val verifyStartNs = System.nanoTime()
            val verified = if (verifyIntegrity) {
                mediaInspector.inspectLocalFile(partFile)
            } else {
                ProbedMediaMetadata(fileSizeBytes = streamResult.fileSizeBytes, isIntegrityValid = true)
            }
            val verifyMs = nsToMs(System.nanoTime() - verifyStartNs)

            if (verifyIntegrity && !verified.isIntegrityValid) {
                return DownloadResult.Failed(
                    reason = "Media integrity verification failed: ${verified.integrityDetails ?: "corrupt container"}",
                    recoverableTempFile = partFile,
                    telemetry = buildTelemetry(
                        wallStartNs = wallStartNs,
                        netTransferMs = streamResult.transferMs,
                        retryWaitMs = streamResult.retryWaitMs,
                        verifyMs = verifyMs,
                        bytes = streamResult.fileSizeBytes,
                        retries = streamResult.retryCount,
                        segments = streamResult.segmentCount,
                        metrics = metrics,
                        errorCategory = "INTEGRITY_FAILED"
                    )
                )
            }

            if (destinationFile.exists()) destinationFile.delete()
            if (!partFile.renameTo(destinationFile)) {
                partFile.copyTo(destinationFile, overwrite = true)
                partFile.delete()
            }
            segmentMetaFileFor(partFile).delete()
            singleMetaFileFor(partFile).delete()

            val finalBytes = destinationFile.length()
            val finalMeta = verified.copy(fileSizeBytes = finalBytes)
            val telemetry = buildTelemetry(
                wallStartNs = wallStartNs,
                netTransferMs = streamResult.transferMs,
                retryWaitMs = streamResult.retryWaitMs,
                verifyMs = verifyMs,
                bytes = finalBytes,
                retries = streamResult.retryCount,
                segments = streamResult.segmentCount,
                metrics = metrics
            )
            if (verifyIntegrity && requestedFormat != null) {
                detectQualityMismatch(requestedFormat, finalMeta)?.let { (expectedRes, actualRes) ->
                    return DownloadResult.QualityMismatchDetected(
                        outputFile = destinationFile,
                        fileSizeBytes = finalBytes,
                        expectedResolution = expectedRes,
                        actualResolution = actualRes,
                        verifiedMetadata = finalMeta,
                        telemetry = telemetry
                    )
                }
            }
            DownloadResult.Completed(
                outputFile = destinationFile,
                fileSizeBytes = finalBytes,
                verifiedMetadata = finalMeta,
                usedUrl = streamResult.usedUrl,
                etag = streamResult.etag,
                lastModified = streamResult.lastModified,
                telemetry = telemetry
            )
        }
        }
    }

    private suspend fun downloadAndRemuxSeparateAv(
        format: MediaFormat,
        destinationFile: File,
        tempDir: File,
        control: DownloadControlHandle,
        verifyIntegrity: Boolean,
        wallStartNs: Long,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult {
        val videoPart = File(tempDir, "${destinationFile.name}.video.part")
        val audioPart = File(tempDir, "${destinationFile.name}.audio.part")
        val metrics = TransferMetricsCollector()

        val videoRes = downloadWithOptionalSegmentation(
            urls = (listOf(format.videoUrl) + format.backupUrls).distinct(),
            headers = format.httpHeaders,
            partFile = videoPart,
            expectedSize = null,
            allowSegmented = segmentedDownloadEnabled,
            control = control,
            metrics = metrics,
            onProgress = onProgress
        )
        if (videoRes !is SingleStreamResult.Success) {
            return when (videoRes) {
                is SingleStreamResult.Paused -> DownloadResult.Paused(videoPart, videoRes.downloadedBytes, videoRes.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    videoPart.delete(); audioPart.delete()
                    segmentMetaFileFor(videoPart).delete()
                    DownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> DownloadResult.InsufficientStorage(videoRes.requiredBytes, videoRes.availableBytes)
                is SingleStreamResult.Failed -> DownloadResult.Failed(videoRes.reason, videoPart.takeIf { it.exists() }, videoRes.cause)
                is SingleStreamResult.Success -> error("unreachable")
            }
        }

        val audioRes = downloadSingleStreamWithFailover(
            urls = listOf(format.audioUrl!!),
            headers = format.httpHeaders,
            partFile = audioPart,
            expectedSize = null,
            control = control,
            metrics = metrics,
            onProgress = onProgress
        )
        if (audioRes !is SingleStreamResult.Success) {
            return when (audioRes) {
                is SingleStreamResult.Paused -> DownloadResult.Paused(audioPart, audioRes.downloadedBytes, audioRes.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    videoPart.delete(); audioPart.delete()
                    DownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> DownloadResult.InsufficientStorage(audioRes.requiredBytes, audioRes.availableBytes)
                is SingleStreamResult.Failed -> DownloadResult.Failed(audioRes.reason, audioPart.takeIf { it.exists() }, audioRes.cause)
                is SingleStreamResult.Success -> error("unreachable")
            }
        }

        val totalSize = videoRes.fileSizeBytes + audioRes.fileSizeBytes
        onProgress(DownloadProgress(totalSize, totalSize, 0L, 0L, DownloadPhase.MUXING))
        val muxStartNs = System.nanoTime()

        val muxTempOut = File(tempDir, "${destinationFile.name}.mux.tmp")
        if (muxTempOut.exists()) muxTempOut.delete()

        when (val muxResult = muxer.remuxLossless(videoPart, audioPart, muxTempOut)) {
            is MuxResult.Failure -> {
                muxTempOut.delete()
                return DownloadResult.MuxFailedRecoverable(
                    videoTempFile = videoPart,
                    audioTempFile = audioPart,
                    reason = muxResult.reason
                )
            }
            is MuxResult.Success -> {
                val muxMs = nsToMs(System.nanoTime() - muxStartNs)
                onProgress(DownloadProgress(muxTempOut.length(), muxTempOut.length(), 0L, 0L, DownloadPhase.VERIFYING))
                val verifyStartNs = System.nanoTime()
                val verified = if (verifyIntegrity) {
                    mediaInspector.inspectLocalFile(muxTempOut)
                } else {
                    ProbedMediaMetadata(fileSizeBytes = muxTempOut.length(), isIntegrityValid = true)
                }
                val verifyMs = nsToMs(System.nanoTime() - verifyStartNs)
                if (verifyIntegrity && !verified.isIntegrityValid) {
                    muxTempOut.delete()
                    return DownloadResult.MuxFailedRecoverable(
                        videoTempFile = videoPart,
                        audioTempFile = audioPart,
                        reason = "Post-mux integrity check failed: ${verified.integrityDetails}"
                    )
                }
                if (destinationFile.exists()) destinationFile.delete()
                if (!muxTempOut.renameTo(destinationFile)) {
                    muxTempOut.copyTo(destinationFile, overwrite = true)
                    muxTempOut.delete()
                }
                videoPart.delete()
                audioPart.delete()
                segmentMetaFileFor(videoPart).delete()
                val finalBytes = destinationFile.length()
                val finalMeta = verified.copy(fileSizeBytes = finalBytes)
                val telemetry = buildTelemetry(
                    wallStartNs = wallStartNs,
                    netTransferMs = videoRes.transferMs + audioRes.transferMs,
                    retryWaitMs = videoRes.retryWaitMs + audioRes.retryWaitMs,
                    verifyMs = verifyMs,
                    packageOrComposeMs = muxMs,
                    bytes = finalBytes,
                    retries = videoRes.retryCount + audioRes.retryCount,
                    segments = videoRes.segmentCount,
                    metrics = metrics
                )
                if (verifyIntegrity) {
                    detectQualityMismatch(format, finalMeta)?.let { (expectedRes, actualRes) ->
                        return DownloadResult.QualityMismatchDetected(
                            outputFile = destinationFile,
                            fileSizeBytes = finalBytes,
                            expectedResolution = expectedRes,
                            actualResolution = actualRes,
                            verifiedMetadata = finalMeta,
                            telemetry = telemetry
                        )
                    }
                }
                return DownloadResult.Completed(
                    outputFile = destinationFile,
                    fileSizeBytes = finalBytes,
                    verifiedMetadata = finalMeta,
                    usedUrl = videoRes.usedUrl,
                    telemetry = telemetry
                )
            }
        }
    }

    private sealed class SingleStreamResult {
        data class Success(
            val fileSizeBytes: Long,
            val usedUrl: String = "",
            val etag: String? = null,
            val lastModified: String? = null,
            val segmentCount: Int = 1,
            val transferMs: Long = 0L,
            val retryWaitMs: Long = 0L,
            val retryCount: Int = 0
        ) : SingleStreamResult()

        data class Paused(val downloadedBytes: Long, val totalBytes: Long?) : SingleStreamResult()
        data object Cancelled : SingleStreamResult()
        data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : SingleStreamResult()
        data class Failed(
            val reason: String,
            val cause: Throwable? = null,
            val httpStatus: Int? = null,
            val retryAfterSec: Long? = null,
            val transferMs: Long = 0L,
            val retryWaitMs: Long = 0L,
            val retryCount: Int = 0,
            val errorCategory: String = "NETWORK_ERROR"
        ) : SingleStreamResult()
    }

    private data class RangeProbeResult(
        val eligible: Boolean,
        val resolvedUrl: String = "",
        val totalBytes: Long = 0L,
        val validator: String = "",
        val etag: String? = null,
        val lastModified: String? = null,
        val directStreamResult: SingleStreamResult? = null
    )

    /**
     * Attempts bounded 2-4 segment ranged transfer when enabled and strictly safe (HTTP 206 +
     * Content-Range + total >= segmentedMinSizeBytes + strong ETag or Last-Modified + If-Range).
     * If the probe receives HTTP 200 (server does not honor Range), streams that response directly
     * into [partFile] in a single request without wasting a round-trip! Automatically and cleanly
     * falls back to single-stream download on missing validator, version change, or small file sizes.
     */
    private suspend fun downloadWithOptionalSegmentation(
        urls: List<String>,
        headers: Map<String, String>,
        partFile: File,
        expectedSize: Long?,
        allowSegmented: Boolean,
        control: DownloadControlHandle,
        metrics: TransferMetricsCollector,
        onProgress: (DownloadProgress) -> Unit
    ): SingleStreamResult {
        val segMetaFile = segmentMetaFileFor(partFile)
        val hasPlainSingleResume = partFile.exists() && partFile.length() > 0L && !segMetaFile.exists()

        val shouldTrySegmented = allowSegmented &&
            maxSegmentsPerFile >= 2 &&
            !hasPlainSingleResume &&
            (expectedSize == null || expectedSize >= segmentedMinSizeBytes)

        if (shouldTrySegmented) {
            val ordered = hostHealthTracker.orderCandidateUrls(urls)
            if (ordered.isNotEmpty()) {
                onProgress(DownloadProgress(0L, expectedSize, 0L, null, DownloadPhase.PROBING))
                val probe = probeRangeOrStreamDirect(
                    url = ordered.first(),
                    headers = headers,
                    partFile = partFile,
                    expectedSize = expectedSize,
                    control = control,
                    metrics = metrics,
                    onProgress = onProgress
                )
                probe.directStreamResult?.let { return it }
                if (control.isCancelled) return SingleStreamResult.Cancelled
                if (probe.eligible) {
                    val segResult = downloadSegmented(
                        probe = probe,
                        headers = headers,
                        partFile = partFile,
                        segMetaFile = segMetaFile,
                        control = control,
                        metrics = metrics,
                        onProgress = onProgress
                    )
                    if (segResult != null) {
                        return segResult
                    }
                    // Null signals clean fallback to single-stream (e.g. If-Range mismatch / HTTP 200)
                    partFile.delete()
                    segMetaFile.delete()
                }
            }
        }

        return downloadSingleStreamWithFailover(
            urls = urls,
            headers = headers,
            partFile = partFile,
            expectedSize = expectedSize,
            control = control,
            metrics = metrics,
            onProgress = onProgress
        )
    }

    private suspend fun probeRangeOrStreamDirect(
        url: String,
        headers: Map<String, String>,
        partFile: File,
        expectedSize: Long?,
        control: DownloadControlHandle,
        metrics: TransferMetricsCollector,
        onProgress: (DownloadProgress) -> Unit
    ): RangeProbeResult {
        val reqBuilder = buildBaseRequest(url, headers, metrics)
            .header("Range", "bytes=0-0")

        val t0 = System.nanoTime()
        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val latencyMs = nsToMs(System.nanoTime() - t0)
                if (resp.code == 200) {
                    // Server ignored Range and already sent the full body — stream directly with 0 wasted requests!
                    hostHealthTracker.recordSuccess(url, latencyMs)
                    val body = resp.body ?: return RangeProbeResult(eligible = false)
                    val totalBytes = body.contentLength().takeIf { it >= 0L } ?: expectedSize
                    val parentDir = partFile.parentFile ?: File(".")
                    if (totalBytes != null && totalBytes > 0L && parentDir.usableSpace < totalBytes + minFreeSpaceBufferBytes) {
                        return RangeProbeResult(
                            eligible = false,
                            directStreamResult = SingleStreamResult.InsufficientStorage(
                                requiredBytes = totalBytes + minFreeSpaceBufferBytes,
                                availableBytes = parentDir.usableSpace
                            )
                        )
                    }
                    val buf = ByteArray(131_072)
                    var downloaded = 0L
                    var lastReportTime = System.nanoTime()
                    var windowBytes = 0L
                    var smoothedSpeed = 0.0
                    val input = body.byteStream()
                    FileOutputStream(partFile, false).use { fos ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            if (control.isCancelled) {
                                return RangeProbeResult(eligible = false, directStreamResult = SingleStreamResult.Cancelled)
                            }
                            if (control.isPaused) {
                                return RangeProbeResult(eligible = false, directStreamResult = SingleStreamResult.Paused(downloaded, totalBytes))
                            }
                            val n = input.read(buf)
                            if (n == -1) break
                            fos.write(buf, 0, n)
                            downloaded += n
                            windowBytes += n
                            val now = System.nanoTime()
                            val elapsedNs = now - lastReportTime
                            if (elapsedNs >= 250_000_000L) {
                                val instSpeed = windowBytes.toDouble() / (elapsedNs / 1_000_000_000.0)
                                smoothedSpeed = if (smoothedSpeed == 0.0) instSpeed else smoothedSpeed * 0.6 + instSpeed * 0.4
                                val speedLong = smoothedSpeed.toLong().coerceAtLeast(0L)
                                val eta = if (totalBytes != null && speedLong > 0L) ((totalBytes - downloaded).coerceAtLeast(0L)) / speedLong else null
                                onProgress(DownloadProgress(downloaded, totalBytes, speedLong, eta))
                                lastReportTime = now
                                windowBytes = 0L
                            }
                        }
                        fos.flush()
                    }
                    if (totalBytes != null && totalBytes > 0L && downloaded < totalBytes) {
                        return RangeProbeResult(eligible = false)
                    }
                    onProgress(DownloadProgress(downloaded, totalBytes ?: downloaded, smoothedSpeed.toLong(), 0L))
                    return RangeProbeResult(
                        eligible = false,
                        directStreamResult = SingleStreamResult.Success(
                            fileSizeBytes = downloaded,
                            usedUrl = resp.request.url.toString(),
                            etag = resp.header("ETag"),
                            lastModified = resp.header("Last-Modified"),
                            segmentCount = 1,
                            transferMs = nsToMs(System.nanoTime() - t0)
                        )
                    )
                }

                if (resp.code != 206) {
                    if (resp.code == 429 || resp.code == 503 || resp.code >= 500) {
                        hostHealthTracker.recordFailure(url, resp.code, parseRetryAfterSeconds(resp.header("Retry-After")))
                    }
                    return RangeProbeResult(eligible = false)
                }

                hostHealthTracker.recordSuccess(url, latencyMs)
                val contentRange = resp.header("Content-Range")
                val totalBytes = parseTotalFromContentRange(contentRange) ?: return RangeProbeResult(eligible = false)
                if (totalBytes < segmentedMinSizeBytes) {
                    return RangeProbeResult(eligible = false)
                }

                val etag = resp.header("ETag")?.trim()?.takeIf { it.isNotBlank() }
                val strongEtag = etag?.takeIf { !it.startsWith("W/", ignoreCase = true) }
                val lastModified = resp.header("Last-Modified")?.trim()?.takeIf { it.isNotBlank() }
                val validator = strongEtag ?: lastModified ?: return RangeProbeResult(eligible = false)

                RangeProbeResult(
                    eligible = true,
                    resolvedUrl = resp.request.url.toString(),
                    totalBytes = totalBytes,
                    validator = validator,
                    etag = strongEtag,
                    lastModified = lastModified
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            hostHealthTracker.recordFailure(url)
            RangeProbeResult(eligible = false)
        }
    }

    /**
     * Returns null when server stops honoring Range or resource version changes (If-Range -> 200),
     * signaling caller to cleanly reset and fall back to single-stream download.
     */
    private suspend fun downloadSegmented(
        probe: RangeProbeResult,
        headers: Map<String, String>,
        partFile: File,
        segMetaFile: File,
        control: DownloadControlHandle,
        metrics: TransferMetricsCollector,
        onProgress: (DownloadProgress) -> Unit
    ): SingleStreamResult? {
        val totalBytes = probe.totalBytes
        val parentDir = partFile.parentFile ?: File(".")
        val existingState = loadSegmentState(segMetaFile)
        val canResume = existingState != null &&
            existingState.totalBytes == totalBytes &&
            existingState.validator == probe.validator &&
            partFile.exists() &&
            partFile.length() == totalBytes &&
            existingState.segments.isNotEmpty()

        val initialSegments = if (canResume) {
            existingState!!.segments
        } else {
            if (parentDir.usableSpace < totalBytes + minFreeSpaceBufferBytes) {
                return SingleStreamResult.InsufficientStorage(
                    requiredBytes = totalBytes + minFreeSpaceBufferBytes,
                    availableBytes = parentDir.usableSpace
                )
            }
            partFile.delete()
            segMetaFile.delete()
            RandomAccessFile(partFile, "rw").use { it.setLength(totalBytes) }

            val targetCount = computeSegmentCount(totalBytes, maxSegmentsPerFile.coerceIn(2, 4))
            val chunkSize = totalBytes / targetCount.toLong()
            val list = (0 until targetCount).map { idx ->
                val start = idx.toLong() * chunkSize
                val end = if (idx == targetCount - 1) totalBytes - 1L else (start + chunkSize - 1L)
                SegmentProgressState(index = idx, start = start, end = end, position = start)
            }
            saveSegmentState(segMetaFile, SegmentedDownloadState(totalBytes, probe.validator, list))
            list
        }

        val segCount = initialSegments.size
        val positions = Array(segCount) { i -> AtomicLong(initialSegments[i].position) }
        val totalDownloaded = AtomicLong(initialSegments.sumOf { (it.position - it.start).coerceAtLeast(0L) })
        val fallbackToSingle = AtomicBoolean(false)
        val totalRetryCount = AtomicInteger(0)
        val totalRetryWaitMs = AtomicLong(0L)
        val transferStartNs = System.nanoTime()

        val reportLock = Any()
        var lastReportNs = transferStartNs
        var lastReportedBytes = totalDownloaded.get()
        var smoothedSpeed = 0.0
        var lastMetaSaveNs = transferStartNs

        fun reportProgressIfDue(force: Boolean = false) {
            synchronized(reportLock) {
                val now = System.nanoTime()
                val elapsedNs = now - lastReportNs
                if (!force && elapsedNs < 250_000_000L) return
                val curBytes = totalDownloaded.get()
                val deltaBytes = (curBytes - lastReportedBytes).coerceAtLeast(0L)
                if (elapsedNs > 0L) {
                    val instSpeed = deltaBytes.toDouble() / (elapsedNs / 1_000_000_000.0)
                    smoothedSpeed = if (smoothedSpeed == 0.0) instSpeed else smoothedSpeed * 0.6 + instSpeed * 0.4
                }
                val speedLong = smoothedSpeed.toLong().coerceAtLeast(0L)
                val eta = if (speedLong > 0L) ((totalBytes - curBytes).coerceAtLeast(0L)) / speedLong else null
                onProgress(
                    DownloadProgress(
                        downloadedBytes = curBytes,
                        totalBytes = totalBytes,
                        speedBytesPerSec = speedLong,
                        etaSeconds = eta,
                        phase = DownloadPhase.DOWNLOADING,
                        activeSegments = segCount
                    )
                )
                lastReportNs = now
                lastReportedBytes = curBytes

                if (force || (now - lastMetaSaveNs) >= 1_000_000_000L) {
                    val snapshot = initialSegments.mapIndexed { idx, s ->
                        s.copy(position = positions[idx].get())
                    }
                    saveSegmentState(segMetaFile, SegmentedDownloadState(totalBytes, probe.validator, snapshot))
                    lastMetaSaveNs = now
                }
            }
        }

        val raf = RandomAccessFile(partFile, "rw")
        val channel = raf.channel
        try {
            val workerErrors = coroutineScope {
                initialSegments.mapIndexed { idx, seg ->
                    async(Dispatchers.IO) {
                        var attempt = 0
                        while (positions[idx].get() <= seg.end) {
                            currentCoroutineContext().ensureActive()
                            if (control.isCancelled || control.isPaused || fallbackToSingle.get()) return@async null

                            awaitAdaptiveThrottle(control)
                            if (control.isCancelled || control.isPaused || fallbackToSingle.get()) return@async null

                            val segStart = positions[idx].get()
                            if (segStart > seg.end) break

                            var shouldRetry = false
                            var retryWaitSec: Long? = null
                            var lastErr: String? = null

                            globalSegmentStreamSemaphore.withPermit {
                                val req = buildBaseRequest(probe.resolvedUrl, headers, metrics)
                                    .header("Range", "bytes=$segStart-${seg.end}")
                                    .header("If-Range", probe.validator)
                                    .build()
                                val t0 = System.nanoTime()
                                try {
                                    httpClient.newCall(req).execute().use { resp ->
                                        val latMs = nsToMs(System.nanoTime() - t0)
                                        when {
                                            resp.code == 200 -> {
                                                // If-Range failed (file changed!) or server dropped Range -> clean single-stream fallback
                                                fallbackToSingle.set(true)
                                                return@withPermit
                                            }
                                            resp.code == 416 -> {
                                                fallbackToSingle.set(true)
                                                return@withPermit
                                            }
                                            resp.code == 429 || resp.code == 503 -> {
                                                val ra = parseRetryAfterSeconds(resp.header("Retry-After"))
                                                retryWaitSec = ra
                                                hostHealthTracker.recordFailure(probe.resolvedUrl, resp.code, ra)
                                                bumpAdaptiveThrottle(ra ?: 2L)
                                                shouldRetry = true
                                                lastErr = "Segment $idx HTTP ${resp.code}"
                                                return@withPermit
                                            }
                                            resp.code != 206 -> {
                                                hostHealthTracker.recordFailure(probe.resolvedUrl, resp.code)
                                                shouldRetry = true
                                                lastErr = "Segment $idx HTTP ${resp.code}"
                                                return@withPermit
                                            }
                                        }

                                        // Verify Content-Range bounds and strong ETag match before writing a single byte!
                                        val parsedRange = parseContentRangeBounds(resp.header("Content-Range"))
                                        if (parsedRange == null || parsedRange.first != segStart || parsedRange.third != totalBytes) {
                                            fallbackToSingle.set(true)
                                            return@withPermit
                                        }
                                        val respEtag = resp.header("ETag")?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("W/", ignoreCase = true) }
                                        if (probe.etag != null && respEtag != null && respEtag != probe.etag) {
                                            fallbackToSingle.set(true)
                                            return@withPermit
                                        }

                                        hostHealthTracker.recordSuccess(probe.resolvedUrl, latMs)
                                        val body = resp.body ?: run {
                                            shouldRetry = true
                                            lastErr = "Empty segment body"
                                            return@withPermit
                                        }

                                        val buf = ByteArray(131_072)
                                        val input = body.byteStream()
                                        var pos = segStart
                                        val maxEndExclusive = seg.end + 1L
                                        while (pos < maxEndExclusive) {
                                            currentCoroutineContext().ensureActive()
                                            if (control.isCancelled || control.isPaused || fallbackToSingle.get()) return@withPermit
                                            val remaining = (maxEndExclusive - pos).coerceAtMost(buf.size.toLong()).toInt()
                                            val n = input.read(buf, 0, remaining)
                                            if (n == -1) break
                                            var written = 0
                                            val bb = ByteBuffer.wrap(buf, 0, n)
                                            while (bb.hasRemaining()) {
                                                val w = channel.write(bb, pos + written)
                                                written += w
                                            }
                                            pos += n.toLong()
                                            positions[idx].set(pos)
                                            totalDownloaded.addAndGet(n.toLong())
                                            reportProgressIfDue(false)
                                        }

                                        if (pos <= seg.end && !control.isCancelled && !control.isPaused && !fallbackToSingle.get()) {
                                            shouldRetry = true
                                            lastErr = "Segment $idx truncated at $pos/${seg.end + 1}"
                                        }
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: IOException) {
                                    if (control.isCancelled || control.isPaused || fallbackToSingle.get()) return@withPermit
                                    hostHealthTracker.recordFailure(probe.resolvedUrl)
                                    shouldRetry = true
                                    lastErr = "Segment $idx IO: ${e.message}"
                                }
                            }

                            if (shouldRetry) {
                                attempt++
                                totalRetryCount.incrementAndGet()
                                if (attempt > maxRetries) {
                                    fallbackToSingle.set(true)
                                    return@async lastErr ?: "Segment $idx retries exhausted"
                                }
                                val waitMs = computeBackoffMs(attempt, retryWaitSec)
                                totalRetryWaitMs.addAndGet(waitMs)
                                delay(waitMs)
                            }
                        }
                        null
                    }
                }.awaitAll()
            }

            reportProgressIfDue(true)

            if (control.isCancelled) {
                partFile.delete()
                segMetaFile.delete()
                return SingleStreamResult.Cancelled
            }
            if (control.isPaused) {
                return SingleStreamResult.Paused(totalDownloaded.get(), totalBytes)
            }
            if (fallbackToSingle.get() || workerErrors.any { it != null }) {
                return null
            }

            // Final strict completeness check across every segment
            val allComplete = initialSegments.indices.all { idx ->
                positions[idx].get() == initialSegments[idx].end + 1L
            }
            if (!allComplete || partFile.length() != totalBytes) {
                return null
            }

            segMetaFile.delete()
            return SingleStreamResult.Success(
                fileSizeBytes = totalBytes,
                usedUrl = probe.resolvedUrl,
                etag = probe.etag,
                lastModified = probe.lastModified,
                segmentCount = segCount,
                transferMs = nsToMs(System.nanoTime() - transferStartNs),
                retryWaitMs = totalRetryWaitMs.get(),
                retryCount = totalRetryCount.get()
            )
        } finally {
            runCatching { channel.force(false) }
            runCatching { raf.close() }
        }
    }

    /**
     * Mirror-first round-robin failover: tries all healthy mirrors once in Round 0 before
     * incurring any backoff delay or retrying a dead edge, immediately updating [hostHealthTracker]
     * so subsequent items in a batch skip unhealthy mirrors on their very first request.
     */
    private suspend fun downloadSingleStreamWithFailover(
        urls: List<String>,
        headers: Map<String, String>,
        partFile: File,
        expectedSize: Long?,
        control: DownloadControlHandle,
        metrics: TransferMetricsCollector,
        onProgress: (DownloadProgress) -> Unit
    ): SingleStreamResult {
        val transferStartNs = System.nanoTime()
        var totalRetryWaitMs = 0L
        var retryCount = 0
        var lastError: SingleStreamResult.Failed? = null

        for (round in 0..maxRetries) {
            val orderedUrls = hostHealthTracker.orderCandidateUrls(urls)
            if (orderedUrls.isEmpty()) break

            for (url in orderedUrls) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return SingleStreamResult.Cancelled
                if (control.isPaused) return SingleStreamResult.Paused(partFile.length(), expectedSize)

                awaitAdaptiveThrottle(control)
                if (control.isCancelled) return SingleStreamResult.Cancelled
                if (control.isPaused) return SingleStreamResult.Paused(partFile.length(), expectedSize)

                val res = downloadSingleAttempt(url, headers, partFile, expectedSize, control, metrics, onProgress)
                when (res) {
                    is SingleStreamResult.Success -> return res.copy(
                        transferMs = nsToMs(System.nanoTime() - transferStartNs),
                        retryWaitMs = totalRetryWaitMs,
                        retryCount = retryCount
                    )
                    is SingleStreamResult.Paused,
                    is SingleStreamResult.Cancelled,
                    is SingleStreamResult.InsufficientStorage -> return res

                    is SingleStreamResult.Failed -> {
                        lastError = res
                        retryCount++
                        // Immediately record failure so next mirror or next batch item skips this host
                        hostHealthTracker.recordFailure(url, res.httpStatus, res.retryAfterSec)
                        if (res.httpStatus == 429 || res.httpStatus == 503) {
                            bumpAdaptiveThrottle(res.retryAfterSec ?: 2L)
                        }
                    }
                }
            }

            if (round < maxRetries) {
                val waitMs = computeBackoffMs(round + 1, lastError?.retryAfterSec)
                totalRetryWaitMs += waitMs
                delay(waitMs)
            }
        }

        val finalFail = lastError ?: SingleStreamResult.Failed("All download URLs failed")
        return finalFail.copy(
            transferMs = nsToMs(System.nanoTime() - transferStartNs),
            retryWaitMs = totalRetryWaitMs,
            retryCount = retryCount
        )
    }

    private suspend fun downloadSingleAttempt(
        url: String,
        headers: Map<String, String>,
        partFile: File,
        expectedSize: Long?,
        control: DownloadControlHandle,
        metrics: TransferMetricsCollector,
        onProgress: (DownloadProgress) -> Unit
    ): SingleStreamResult {
        val singleMetaFile = singleMetaFileFor(partFile)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val savedMeta = if (existingBytes > 0L) loadSingleResumeMeta(singleMetaFile) else null
        val reqBuilder = buildBaseRequest(url, headers, metrics)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
            // Version-safe single-stream resume: protect against stitching mismatched versions after sleep/URL refresh!
            savedMeta?.validator?.takeIf { it.isNotBlank() }?.let { validator ->
                reqBuilder.header("If-Range", validator)
            }
        }

        val attemptStartNs = System.nanoTime()
        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val headerLatencyMs = nsToMs(System.nanoTime() - attemptStartNs)
                if (resp.code == 416 && existingBytes > 0L) {
                    val serverTotal = parseTotalFromContentRange(resp.header("Content-Range"))
                    if (serverTotal != null && serverTotal == existingBytes) {
                        hostHealthTracker.recordSuccess(url, headerLatencyMs)
                        return SingleStreamResult.Success(
                            fileSizeBytes = existingBytes,
                            usedUrl = resp.request.url.toString(),
                            etag = resp.header("ETag"),
                            lastModified = resp.header("Last-Modified")
                        )
                    }
                    partFile.delete()
                    singleMetaFile.delete()
                    return SingleStreamResult.Failed(
                        reason = "HTTP 416 Range mismatch; resetting partial file",
                        httpStatus = 416,
                        errorCategory = "HTTP_416"
                    )
                }

                if (resp.code == 429 || resp.code == 503) {
                    val ra = parseRetryAfterSeconds(resp.header("Retry-After"))
                    return SingleStreamResult.Failed(
                        reason = "Server rate-limited or busy (HTTP ${resp.code})",
                        httpStatus = resp.code,
                        retryAfterSec = ra,
                        errorCategory = "HTTP_${resp.code}"
                    )
                }

                if (resp.code != 200 && resp.code != 206) {
                    return SingleStreamResult.Failed(
                        reason = "Server returned HTTP ${resp.code}",
                        httpStatus = resp.code,
                        errorCategory = "HTTP_${resp.code}"
                    )
                }

                hostHealthTracker.recordSuccess(url, headerLatencyMs)

                val respStrongEtag = resp.header("ETag")?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("W/", ignoreCase = true) }
                val respLastModified = resp.header("Last-Modified")?.trim()?.takeIf { it.isNotBlank() }
                val respValidator = respStrongEtag ?: respLastModified

                // Validate Content-Range start offset & validator consistency before appending a single byte!
                val contentRangeBounds = parseContentRangeBounds(resp.header("Content-Range"))
                val rangeStartMatches = contentRangeBounds == null || contentRangeBounds.first == existingBytes
                val validatorMatches = savedMeta == null || respValidator == null || respValidator == savedMeta.validator
                val isResuming = resp.code == 206 && existingBytes > 0L && rangeStartMatches && validatorMatches
                if (resp.code == 206 && existingBytes > 0L && (!rangeStartMatches || !validatorMatches)) {
                    // Server returned mismatched range/version — refuse to stitch, reset cleanly!
                    partFile.delete()
                    singleMetaFile.delete()
                    return SingleStreamResult.Failed(
                        reason = "Resume version/range mismatch; resetting partial file",
                        httpStatus = 206,
                        errorCategory = "RANGE_VERSION_MISMATCH"
                    )
                }

                val body = resp.body ?: return SingleStreamResult.Failed("Empty response body", errorCategory = "EMPTY_BODY")
                val bodyLength = body.contentLength().takeIf { it >= 0L }

                val totalBytes: Long? = when {
                    isResuming -> {
                        parseTotalFromContentRange(resp.header("Content-Range"))
                            ?: bodyLength?.let { existingBytes + it }
                            ?: expectedSize
                    }
                    else -> bodyLength ?: expectedSize
                }

                if (respValidator != null) {
                    saveSingleResumeMeta(
                        singleMetaFile,
                        SingleStreamResumeMeta(
                            totalBytes = totalBytes,
                            validator = respValidator,
                            url = resp.request.url.toString()
                        )
                    )
                } else if (!isResuming) {
                    singleMetaFile.delete()
                }

                val remaining = if (totalBytes != null) {
                    (totalBytes - (if (isResuming) existingBytes else 0L)).coerceAtLeast(0L)
                } else 0L
                val parentDir = partFile.parentFile ?: File(".")
                if (remaining > 0L && parentDir.usableSpace < remaining + minFreeSpaceBufferBytes) {
                    return SingleStreamResult.InsufficientStorage(
                        requiredBytes = remaining + minFreeSpaceBufferBytes,
                        availableBytes = parentDir.usableSpace
                    )
                }

                var downloaded = if (isResuming) existingBytes else 0L
                val buffer = ByteArray(131_072)
                var lastReportTime = System.nanoTime()
                var windowBytes = 0L
                var smoothedSpeed = 0.0

                val input = body.byteStream()
                val outStream = if (isResuming) {
                    val raf = RandomAccessFile(partFile, "rw")
                    raf.seek(existingBytes)
                    raf
                } else {
                    null
                }

                try {
                    if (outStream != null) {
                        outStream.use { raf ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (control.isCancelled) return SingleStreamResult.Cancelled
                                if (control.isPaused) return SingleStreamResult.Paused(downloaded, totalBytes)

                                val n = input.read(buffer)
                                if (n == -1) break
                                raf.write(buffer, 0, n)
                                downloaded += n
                                windowBytes += n

                                val now = System.nanoTime()
                                val elapsedNs = now - lastReportTime
                                if (elapsedNs >= 250_000_000L) {
                                    val instSpeed = windowBytes.toDouble() / (elapsedNs / 1_000_000_000.0)
                                    smoothedSpeed = if (smoothedSpeed == 0.0) instSpeed else smoothedSpeed * 0.6 + instSpeed * 0.4
                                    val speedLong = smoothedSpeed.toLong().coerceAtLeast(0L)
                                    val eta = if (totalBytes != null && speedLong > 0L) {
                                        ((totalBytes - downloaded).coerceAtLeast(0L)) / speedLong
                                    } else null
                                    onProgress(DownloadProgress(downloaded, totalBytes, speedLong, eta))
                                    lastReportTime = now
                                    windowBytes = 0L
                                }
                            }
                        }
                    } else {
                        FileOutputStream(partFile, false).use { fos ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (control.isCancelled) return SingleStreamResult.Cancelled
                                if (control.isPaused) return SingleStreamResult.Paused(downloaded, totalBytes)

                                val n = input.read(buffer)
                                if (n == -1) break
                                fos.write(buffer, 0, n)
                                downloaded += n
                                windowBytes += n

                                val now = System.nanoTime()
                                val elapsedNs = now - lastReportTime
                                if (elapsedNs >= 250_000_000L) {
                                    val instSpeed = windowBytes.toDouble() / (elapsedNs / 1_000_000_000.0)
                                    smoothedSpeed = if (smoothedSpeed == 0.0) instSpeed else smoothedSpeed * 0.6 + instSpeed * 0.4
                                    val speedLong = smoothedSpeed.toLong().coerceAtLeast(0L)
                                    val eta = if (totalBytes != null && speedLong > 0L) {
                                        ((totalBytes - downloaded).coerceAtLeast(0L)) / speedLong
                                    } else null
                                    onProgress(DownloadProgress(downloaded, totalBytes, speedLong, eta))
                                    lastReportTime = now
                                    windowBytes = 0L
                                }
                            }
                            fos.flush()
                        }
                    }
                } catch (ce: CancellationException) {
                    if (control.isCancelled) return SingleStreamResult.Cancelled
                    if (control.isPaused) return SingleStreamResult.Paused(downloaded, totalBytes)
                    throw ce
                }

                if (totalBytes != null && totalBytes > 0L && downloaded < totalBytes) {
                    return SingleStreamResult.Failed(
                        reason = "Incomplete download: received $downloaded of $totalBytes bytes (resumable)",
                        errorCategory = "TRUNCATED_STREAM"
                    )
                }

                onProgress(DownloadProgress(downloaded, totalBytes ?: downloaded, smoothedSpeed.toLong(), 0L))
                SingleStreamResult.Success(
                    fileSizeBytes = downloaded,
                    usedUrl = resp.request.url.toString(),
                    etag = resp.header("ETag"),
                    lastModified = resp.header("Last-Modified")
                )
            }
        } catch (e: IOException) {
            if (control.isCancelled) SingleStreamResult.Cancelled
            else if (control.isPaused) SingleStreamResult.Paused(partFile.length(), expectedSize)
            else SingleStreamResult.Failed(
                reason = "Network error: ${e.message}",
                cause = e,
                errorCategory = e::class.simpleName ?: "IO_ERROR"
            )
        }
    }

    private fun buildBaseRequest(
        url: String,
        headers: Map<String, String>,
        metrics: TransferMetricsCollector
    ): Request.Builder {
        val reqBuilder = Request.Builder()
            .url(url)
            .get()
            .tag(TransferMetricsCollector::class.java, metrics)
        var hasUa = false
        headers.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
            reqBuilder.header(k, v)
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
        }
        return reqBuilder
    }

    private fun bumpAdaptiveThrottle(seconds: Long) {
        val clampedSec = seconds.coerceIn(1L, 15L)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(clampedSec)
        adaptiveThrottleUntilNanos.accumulateAndGet(deadline) { prev, next -> max(prev, next) }
    }

    private suspend fun awaitAdaptiveThrottle(control: DownloadControlHandle) {
        val now = System.nanoTime()
        val until = adaptiveThrottleUntilNanos.get()
        if (until > now && !control.isCancelled && !control.isPaused) {
            val waitMs = TimeUnit.NANOSECONDS.toMillis(until - now).coerceAtMost(15_000L)
            if (waitMs > 0L) delay(waitMs)
        }
    }

    private fun computeBackoffMs(attempt: Int, retryAfterSec: Long?): Long {
        if (retryAfterSec != null && retryAfterSec > 0L) {
            return (retryAfterSec.coerceIn(1L, 30L) * 1000L)
        }
        val baseMs = min(8_000L, 600L * (1L shl (attempt - 1).coerceIn(0, 4)))
        val jitter = Random.nextDouble(0.8, 1.2)
        return (baseMs * jitter).toLong().coerceAtLeast(250L)
    }

    private fun segmentMetaFileFor(partFile: File): File = File(partFile.parentFile, "${partFile.name}.segmeta.json")

    private fun singleMetaFileFor(partFile: File): File = File(partFile.parentFile, "${partFile.name}.partmeta.json")

    private fun loadSingleResumeMeta(file: File): SingleStreamResumeMeta? {
        if (!file.exists()) return null
        return runCatching { segJson.decodeFromString<SingleStreamResumeMeta>(file.readText()) }.getOrNull()
    }

    private fun saveSingleResumeMeta(file: File, meta: SingleStreamResumeMeta) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(segJson.encodeToString(meta))
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun loadSegmentState(file: File): SegmentedDownloadState? {
        if (!file.exists()) return null
        return runCatching { segJson.decodeFromString<SegmentedDownloadState>(file.readText()) }.getOrNull()
    }

    private fun saveSegmentState(file: File, state: SegmentedDownloadState) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(segJson.encodeToString(state))
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun buildTelemetry(
        wallStartNs: Long,
        netTransferMs: Long,
        retryWaitMs: Long,
        verifyMs: Long,
        packageOrComposeMs: Long = 0L,
        bytes: Long,
        retries: Int,
        segments: Int,
        metrics: TransferMetricsCollector,
        errorCategory: String? = null
    ): TransferTelemetrySummary {
        val totalWallMs = nsToMs(System.nanoTime() - wallStartNs).coerceAtLeast(1L)
        val throughput = if (bytes > 0L && totalWallMs > 0L) (bytes * 1000L) / totalWallMs else 0L
        val stages = buildList {
            if (netTransferMs > 0L) add(TransferStageTiming("DOWNLOADING", netTransferMs, bytes))
            if (retryWaitMs > 0L) add(TransferStageTiming("RETRY_BACKOFF", retryWaitMs))
            if (packageOrComposeMs > 0L) add(TransferStageTiming("MUXING", packageOrComposeMs))
            if (verifyMs > 0L) add(TransferStageTiming("VERIFYING", verifyMs, bytes))
        }
        return TransferTelemetrySummary(
            totalWallMs = totalWallMs,
            networkTransferMs = netTransferMs,
            dnsMs = metrics.dnsMs,
            connectMs = metrics.connectMs,
            tlsMs = metrics.tlsMs,
            ttfbMs = metrics.ttfbMs,
            retryWaitMs = retryWaitMs,
            verifyMs = verifyMs,
            packageOrComposeMs = packageOrComposeMs,
            bytesTransferred = bytes,
            effectiveThroughputBytesPerSec = throughput,
            requestCount = metrics.requestCount,
            retryCount = retries,
            segmentCount = segments,
            protocol = metrics.lastProtocol,
            httpStatuses = metrics.statusHistogram,
            errorCategory = errorCategory,
            stages = stages
        )
    }

    private fun nsToMs(ns: Long): Long = TimeUnit.NANOSECONDS.toMillis(ns.coerceAtLeast(0L))

    companion object {
        const val DEFAULT_CONCURRENCY = 4
        const val DEFAULT_SEGMENTED_MIN_SIZE_BYTES = 8L * 1024L * 1024L // 8 MiB
        const val DEFAULT_MAX_SEGMENTS_PER_FILE = 4
        private const val MAX_GLOBAL_SEGMENT_STREAMS = 8

        private val contentRangeRegex = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
        private val contentRangeTotalOnlyRegex = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)

        fun computeSegmentCount(totalBytes: Long, maxSegments: Int): Int {
            val cap = maxSegments.coerceIn(2, 4)
            return when {
                totalBytes >= 32L * 1024L * 1024L -> min(cap, 4)
                totalBytes >= 16L * 1024L * 1024L -> min(cap, 3)
                else -> min(cap, 2)
            }
        }

        fun parseTotalFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            contentRangeRegex.find(header)?.groupValues?.getOrNull(3)?.toLongOrNull()?.let { return it }
            return contentRangeTotalOnlyRegex.find(header)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }

        fun parseContentRangeBounds(header: String?): Triple<Long, Long, Long>? {
            if (header.isNullOrBlank()) return null
            val m = contentRangeRegex.find(header) ?: return null
            val start = m.groupValues[1].toLongOrNull() ?: return null
            val end = m.groupValues[2].toLongOrNull() ?: return null
            val total = m.groupValues[3].toLongOrNull() ?: return null
            return Triple(start, end, total)
        }

        fun parseRetryAfterSeconds(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            trimmed.toLongOrNull()?.let { return it.coerceIn(1L, 60L) }
            return runCatching {
                val target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                val deltaSec = target.toEpochSecond() - (System.currentTimeMillis() / 1000L)
                deltaSec.coerceIn(1L, 60L)
            }.getOrNull()
        }

        fun isExpiredMediaUrlHttpStatus(httpStatus: Int?): Boolean =
            httpStatus == 403 || httpStatus == 410

        /**
         * Classifies whether a download failure is transient/recoverable (safe to transition to
         * WAITING_FOR_NETWORK / WAITING_FOR_SYSTEM and resume later) vs permanent failure.
         */
        fun classifyRecoverability(
            httpStatus: Int?,
            cause: Throwable?,
            errorCategory: String
        ): Boolean {
            if (errorCategory == "INTEGRITY_FAILED" || errorCategory == "INSUFFICIENT_STORAGE") return false
            if (httpStatus != null) {
                return httpStatus == 408 || httpStatus == 429 || httpStatus in 500..599
            }
            if (cause is IOException) return true
            return errorCategory in setOf(
                "TRUNCATED_STREAM",
                "RANGE_VERSION_MISMATCH",
                "NETWORK_ERROR",
                "IO_ERROR",
                "SocketTimeoutException",
                "ConnectException",
                "UnknownHostException",
                "SSLException",
                "SSLHandshakeException",
                "SocketException",
                "EOFException",
                "StreamResetException",
                "ProtocolException"
            )
        }

        /**
         * Detects CDN resolution downgrade between the requested format and the actual
         * downloaded MP4 file so YuaDL never silently accepts a lower-resolution stream.
         */
        fun detectQualityMismatch(
            requested: MediaFormat,
            verified: ProbedMediaMetadata
        ): Pair<String, String>? {
            val expectedW = requested.effectiveWidth ?: return null
            val expectedH = requested.effectiveHeight ?: return null
            val actualW = verified.width ?: return null
            val actualH = verified.height ?: return null
            val expectedShort = minOf(expectedW, expectedH)
            val actualShort = minOf(actualW, actualH)
            return if (actualShort < expectedShort - 8) {
                "${expectedW}x${expectedH}" to "${actualW}x${actualH}"
            } else {
                null
            }
        }
    }
}
