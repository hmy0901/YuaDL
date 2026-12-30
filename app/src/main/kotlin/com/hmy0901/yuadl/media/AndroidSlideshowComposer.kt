package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.core.downloader.DownloadControlHandle
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.core.media.SlideshowPlanCalculator
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToLong

data class DeviceEncoderCapabilities(
    val hevcBest: EncoderConstraint?,
    val avcBest: EncoderConstraint?,
    val allScannedEncoders: List<String> = emptyList()
) {
    val supportsHevc: Boolean get() = hevcBest != null
    val supportsAvc: Boolean get() = avcBest != null

    fun pickFor(pref: SlideshowVideoCodecPreference): EncoderConstraint? = when (pref) {
        SlideshowVideoCodecPreference.HEVC -> hevcBest ?: avcBest
        SlideshowVideoCodecPreference.H264 -> avcBest ?: hevcBest
    }
}

sealed class SlideshowComposeResult {
    data class Success(
        val outputFile: File,
        val plan: SlideshowPlan,
        val audioIncluded: Boolean,
        val audioTranscoded: Boolean,
        val encoderName: String,
        val usedSurfacePath: Boolean,
        val diagnosticReport: String
    ) : SlideshowComposeResult()

    data object Cancelled : SlideshowComposeResult()

    data class EncoderUnsupported(
        val reason: String,
        val stage: String,
        val diagnosticReport: String
    ) : SlideshowComposeResult()

    data class Failed(
        val reason: String,
        val stage: String,
        val diagnosticReport: String,
        val cause: Throwable? = null
    ) : SlideshowComposeResult()
}

/**
 * Lightweight native Android slideshow composer built exclusively on Android framework
 * MediaCodec + EGL14/GLES2 Surface + MediaMuxer + MediaExtractor + BitmapFactory (zero FFmpeg APK bloat).
 *
 * Key beta.6 upgrades:
 * - Queries real MediaCodecInfo.VideoCapabilities (HEVC & H.264, skips `.secure` encoders)
 * - Primary path uses COLOR_FormatSurface + EGL14/GLES2 + EGLExt.eglPresentationTimeANDROID
 *   to eliminate vendor YUV420 NV12/UBWC stride bugs and accelerate 4K/2K encoding
 * - Single-pass muxing (Video + lossless AAC copy or MediaCodec AAC transcode) with dynamic buffer sizing
 * - Enforces strictly monotonic PTS, KEY_MAX_B_FRAMES=0, explicit SDR BT.709 tags, and sanitized Muxer flags
 * - Captures privacy-sanitized stage-by-stage diagnostic reports without requiring Root/ADB
 */
class AndroidSlideshowComposer {

    fun queryDeviceCapabilities(): DeviceEncoderCapabilities {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val hevcCandidates = mutableListOf<EncoderConstraint>()
        val avcCandidates = mutableListOf<EncoderConstraint>()
        val summaryLines = mutableListOf<String>()

        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            val nameLower = info.name.lowercase()
            // Never pick secure/DRM encoders for local file export
            if (nameLower.contains(".secure") || nameLower.contains("drm")) continue

            for (type in info.supportedTypes) {
                val isHevc = type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
                val isAvc = type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)
                if (!isHevc && !isAvc) continue

                val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                val vc = caps.videoCapabilities ?: continue
                val supportsSurface = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                val supportsYuv = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                if (!supportsSurface && !supportsYuv) continue

                val constraint = EncoderConstraint(
                    codecName = info.name,
                    mimeType = if (isHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC,
                    isHardwareAccelerated = info.isHardwareAccelerated && !info.isSoftwareOnly,
                    supportsSurfaceInput = supportsSurface,
                    supportsYuv420Flexible = supportsYuv,
                    minWidth = vc.supportedWidths.lower,
                    maxWidth = vc.supportedWidths.upper,
                    minHeight = vc.supportedHeights.lower,
                    maxHeight = vc.supportedHeights.upper,
                    widthAlignment = vc.widthAlignment.coerceAtLeast(2),
                    heightAlignment = vc.heightAlignment.coerceAtLeast(2),
                    minBitrateBps = vc.bitrateRange.lower,
                    maxBitrateBps = vc.bitrateRange.upper,
                    maxSupportedFps = vc.supportedFrameRates.upper.toDouble()
                )
                summaryLines += "${info.name} [$type] hw=${constraint.isHardwareAccelerated} surface=$supportsSurface yuv=$supportsYuv " +
                    "w=${constraint.minWidth}..${constraint.maxWidth} h=${constraint.minHeight}..${constraint.maxHeight} " +
                    "align=${constraint.widthAlignment}x${constraint.heightAlignment} br=${constraint.minBitrateBps}..${constraint.maxBitrateBps}"

                if (isHevc) hevcCandidates += constraint else avcCandidates += constraint
            }
        }

        val comparator = compareByDescending<EncoderConstraint> { it.isHardwareAccelerated }
            .thenByDescending { it.supportsSurfaceInput }
            .thenByDescending { it.maxWidth.toLong() * it.maxHeight.toLong() }
            .thenByDescending { it.maxBitrateBps }

        return DeviceEncoderCapabilities(
            hevcBest = hevcCandidates.sortedWith(comparator).firstOrNull(),
            avcBest = avcCandidates.sortedWith(comparator).firstOrNull(),
            allScannedEncoders = summaryLines
        )
    }

    fun findCompatibleEncoder(
        pref: SlideshowVideoCodecPreference,
        width: Int,
        height: Int,
        fps: Int
    ): EncoderConstraint? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val desiredMime = if (pref == SlideshowVideoCodecPreference.HEVC) {
            MediaFormat.MIMETYPE_VIDEO_HEVC
        } else {
            MediaFormat.MIMETYPE_VIDEO_AVC
        }

        fun scanForMime(targetMime: String): EncoderConstraint? {
            val matches = mutableListOf<EncoderConstraint>()
            for (info in list.codecInfos) {
                if (!info.isEncoder) continue
                val nameLower = info.name.lowercase()
                if (nameLower.contains(".secure") || nameLower.contains("drm")) continue
                if (info.supportedTypes.none { it.equals(targetMime, ignoreCase = true) }) continue
                val caps = runCatching { info.getCapabilitiesForType(targetMime) }.getOrNull() ?: continue
                val vc = caps.videoCapabilities ?: continue
                val supportsSurface = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                val supportsYuv = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                if (!supportsSurface && !supportsYuv) continue
                val sizeRateOk = runCatching { vc.areSizeAndRateSupported(width, height, fps.toDouble()) }.getOrDefault(false) ||
                    runCatching { vc.isSizeSupported(width, height) }.getOrDefault(false)
                if (!sizeRateOk) continue

                val maxFpsAtSize = runCatching { vc.getSupportedFrameRatesFor(width, height).upper }.getOrDefault(vc.supportedFrameRates.upper.toDouble())
                matches += EncoderConstraint(
                    codecName = info.name,
                    mimeType = targetMime,
                    isHardwareAccelerated = info.isHardwareAccelerated && !info.isSoftwareOnly,
                    supportsSurfaceInput = supportsSurface,
                    supportsYuv420Flexible = supportsYuv,
                    minWidth = vc.supportedWidths.lower,
                    maxWidth = vc.supportedWidths.upper,
                    minHeight = vc.supportedHeights.lower,
                    maxHeight = vc.supportedHeights.upper,
                    widthAlignment = vc.widthAlignment.coerceAtLeast(2),
                    heightAlignment = vc.heightAlignment.coerceAtLeast(2),
                    minBitrateBps = vc.bitrateRange.lower,
                    maxBitrateBps = vc.bitrateRange.upper,
                    maxSupportedFps = maxFpsAtSize
                )
            }
            return matches.sortedWith(
                compareByDescending<EncoderConstraint> { it.isHardwareAccelerated }
                    .thenByDescending { it.supportsSurfaceInput }
                    .thenByDescending { it.maxBitrateBps }
            ).firstOrNull()
        }

        return scanForMime(desiredMime)
    }

    suspend fun compose(
        photoFiles: List<File>,
        audioFile: File?,
        outputFile: File,
        options: SlideshowComposeOptions,
        control: DownloadControlHandle = DownloadControlHandle(),
        onProgress: (Int) -> Unit = {}
    ): SlideshowComposeResult = withContext(Dispatchers.IO) {
        val diag = DiagnosticRecorder()
        var currentStage = "INIT"
        val aacTempFile = File(outputFile.parentFile, "${outputFile.name}.aac.tmp")

        try {
            diag.kv("appVersion", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            diag.kv("device", "${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT}, ABI=${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"})")
            diag.kv("photoCount", photoFiles.size.toString())
            diag.kv("options", options.toString())

            if (photoFiles.isEmpty()) {
                return@withContext SlideshowComposeResult.Failed(
                    reason = "No photos provided for slideshow synthesis",
                    stage = currentStage,
                    diagnosticReport = diag.build("EMPTY_INPUT", null)
                )
            }

            // Stage 1: Inspect input photos (bounds + EXIF, zero pixel memory)
            currentStage = "ASSET_INSPECT"
            val exifRotatedCount = intArrayOf(0)
            val photoDims = photoFiles.mapIndexed { idx, file ->
                if (!file.exists() || file.length() < 12L) {
                    throw IllegalStateException("Photo #${idx + 1} missing or empty (${file.name})")
                }
                val (dim, orient) = readDisplayDimensionsWithExif(file)
                if (orient != ExifInterface.ORIENTATION_NORMAL && orient != ExifInterface.ORIENTATION_UNDEFINED) {
                    exifRotatedCount[0]++
                }
                dim
            }
            val minW = photoDims.minOf { it.width }
            val maxW = photoDims.maxOf { it.width }
            val minH = photoDims.minOf { it.height }
            val maxH = photoDims.maxOf { it.height }
            diag.kv("inputPhotoDims", "w=$minW..$maxW, h=$minH..$maxH, exifOriented=${exifRotatedCount[0]}")

            // Stage 2: Query real MediaCodec capabilities
            currentStage = "CAPABILITY_QUERY"
            val deviceCaps = queryDeviceCapabilities()
            diag.kv("availableEncoders", deviceCaps.allScannedEncoders.joinToString(" | ").ifBlank { "NONE" })

            val initialConstraint = deviceCaps.pickFor(options.videoCodec)
            if (initialConstraint == null) {
                return@withContext SlideshowComposeResult.EncoderUnsupported(
                    reason = "No compatible HEVC or H.264 MediaCodec encoder found on device",
                    stage = currentStage,
                    diagnosticReport = diag.build("ENCODER_UNSUPPORTED", null)
                )
            }

            // Stage 3: Build plan validated against encoder constraints
            currentStage = "PLAN_BUILD"
            val audioDurationMs = audioFile?.takeIf { it.exists() && it.length() > 64L }?.let { probeAudioDurationMs(it) }
            diag.kv("audioFile", if (audioFile != null && audioFile.exists()) "present size=${audioFile.length()} durMs=$audioDurationMs" else "none")

            val initialPlan = SlideshowPlanCalculator.buildPlan(photoDims, options, audioDurationMs, initialConstraint)
            // Re-verify exact (width, height, fps) support with VideoCapabilities.areSizeAndRateSupported
            val exactEncoder = findCompatibleEncoder(initialPlan.videoCodec, initialPlan.canvasWidth, initialPlan.canvasHeight, initialPlan.fps)
                ?: findCompatibleEncoder(SlideshowVideoCodecPreference.H264, initialPlan.canvasWidth, initialPlan.canvasHeight, initialPlan.fps)
                ?: initialConstraint
            val plan = SlideshowPlanCalculator.buildPlan(photoDims, options, audioDurationMs, exactEncoder)

            diag.kv("selectedEncoder", "${exactEncoder.codecName} (mime=${exactEncoder.mimeType}, hw=${exactEncoder.isHardwareAccelerated}, surface=${exactEncoder.supportsSurfaceInput}, yuv=${exactEncoder.supportsYuv420Flexible})")
            diag.kv("plan", "canvas=${plan.canvasWidth}x${plan.canvasHeight} fps=${plan.fps} videoBitrate=${plan.videoBitrateBps} totalMs=${plan.totalDurationMs} estBytes=${plan.estimatedFileSizeBytes} includeAudio=${plan.includeAudio} loops=${plan.audioLoopCount}")
            if (plan.adjustments.isNotEmpty()) {
                diag.kv("planAdjustments", plan.adjustments.joinToString("; ") { "${it.code}:${it.requested}->${it.actual}" })
            }

            // Stage 4: Check disk space (estimated output + 64 MB safety buffer)
            currentStage = "STORAGE_CHECK"
            val usableBytes = (outputFile.parentFile ?: outputFile).usableSpace
            val neededBytes = plan.estimatedFileSizeBytes + 64L * 1024L * 1024L
            diag.kv("storage", "usableBytes=$usableBytes estimatedNeededBytes=$neededBytes")
            if (usableBytes in 1 until neededBytes) {
                throw IllegalStateException("Insufficient storage: need ~${neededBytes / (1024 * 1024)} MB, available ${usableBytes / (1024 * 1024)} MB")
            }

            // Stage 5: Prepare audio BEFORE starting muxer (enables single-pass MP4 muxing!)
            currentStage = "AUDIO_PREPARE"
            var preparedAudio: PreparedAudio? = null
            if (plan.includeAudio && audioFile != null && audioFile.exists()) {
                preparedAudio = prepareAacAudio(audioFile, aacTempFile, plan.totalDurationMs, control, diag)
                if (control.isCancelled) return@withContext SlideshowComposeResult.Cancelled
                diag.kv("preparedAudio", preparedAudio?.let { "ok transcoded=${it.transcoded} format=${it.format}" } ?: "unavailable (falling back to silent)")
            }

            if (outputFile.exists()) outputFile.delete()

            // Stage 6: Single-pass Video Encode + Interleaved/Sequential Mux (Surface primary, ByteBuffer fallback)
            val useSurface = exactEncoder.supportsSurfaceInput
            diag.kv("encodeInputPath", if (useSurface) "EGL_SURFACE (COLOR_FormatSurface)" else "BYTE_BUFFER (COLOR_FormatYUV420Flexible)")

            val encodeStats = encodeAndMuxSinglePass(
                encoder = exactEncoder,
                photoFiles = photoFiles,
                plan = plan,
                preparedAudio = preparedAudio,
                outputMp4 = outputFile,
                useSurfaceInput = useSurface,
                control = control,
                diag = diag,
                onStage = { currentStage = it },
                onProgress = onProgress
            )

            if (control.isCancelled) {
                outputFile.delete()
                return@withContext SlideshowComposeResult.Cancelled
            }

            diag.kv("encodeStats", encodeStats)
            onProgress(100)
            SlideshowComposeResult.Success(
                outputFile = outputFile,
                plan = plan,
                audioIncluded = preparedAudio != null,
                audioTranscoded = preparedAudio?.transcoded == true,
                encoderName = exactEncoder.codecName,
                usedSurfacePath = useSurface,
                diagnosticReport = diag.build("SUCCESS", null)
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            outputFile.delete()
            SlideshowComposeResult.Cancelled
        } catch (e: Exception) {
            outputFile.delete()
            val detail = "${e::class.simpleName}: ${e.message ?: "no message"}"
            SlideshowComposeResult.Failed(
                reason = "[$currentStage] $detail",
                stage = currentStage,
                diagnosticReport = diag.build(currentStage, e),
                cause = e
            )
        } finally {
            aacTempFile.delete()
        }
    }

    private data class PreparedAudio(
        val file: File,
        val trackIndex: Int,
        val format: MediaFormat,
        val transcoded: Boolean
    )

    private suspend fun encodeAndMuxSinglePass(
        encoder: EncoderConstraint,
        photoFiles: List<File>,
        plan: SlideshowPlan,
        preparedAudio: PreparedAudio?,
        outputMp4: File,
        useSurfaceInput: Boolean,
        control: DownloadControlHandle,
        diag: DiagnosticRecorder,
        onStage: (String) -> Unit,
        onProgress: (Int) -> Unit
    ): String {
        val width = plan.canvasWidth
        val height = plan.canvasHeight
        val fps = plan.fps
        val colorFormat = if (useSurfaceInput) {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        } else {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        }

        val format = MediaFormat.createVideoFormat(encoder.mimeType, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
            setInteger(MediaFormat.KEY_BIT_RATE, plan.videoBitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // Honest SDR BT.709 signaling (never fake HDR or 10-bit)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            // Disable B-frames so presentation timestamps stay strictly monotonic in MediaMuxer
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        diag.kv("configuredVideoFormat", format.toString())

        onStage("ENCODER_CREATE")
        val codec = MediaCodec.createByCodecName(encoder.codecName)
        var inputSurface: android.view.Surface? = null
        var eglRenderer: EglSurfaceRenderer? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var lastVideoPtsUs = -1L
        var videoSamplesWritten = 0L
        var audioSamplesWritten = 0L
        var lastAudioPtsUs = -1L
        var activePhotoIdx = -1

        val canvasBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val argbPixels = if (!useSurfaceInput) IntArray(width * height) else null

        try {
            onStage("ENCODER_CONFIGURE")
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (cfgErr: Exception) {
                // Retry once without optional keys (some vendor codecs reject KEY_MAX_B_FRAMES or color keys)
                diag.kv("configureRetryNote", "Initial configure failed (${cfgErr::class.simpleName}: ${cfgErr.message}); retrying minimal SDR MediaFormat")
                val minimalFormat = MediaFormat.createVideoFormat(encoder.mimeType, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                    setInteger(MediaFormat.KEY_BIT_RATE, plan.videoBitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                diag.kv("configuredVideoFormatMinimal", minimalFormat.toString())
                codec.configure(minimalFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }

            if (useSurfaceInput) {
                onStage("EGL_SURFACE_INIT")
                inputSurface = codec.createInputSurface()
                eglRenderer = EglSurfaceRenderer(inputSurface, width, height).apply { init() }
            }

            onStage("ENCODER_START")
            codec.start()

            onStage("MUXER_CREATE")
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val bufferInfo = MediaCodec.BufferInfo()
            val writeInfo = MediaCodec.BufferInfo()
            val frameDurationUs = 1_000_000L / fps
            val totalFrames = max(1L, ((plan.totalDurationMs * fps) / 1000.0).roundToLong())
            var emittedFrames = 0L

            fun drainEncoder(endOfStream: Boolean) {
                val timeoutUs = if (endOfStream) 10_000L else 0L
                var emptyEosPolls = 0
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                            emptyEosPolls++
                            if (emptyEosPolls > 500) return // 5s safety cap against stalled encoder EOS
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                onStage("MUXER_ADD_TRACK")
                                val outFmt = codec.outputFormat
                                diag.kv("encoderOutputFormat", outFmt.toString())
                                videoTrackIndex = muxer!!.addTrack(outFmt)
                                if (preparedAudio != null) {
                                    audioTrackIndex = muxer!!.addTrack(preparedAudio.format)
                                }
                                diag.kv("muxerTracks", "video=$videoTrackIndex audio=$audioTrackIndex")
                                onStage("MUXER_START")
                                muxer!!.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            emptyEosPolls = 0
                            val outBuf = codec.getOutputBuffer(outIdx)
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            if (outBuf != null && !isConfig && bufferInfo.size > 0 && muxerStarted) {
                                onStage("MUXER_WRITE_VIDEO")
                                val safePts = if (bufferInfo.presentationTimeUs <= lastVideoPtsUs) {
                                    lastVideoPtsUs + frameDurationUs
                                } else {
                                    bufferInfo.presentationTimeUs
                                }
                                val safeFlags = if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                                } else {
                                    0
                                }
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                writeInfo.set(bufferInfo.offset, bufferInfo.size, safePts, safeFlags)
                                muxer!!.writeSampleData(videoTrackIndex, outBuf, writeInfo)
                                lastVideoPtsUs = safePts
                                videoSamplesWritten++
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (isEos) return
                        }
                    }
                }
            }

            // Encode every photo in exact original order
            onStage("FRAME_RENDER_ENCODE")
            for (segment in plan.segments) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return "cancelled"

                activePhotoIdx = segment.photoIndex
                val photoFile = photoFiles[segment.photoIndex]
                val decoded = decodeOrientedBitmapSampled(
                    file = photoFile,
                    reqW = segment.destRect.width,
                    reqH = segment.destRect.height
                )
                canvas.drawColor(Color.BLACK)
                if (decoded != null) {
                    val dst = Rect(segment.destRect.left, segment.destRect.top, segment.destRect.right, segment.destRect.bottom)
                    canvas.drawBitmap(decoded, null, dst, drawPaint)
                    decoded.recycle()
                }

                val segmentFrames = max(1, ((segment.durationMs * fps) / 1000.0).roundToLong().toInt())

                if (useSurfaceInput) {
                    eglRenderer!!.uploadBitmapTexture(canvasBitmap)
                    for (f in 0 until segmentFrames) {
                        currentCoroutineContext().ensureActive()
                        if (control.isCancelled) return "cancelled"

                        drainEncoder(false)
                        val ptsUs = emittedFrames * frameDurationUs
                        eglRenderer.renderFrame(ptsUs)
                        emittedFrames++
                        drainEncoder(false)
                        onProgress(((emittedFrames * 88L) / totalFrames).toInt().coerceIn(1, 88))
                    }
                } else {
                    canvasBitmap.getPixels(argbPixels!!, 0, width, 0, 0, width, height)
                    val (yPlane, uPlane, vPlane) = SlideshowPlanCalculator.argbToI420(argbPixels, width, height)
                    for (f in 0 until segmentFrames) {
                        currentCoroutineContext().ensureActive()
                        if (control.isCancelled) return "cancelled"

                        var inputIdx = -1
                        while (inputIdx < 0) {
                            drainEncoder(false)
                            inputIdx = codec.dequeueInputBuffer(10_000L)
                        }
                        val ptsUs = emittedFrames * frameDurationUs
                        val queuedSize = fillYuvInputBufferSafe(codec, inputIdx, yPlane, uPlane, vPlane, width, height)
                        codec.queueInputBuffer(inputIdx, 0, queuedSize, ptsUs, 0)
                        emittedFrames++
                        drainEncoder(false)
                        onProgress(((emittedFrames * 88L) / totalFrames).toInt().coerceIn(1, 88))
                    }
                }
            }

            // Signal End-Of-Stream
            onStage("ENCODER_EOS")
            if (useSurfaceInput) {
                codec.signalEndOfInputStream()
            } else {
                var eosIdx = -1
                while (eosIdx < 0) {
                    drainEncoder(false)
                    eosIdx = codec.dequeueInputBuffer(10_000L)
                }
                codec.queueInputBuffer(eosIdx, 0, 0, emittedFrames * frameDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainEncoder(true)

            // Write audio samples directly into the SAME muxer before stopping (no duplicate video pass!)
            if (preparedAudio != null && muxerStarted && audioTrackIndex >= 0) {
                onStage("AUDIO_MUX")
                val (aCount, aLastPts) = writeLoopedAudioTrack(
                    preparedAudio = preparedAudio,
                    muxer = muxer!!,
                    audioTrackDst = audioTrackIndex,
                    targetDurationUs = plan.totalDurationMs * 1000L,
                    control = control
                )
                audioSamplesWritten = aCount
                lastAudioPtsUs = aLastPts
                onProgress(96)
            }

            onStage("MUXER_STOP")
            if (muxerStarted) {
                muxer!!.stop()
                muxerStarted = false
            }

            return "videoSamples=$videoSamplesWritten lastVideoPtsUs=$lastVideoPtsUs audioSamples=$audioSamplesWritten lastAudioPtsUs=$lastAudioPtsUs"
        } catch (e: Exception) {
            diag.kv("failureContext", "activePhotoIndex=$activePhotoIdx videoSamples=$videoSamplesWritten lastVideoPtsUs=$lastVideoPtsUs audioSamples=$audioSamplesWritten lastAudioPtsUs=$lastAudioPtsUs muxerStarted=$muxerStarted videoTrack=$videoTrackIndex audioTrack=$audioTrackIndex")
            throw e
        } finally {
            canvasBitmap.recycle()
            runCatching { eglRenderer?.release() }
            runCatching { inputSurface?.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /**
     * Safe ByteBuffer fallback when COLOR_FormatSurface is unavailable:
     * reads inputBuffer capacity safely, writes via MediaImage honoring hardware strides,
     * closes Image cleanly, and queues exact valid size (never exceeding buffer capacity).
     */
    private fun fillYuvInputBufferSafe(
        codec: MediaCodec,
        inputIdx: Int,
        yPlane: ByteArray,
        uPlane: ByteArray,
        vPlane: ByteArray,
        width: Int,
        height: Int
    ): Int {
        val rawSize = (width * height * 3) / 2
        val inputImage = runCatching { codec.getInputImage(inputIdx) }.getOrNull()
        if (inputImage != null) {
            try {
                writeI420ToMediaImageBounded(inputImage, yPlane, uPlane, vPlane, width, height)
                val yStride = inputImage.planes[0].rowStride
                // Use exact plane capacity/limit from Y+UV planes safely
                val yBytes = inputImage.planes[0].buffer.capacity()
                val uvBytes = inputImage.planes[1].buffer.capacity()
                return max(rawSize, minOf(yBytes + uvBytes, yStride * height * 3 / 2))
            } finally {
                runCatching { inputImage.close() }
            }
        }
        val buf = codec.getInputBuffer(inputIdx) ?: return rawSize
        buf.clear()
        val toWrite = minOf(buf.capacity(), rawSize)
        if (toWrite >= rawSize) {
            buf.put(yPlane)
            buf.put(uPlane)
            buf.put(vPlane)
        }
        return toWrite
    }

    private fun writeI420ToMediaImageBounded(
        image: Image,
        yPlane: ByteArray,
        uPlane: ByteArray,
        vPlane: ByteArray,
        width: Int,
        height: Int
    ) {
        val planes = image.planes
        writePlaneBounded(planes[0], yPlane, width, height)
        writePlaneBounded(planes[1], uPlane, width / 2, height / 2)
        writePlaneBounded(planes[2], vPlane, width / 2, height / 2)
    }

    private fun writePlaneBounded(plane: Image.Plane, src: ByteArray, planeWidth: Int, planeHeight: Int) {
        val buf = plane.buffer
        val limit = buf.capacity()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (pixelStride == 1 && rowStride == planeWidth && planeWidth * planeHeight <= limit) {
            buf.clear()
            buf.put(src, 0, planeWidth * planeHeight)
            return
        }
        for (row in 0 until planeHeight) {
            val srcOff = row * planeWidth
            val dstRowOff = row * rowStride
            if (pixelStride == 1) {
                val safeLen = minOf(planeWidth, (limit - dstRowOff).coerceAtLeast(0))
                if (safeLen <= 0) break
                buf.position(dstRowOff)
                buf.put(src, srcOff, safeLen)
            } else {
                for (col in 0 until planeWidth) {
                    val idx = dstRowOff + col * pixelStride
                    if (idx >= limit) break
                    buf.put(idx, src[srcOff + col])
                }
            }
        }
    }

    private suspend fun prepareAacAudio(
        audioFile: File,
        tempAacOut: File,
        maxDurationMs: Long,
        control: DownloadControlHandle,
        diag: DiagnosticRecorder
    ): PreparedAudio? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(audioFile.absolutePath)
            val audioTrackIdx = findTrackByPrefix(extractor, "audio/")
            if (audioTrackIdx < 0) return null
            val audioFmt = extractor.getTrackFormat(audioTrackIdx)
            val mime = audioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            diag.kv("sourceAudioFormat", audioFmt.toString())

            if (mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true) && audioFmt.containsKey("csd-0")) {
                return PreparedAudio(file = audioFile, trackIndex = audioTrackIdx, format = audioFmt, transcoded = false)
            }

            // Transcode MP3/OGG/AAC-without-csd0 into clean AAC LC M4A
            val transcoded = transcodeAudioToAacM4a(audioFile, audioTrackIdx, audioFmt, tempAacOut, maxDurationMs, control)
                ?: return null
            val outExt = MediaExtractor()
            try {
                outExt.setDataSource(transcoded.absolutePath)
                val outIdx = findTrackByPrefix(outExt, "audio/")
                if (outIdx < 0) return null
                return PreparedAudio(file = transcoded, trackIndex = outIdx, format = outExt.getTrackFormat(outIdx), transcoded = true)
            } finally {
                runCatching { outExt.release() }
            }
        } catch (e: Exception) {
            diag.kv("audioPrepareError", "${e::class.simpleName}: ${e.message}")
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun writeLoopedAudioTrack(
        preparedAudio: PreparedAudio,
        muxer: MediaMuxer,
        audioTrackDst: Int,
        targetDurationUs: Long,
        control: DownloadControlHandle
    ): Pair<Long, Long> {
        val audioExt = MediaExtractor()
        try {
            audioExt.setDataSource(preparedAudio.file.absolutePath)
            audioExt.selectTrack(preparedAudio.trackIndex)

            val maxInput = runCatching { preparedAudio.format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(256 * 1024)
            var buffer = ByteBuffer.allocateDirect(max(256 * 1024, maxInput))
            val info = MediaCodec.BufferInfo()
            val sampleRate = runCatching { preparedAudio.format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44100).coerceAtLeast(8000)
            val aacFrameDurUs = (1024L * 1_000_000L) / sampleRate

            var loopOffsetUs = 0L
            var lastAudioPtsUs = -1L
            var writtenCount = 0L
            var loops = 0

            while (loopOffsetUs < targetDurationUs && loops < 100 && !control.isCancelled) {
                audioExt.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                var passMaxPts = 0L
                var wroteAny = false
                while (!control.isCancelled) {
                    val sampleSize = audioExt.sampleSize
                    if (sampleSize > buffer.capacity()) {
                        buffer = ByteBuffer.allocateDirect(minOf(sampleSize.toInt() + 65536, 4 * 1024 * 1024))
                    }
                    buffer.clear()
                    val n = audioExt.readSampleData(buffer, 0)
                    if (n < 0) break
                    val rawPts = audioExt.sampleTime.coerceAtLeast(0L)
                    val outPts = loopOffsetUs + rawPts
                    if (outPts >= targetDurationUs) {
                        loopOffsetUs = targetDurationUs
                        break
                    }
                    if (outPts <= lastAudioPtsUs) {
                        audioExt.advance()
                        continue
                    }
                    info.set(0, n, outPts, 0)
                    buffer.position(0)
                    buffer.limit(n)
                    muxer.writeSampleData(audioTrackDst, buffer, info)
                    lastAudioPtsUs = outPts
                    passMaxPts = max(passMaxPts, rawPts)
                    writtenCount++
                    wroteAny = true
                    audioExt.advance()
                }
                if (!wroteAny) break
                loopOffsetUs += passMaxPts + aacFrameDurUs
                loops++
            }
            return writtenCount to lastAudioPtsUs
        } finally {
            runCatching { audioExt.release() }
        }
    }

    private suspend fun transcodeAudioToAacM4a(
        inputFile: File,
        trackIndex: Int,
        inputFormat: MediaFormat,
        outputM4a: File,
        maxDurationMs: Long,
        control: DownloadControlHandle
    ): File? {
        val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
        val sampleRate = runCatching { inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44100)
        val channels = runCatching { inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2)

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            extractor.setDataSource(inputFile.absolutePath)
            extractor.selectTrack(trackIndex)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            if (outputM4a.exists()) outputM4a.delete()
            muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var outAudioTrack = -1
            var lastEncPts = -1L

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val safeInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            val maxUs = (maxDurationMs + 1000L) * 1000L

            while (!encoderDone) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return null

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        val pts = extractor.sampleTime
                        if (sampleSize < 0 || pts > maxUs) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000L)
                    if (outIdx >= 0) {
                        val decBuf = decoder.getOutputBuffer(outIdx)
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (decBuf != null && decInfo.size > 0) {
                            decBuf.position(decInfo.offset)
                            decBuf.limit(decInfo.offset + decInfo.size)
                            val pcm = ByteArray(decInfo.size)
                            decBuf.get(pcm)
                            var written = 0
                            while (written < pcm.size) {
                                val encInIdx = encoder.dequeueInputBuffer(10_000L)
                                if (encInIdx >= 0) {
                                    val encBuf = encoder.getInputBuffer(encInIdx)!!
                                    encBuf.clear()
                                    val chunk = minOf(encBuf.remaining(), pcm.size - written)
                                    encBuf.put(pcm, written, chunk)
                                    encoder.queueInputBuffer(encInIdx, 0, chunk, decInfo.presentationTimeUs, 0)
                                    written += chunk
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos) {
                            decoderDone = true
                            val encInIdx = encoder.dequeueInputBuffer(10_000L)
                            if (encInIdx >= 0) {
                                encoder.queueInputBuffer(encInIdx, 0, 0, decInfo.presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                        }
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 5_000L)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            outAudioTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(encOutIdx)
                        val isCfg = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isEos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outBuf != null && !isCfg && encInfo.size > 0 && muxerStarted) {
                            val pts = if (encInfo.presentationTimeUs <= lastEncPts) lastEncPts + 1L else encInfo.presentationTimeUs
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            safeInfo.set(encInfo.offset, encInfo.size, pts, 0)
                            muxer.writeSampleData(outAudioTrack, outBuf, safeInfo)
                            lastEncPts = pts
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if (isEos) encoderDone = true
                    }
                }
            }
            return if (outputM4a.exists() && outputM4a.length() > 64L) outputM4a else null
        } catch (_: Exception) {
            outputM4a.delete()
            return null
        } finally {
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readDisplayDimensionsWithExif(file: File): Pair<PhotoDimension, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val rawW = opts.outWidth.coerceAtLeast(1)
        val rawH = opts.outHeight.coerceAtLeast(1)
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val dim = if (orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        ) {
            PhotoDimension(rawH, rawW)
        } else {
            PhotoDimension(rawW, rawH)
        }
        return dim to orientation
    }

    private fun decodeOrientedBitmapSampled(file: File, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val rotated90 = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val effectiveReqW = if (rotated90) reqH else reqW
        val effectiveReqH = if (rotated90) reqW else reqH

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = SlideshowPlanCalculator.computeInSampleSize(bounds.outWidth, bounds.outHeight, effectiveReqW, effectiveReqH)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.preScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.preScale(-1f, 1f) }
            else -> return raw
        }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun probeAudioDurationMs(file: File): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val idx = findTrackByPrefix(extractor, "audio/")
            if (idx < 0) return null
            val fmt = extractor.getTrackFormat(idx)
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).takeIf { it > 0L }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun findTrackByPrefix(extractor: MediaExtractor, prefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private class DiagnosticRecorder {
        private val entries = mutableListOf<Pair<String, String>>()

        fun kv(key: String, value: String) {
            entries += key to value
        }

        fun build(finalStage: String, error: Throwable?): String {
            val sb = StringBuilder()
            sb.appendLine("=== YuaDL Local Slideshow Diagnostic Report ===")
            sb.appendLine("finalStage: $finalStage")
            for ((k, v) in entries) {
                sb.appendLine("$k: $v")
            }
            if (error != null) {
                sb.appendLine("--- Exception ---")
                sb.appendLine("class: ${error::class.java.name}")
                sb.appendLine("message: ${error.message}")
                var cause = error.cause
                var depth = 0
                while (cause != null && depth < 5) {
                    sb.appendLine("cause[$depth]: ${cause::class.java.name}: ${cause.message}")
                    cause = cause.cause
                    depth++
                }
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                sb.appendLine("--- StackTrace ---")
                sb.appendLine(sw.toString().lineSequence().take(40).joinToString("\n"))
            }
            return DiagnosticsSanitizer.sanitize(sb.toString())
        }
    }
}
