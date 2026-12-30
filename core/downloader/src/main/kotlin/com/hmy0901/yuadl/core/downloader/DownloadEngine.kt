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
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val phase: DownloadPhase = DownloadPhase.DOWNLOADING
) {
    val fraction: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { (downloadedBytes.toDouble() / it.toDouble()).toFloat().coerceIn(0f, 1f) }
}

enum class DownloadPhase {
    DOWNLOADING,
    MUXING,
    VERIFYING
}

sealed class DownloadResult {
    data class Completed(
        val outputFile: File,
        val fileSizeBytes: Long,
        val verifiedMetadata: ProbedMediaMetadata
    ) : DownloadResult()

    data class QualityMismatchDetected(
        val outputFile: File,
        val fileSizeBytes: Long,
        val expectedResolution: String,
        val actualResolution: String,
        val verifiedMetadata: ProbedMediaMetadata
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
        val cause: Throwable? = null
    ) : DownloadResult()
}

sealed class ImageDownloadResult {
    data class Completed(
        val outputFile: File,
        val fileSizeBytes: Long,
        val verifiedImage: ProbedImageMetadata,
        val usedUrl: String = ""
    ) : ImageDownloadResult()

    data class Paused(val tempFile: File, val downloadedBytes: Long, val totalBytes: Long?) : ImageDownloadResult()
    data class Cancelled(val message: String = "Download cancelled") : ImageDownloadResult()
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : ImageDownloadResult()
    data class Failed(val reason: String, val recoverableTempFile: File? = null, val cause: Throwable? = null) : ImageDownloadResult()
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

/**
 * Streaming download engine supporting >4GB files (64-bit offsets), HTTP Range resume
 * (including CDNs that omit Accept-Ranges yet return 206), backup URL failover,
 * concurrency limits, disk space protection, lossless stream-copy muxing with temp recovery,
 * and post-download media integrity verification.
 */
class DownloadEngine(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDownloadClient(),
    private val mediaInspector: MediaInspector = DefaultMediaInspector(httpClient),
    private val muxer: LosslessStreamMuxer = UnsupportedJvmMuxer(),
    maxConcurrentDownloads: Int = 3,
    private val minFreeSpaceBufferBytes: Long = 64L * 1024L * 1024L,
    private val maxRetries: Int = 3
) {
    @Volatile
    private var concurrencySemaphore = Semaphore(maxConcurrentDownloads.coerceIn(1, 8))

    fun updateConcurrency(maxConcurrent: Int) {
        concurrencySemaphore = Semaphore(maxConcurrent.coerceIn(1, 8))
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
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            // Disk space guard before starting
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
                    onProgress = onProgress
                )
            }

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val urls = buildList {
                add(format.videoUrl)
                addAll(format.backupUrls)
            }.distinct()

            val streamResult = downloadSingleStreamWithFailover(
                urls = urls,
                headers = format.httpHeaders,
                partFile = partFile,
                expectedSize = format.effectiveFileSizeBytes,
                control = control,
                onProgress = onProgress
            )

            when (streamResult) {
                is SingleStreamResult.Paused -> return@withContext DownloadResult.Paused(
                    partFile, streamResult.downloadedBytes, streamResult.totalBytes
                )
                is SingleStreamResult.Cancelled -> {
                    partFile.delete()
                    return@withContext DownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> return@withContext DownloadResult.InsufficientStorage(
                    streamResult.requiredBytes, streamResult.availableBytes
                )
                is SingleStreamResult.Failed -> return@withContext DownloadResult.Failed(
                    reason = streamResult.reason,
                    recoverableTempFile = partFile.takeIf { it.exists() && it.length() > 0 },
                    cause = streamResult.cause
                )
                is SingleStreamResult.Success -> {
                    onProgress(
                        DownloadProgress(
                            downloadedBytes = streamResult.fileSizeBytes,
                            totalBytes = streamResult.fileSizeBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = 0L,
                            phase = DownloadPhase.VERIFYING
                        )
                    )
                    val verified = if (verifyIntegrity) {
                        mediaInspector.inspectLocalFile(partFile)
                    } else {
                        ProbedMediaMetadata(fileSizeBytes = streamResult.fileSizeBytes, isIntegrityValid = true)
                    }

                    if (verifyIntegrity && !verified.isIntegrityValid) {
                        return@withContext DownloadResult.Failed(
                            reason = "Media integrity verification failed: ${verified.integrityDetails ?: "corrupt container"}",
                            recoverableTempFile = partFile
                        )
                    }

                    if (destinationFile.exists()) destinationFile.delete()
                    if (!partFile.renameTo(destinationFile)) {
                        partFile.copyTo(destinationFile, overwrite = true)
                        partFile.delete()
                    }
                    val finalMeta = verified.copy(fileSizeBytes = destinationFile.length())
                    if (verifyIntegrity) {
                        detectQualityMismatch(format, finalMeta)?.let { (expectedRes, actualRes) ->
                            return@withContext DownloadResult.QualityMismatchDetected(
                                outputFile = destinationFile,
                                fileSizeBytes = destinationFile.length(),
                                expectedResolution = expectedRes,
                                actualResolution = actualRes,
                                verifiedMetadata = finalMeta
                            )
                        }
                    }
                    DownloadResult.Completed(
                        outputFile = destinationFile,
                        fileSizeBytes = destinationFile.length(),
                        verifiedMetadata = finalMeta
                    )
                }
            }
        }
    }

    /**
     * Downloads a single photo asset verbatim (zero re-encoding, zero resizing) with CDN mirror failover
     * and verifies real image header + trailer integrity via [MediaInspector.inspectLocalImage].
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
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val streamResult = downloadSingleStreamWithFailover(
                urls = urls.distinct(),
                headers = headers,
                partFile = partFile,
                expectedSize = expectedSize,
                control = control,
                onProgress = onProgress
            )
            when (streamResult) {
                is SingleStreamResult.Paused -> ImageDownloadResult.Paused(partFile, streamResult.downloadedBytes, streamResult.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    partFile.delete()
                    ImageDownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> ImageDownloadResult.InsufficientStorage(
                    streamResult.requiredBytes, streamResult.availableBytes
                )
                is SingleStreamResult.Failed -> ImageDownloadResult.Failed(
                    reason = streamResult.reason,
                    recoverableTempFile = partFile.takeIf { it.exists() && it.length() > 0 },
                    cause = streamResult.cause
                )
                is SingleStreamResult.Success -> {
                    onProgress(DownloadProgress(streamResult.fileSizeBytes, streamResult.fileSizeBytes, 0L, 0L, DownloadPhase.VERIFYING))
                    val verified = if (verifyIntegrity) {
                        mediaInspector.inspectLocalImage(partFile)
                    } else {
                        ProbedImageMetadata(fileSizeBytes = streamResult.fileSizeBytes, isIntegrityValid = true)
                    }
                    if (verifyIntegrity && !verified.isIntegrityValid) {
                        partFile.delete()
                        return@withContext ImageDownloadResult.Failed(
                            reason = "Image integrity verification failed: ${verified.integrityDetails ?: "corrupt image"}"
                        )
                    }
                    if (destinationFile.exists()) destinationFile.delete()
                    if (!partFile.renameTo(destinationFile)) {
                        partFile.copyTo(destinationFile, overwrite = true)
                        partFile.delete()
                    }
                    ImageDownloadResult.Completed(
                        outputFile = destinationFile,
                        fileSizeBytes = destinationFile.length(),
                        verifiedImage = verified.copy(fileSizeBytes = destinationFile.length()),
                        usedUrl = streamResult.usedUrl
                    )
                }
            }
        }
    }

    /**
     * Downloads a standalone audio track verbatim (M4A/MP3/AAC/OGG) with mirror failover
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
            tempDir.mkdirs()
            destinationFile.parentFile?.mkdirs()

            val partFile = File(tempDir, "${destinationFile.name}.yuadl.part")
            val streamResult = downloadSingleStreamWithFailover(
                urls = urls.distinct(),
                headers = headers,
                partFile = partFile,
                expectedSize = expectedSize,
                control = control,
                onProgress = onProgress
            )
            when (streamResult) {
                is SingleStreamResult.Paused -> DownloadResult.Paused(partFile, streamResult.downloadedBytes, streamResult.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    partFile.delete()
                    DownloadResult.Cancelled()
                }
                is SingleStreamResult.InsufficientStorage -> DownloadResult.InsufficientStorage(
                    streamResult.requiredBytes, streamResult.availableBytes
                )
                is SingleStreamResult.Failed -> DownloadResult.Failed(
                    reason = streamResult.reason,
                    recoverableTempFile = partFile.takeIf { it.exists() && it.length() > 0 },
                    cause = streamResult.cause
                )
                is SingleStreamResult.Success -> {
                    onProgress(DownloadProgress(streamResult.fileSizeBytes, streamResult.fileSizeBytes, 0L, 0L, DownloadPhase.VERIFYING))
                    val verified = if (verifyIntegrity) {
                        mediaInspector.inspectLocalAudio(partFile)
                    } else {
                        ProbedMediaMetadata(fileSizeBytes = streamResult.fileSizeBytes, hasAudioTrack = true, isIntegrityValid = true)
                    }
                    if (verifyIntegrity && !verified.isIntegrityValid) {
                        return@withContext DownloadResult.Failed(
                            reason = "Media integrity verification failed: ${verified.integrityDetails ?: "corrupt audio"}",
                            recoverableTempFile = partFile
                        )
                    }
                    if (destinationFile.exists()) destinationFile.delete()
                    if (!partFile.renameTo(destinationFile)) {
                        partFile.copyTo(destinationFile, overwrite = true)
                        partFile.delete()
                    }
                    DownloadResult.Completed(
                        outputFile = destinationFile,
                        fileSizeBytes = destinationFile.length(),
                        verifiedMetadata = verified.copy(fileSizeBytes = destinationFile.length())
                    )
                }
            }
        }
    }

    private suspend fun downloadAndRemuxSeparateAv(
        format: MediaFormat,
        destinationFile: File,
        tempDir: File,
        control: DownloadControlHandle,
        verifyIntegrity: Boolean,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult {
        val videoPart = File(tempDir, "${destinationFile.name}.video.part")
        val audioPart = File(tempDir, "${destinationFile.name}.audio.part")

        val videoRes = downloadSingleStreamWithFailover(
            urls = listOf(format.videoUrl) + format.backupUrls,
            headers = format.httpHeaders,
            partFile = videoPart,
            expectedSize = null,
            control = control,
            onProgress = onProgress
        )
        if (videoRes !is SingleStreamResult.Success) {
            return when (videoRes) {
                is SingleStreamResult.Paused -> DownloadResult.Paused(videoPart, videoRes.downloadedBytes, videoRes.totalBytes)
                is SingleStreamResult.Cancelled -> {
                    videoPart.delete(); audioPart.delete()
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

        val muxTempOut = File(tempDir, "${destinationFile.name}.mux.tmp")
        if (muxTempOut.exists()) muxTempOut.delete()

        when (val muxResult = muxer.remuxLossless(videoPart, audioPart, muxTempOut)) {
            is MuxResult.Failure -> {
                muxTempOut.delete()
                // CRITICAL: Preserve videoPart & audioPart intact for recovery!
                return DownloadResult.MuxFailedRecoverable(
                    videoTempFile = videoPart,
                    audioTempFile = audioPart,
                    reason = muxResult.reason
                )
            }
            is MuxResult.Success -> {
                onProgress(DownloadProgress(muxTempOut.length(), muxTempOut.length(), 0L, 0L, DownloadPhase.VERIFYING))
                val verified = if (verifyIntegrity) {
                    mediaInspector.inspectLocalFile(muxTempOut)
                } else {
                    ProbedMediaMetadata(fileSizeBytes = muxTempOut.length(), isIntegrityValid = true)
                }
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
                val finalMeta = verified.copy(fileSizeBytes = destinationFile.length())
                if (verifyIntegrity) {
                    detectQualityMismatch(format, finalMeta)?.let { (expectedRes, actualRes) ->
                        return DownloadResult.QualityMismatchDetected(
                            outputFile = destinationFile,
                            fileSizeBytes = destinationFile.length(),
                            expectedResolution = expectedRes,
                            actualResolution = actualRes,
                            verifiedMetadata = finalMeta
                        )
                    }
                }
                return DownloadResult.Completed(
                    outputFile = destinationFile,
                    fileSizeBytes = destinationFile.length(),
                    verifiedMetadata = finalMeta
                )
            }
        }
    }

    private sealed class SingleStreamResult {
        data class Success(val fileSizeBytes: Long, val usedUrl: String = "") : SingleStreamResult()
        data class Paused(val downloadedBytes: Long, val totalBytes: Long?) : SingleStreamResult()
        data object Cancelled : SingleStreamResult()
        data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : SingleStreamResult()
        data class Failed(val reason: String, val cause: Throwable? = null) : SingleStreamResult()
    }

    private suspend fun downloadSingleStreamWithFailover(
        urls: List<String>,
        headers: Map<String, String>,
        partFile: File,
        expectedSize: Long?,
        control: DownloadControlHandle,
        onProgress: (DownloadProgress) -> Unit
    ): SingleStreamResult {
        var lastError: SingleStreamResult.Failed? = null
        for (url in urls) {
            var attempt = 0
            while (attempt <= maxRetries) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return SingleStreamResult.Cancelled
                if (control.isPaused) return SingleStreamResult.Paused(partFile.length(), expectedSize)

                val res = downloadSingleAttempt(url, headers, partFile, expectedSize, control, onProgress)
                when (res) {
                    is SingleStreamResult.Success,
                    is SingleStreamResult.Paused,
                    is SingleStreamResult.Cancelled,
                    is SingleStreamResult.InsufficientStorage -> return res

                    is SingleStreamResult.Failed -> {
                        lastError = res
                        attempt++
                        if (attempt <= maxRetries) {
                            delay(minOf(8000L, 1000L * (1L shl (attempt - 1))))
                        }
                    }
                }
            }
        }
        return lastError ?: SingleStreamResult.Failed("All download URLs failed")
    }

    private suspend fun downloadSingleAttempt(
        url: String,
        headers: Map<String, String>,
        partFile: File,
        expectedSize: Long?,
        control: DownloadControlHandle,
        onProgress: (DownloadProgress) -> Unit
    ): SingleStreamResult {
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val reqBuilder = Request.Builder().url(url).get()
        var hasUa = false
        headers.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
            reqBuilder.header(k, v)
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
        }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                // 416 Range Not Satisfiable may happen if file is already 100% downloaded
                if (resp.code == 416 && existingBytes > 0L) {
                    val contentRange = resp.header("Content-Range")
                    val serverTotal = contentRange?.substringAfter('/')?.toLongOrNull()
                    if (serverTotal != null && serverTotal == existingBytes) {
                        return SingleStreamResult.Success(existingBytes)
                    }
                    // Otherwise reset part file and fail for retry
                    partFile.delete()
                    return SingleStreamResult.Failed("HTTP 416 Range mismatch; resetting partial file")
                }

                if (resp.code != 200 && resp.code != 206) {
                    return SingleStreamResult.Failed("Server returned HTTP ${resp.code}")
                }

                val isResuming = resp.code == 206 && existingBytes > 0L
                val body = resp.body ?: return SingleStreamResult.Failed("Empty response body")
                val bodyLength = body.contentLength().takeIf { it >= 0L }

                val totalBytes: Long? = when {
                    isResuming -> {
                        parseTotalFromContentRange(resp.header("Content-Range"))
                            ?: bodyLength?.let { existingBytes + it }
                            ?: expectedSize
                    }
                    else -> bodyLength ?: expectedSize
                }

                // Check disk space for remaining bytes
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
                val buffer = ByteArray(131_072) // 128 KB streaming buffer (safe for >4GB files)
                val windowStart = System.nanoTime()
                var lastReportTime = windowStart
                var windowBytes = 0L
                var smoothedSpeed = 0.0

                val input = body.byteStream()
                val outStream = if (isResuming) {
                    // Use RandomAccessFile seek to support >4GB offsets cleanly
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
                        "Incomplete download: received $downloaded of $totalBytes bytes (resumable)"
                    )
                }

                onProgress(DownloadProgress(downloaded, totalBytes ?: downloaded, smoothedSpeed.toLong(), 0L))
                SingleStreamResult.Success(downloaded, url)
            }
        } catch (e: IOException) {
            if (control.isCancelled) SingleStreamResult.Cancelled
            else if (control.isPaused) SingleStreamResult.Paused(partFile.length(), expectedSize)
            else SingleStreamResult.Failed("Network error: ${e.message}", e)
        }
    }

    companion object {
        private val contentRangeRegex = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

        fun parseTotalFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            return contentRangeRegex.find(header)?.groupValues?.getOrNull(1)?.toLongOrNull()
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
