package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.core.downloader.DownloadControlHandle
import com.hmy0901.yuadl.core.media.CanvasBlockInfo
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.GifFrameDecoder
import com.hmy0901.yuadl.core.media.GlSurfaceLimits
import com.hmy0901.yuadl.core.media.ImageHeaderParser
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SizeAndRateSupportChecker
import com.hmy0901.yuadl.core.media.SizeSupportCheckResult
import com.hmy0901.yuadl.core.media.SizeUnsupportedReason
import com.hmy0901.yuadl.core.media.SlideSourceKind
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.core.media.SlideshowPlanCalculator
import com.hmy0901.yuadl.core.media.SlideshowSegmentPlan
import com.hmy0901.yuadl.core.media.SourceRect
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import com.hmy0901.yuadl.core.model.MotionAssetType
import com.hmy0901.yuadl.core.model.MotionAudioPolicy
import com.hmy0901.yuadl.core.model.MotionSlideshowPolicy
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class DeviceEncoderCapabilities(
    val hevcBest: EncoderConstraint?,
    val avcBest: EncoderConstraint?,
    val glLimits: GlSurfaceLimits = GlSurfaceLimits(),
    val allScannedEncoders: List<String> = emptyList()
) {
    val supportsHevc: Boolean get() = hevcBest != null
    val supportsAvc: Boolean get() = avcBest != null

    fun pickFor(pref: SlideshowVideoCodecPreference): EncoderConstraint? = when (pref) {
        SlideshowVideoCodecPreference.HEVC -> hevcBest ?: avcBest
        SlideshowVideoCodecPreference.H264 -> avcBest ?: hevcBest
    }

    fun pickAlternateFor(pref: SlideshowVideoCodecPreference): EncoderConstraint? = when (pref) {
        SlideshowVideoCodecPreference.HEVC -> avcBest
        SlideshowVideoCodecPreference.H264 -> hevcBest
    }
}

data class RealEncoderProbeResult(
    val supported: Boolean,
    val codecName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateBps: Int,
    val usedMinimalFormat: Boolean = false,
    val stage: String = "OK",
    val detail: String = ""
)

data class SlideshowAssetInput(
    val stillFile: File,
    val motionVideoFile: File? = null,
    val motionType: MotionAssetType = MotionAssetType.STATIC_IMAGE,
    val sourceIndex: Int = 0
)

sealed class SlideshowComposeResult {
    data class Success(
        val outputFile: File,
        val plan: SlideshowPlan,
        val audioIncluded: Boolean,
        val audioTranscoded: Boolean,
        val encoderName: String,
        val usedSurfacePath: Boolean,
        val emittedVideoFrames: Long,
        val muxedVideoSamples: Long,
        val lastVideoPtsUs: Long,
        val lastAudioPtsUs: Long,
        val maxTilesPerPhoto: Int,
        val diagnosticReport: String,
        val renderedMotionSegments: Int = 0,
        val renderedMotionFrames: Long = 0L,
        val usedBicubicUpscaling: Boolean = false
    ) : SlideshowComposeResult()

    data object Cancelled : SlideshowComposeResult()

    data class EncoderUnsupported(
        val reason: String,
        val stage: String,
        val diagnosticReport: String
    ) : SlideshowComposeResult()

    data class CanvasUnsupported(
        val reason: String,
        val stage: String,
        val blockInfo: CanvasBlockInfo,
        val plan: SlideshowPlan,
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
 * Beta.7 upgrades:
 * - Preserves original photo 1:1 pixels on extended black canvas (no forced 4K cap or 3240 long-edge cap),
 *   rendering directly via tiled GL_TEXTURE_2D (GL_NEAREST + highp UV) without full-canvas Bitmap allocation.
 * - Dynamically queries VideoCapabilities (alignment, isSizeSupported, areSizeAndRateSupported, bitrateRange)
 *   + real EGL/GL limits (GL_MAX_TEXTURE_SIZE, GL_MAX_VIEWPORT_DIMS) + real MediaCodec configure/start probe.
 * - Never silently downscales unsupported 1:1 canvases and never bypasses hardware limits with software encoders;
 *   returns structured CanvasUnsupported with capability-verified candidates, scale ratio & pixel retention.
 * - Frame-exact segment scheduling + rational PTS ((frameIndex * 1_000_000L) / fps) + exact audio sync.
 */
class AndroidSlideshowComposer {

    private val realProbeCache = ConcurrentHashMap<String, RealEncoderProbeResult>()

    fun queryDeviceCapabilities(): DeviceEncoderCapabilities {
        val glLimits = EglSurfaceRenderer.probeDeviceGlLimits()
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val hevcCandidates = mutableListOf<EncoderConstraint>()
        val avcCandidates = mutableListOf<EncoderConstraint>()
        val summaryLines = mutableListOf<String>()

        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            val nameLower = info.name.lowercase()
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

                val isHw = info.isHardwareAccelerated && !info.isSoftwareOnly
                val constraint = EncoderConstraint(
                    codecName = info.name,
                    mimeType = if (isHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC,
                    isHardwareAccelerated = isHw,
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
                    maxSupportedFps = vc.supportedFrameRates.upper.toDouble(),
                    glLimits = glLimits
                )
                summaryLines += "${info.name} [$type] hw=$isHw surface=$supportsSurface yuv=$supportsYuv " +
                    "w=${constraint.minWidth}..${constraint.maxWidth} h=${constraint.minHeight}..${constraint.maxHeight} " +
                    "align=${constraint.widthAlignment}x${constraint.heightAlignment} " +
                    "fps=${vc.supportedFrameRates.lower}..${vc.supportedFrameRates.upper} " +
                    "br=${constraint.minBitrateBps}..${constraint.maxBitrateBps}"

                if (isHevc) hevcCandidates += constraint else avcCandidates += constraint
            }
        }

        // Prefer hardware encoders; NEVER bypass hardware limits by substituting high-power software encoders
        // when a hardware encoder exists for that codec.
        fun pickBest(candidates: List<EncoderConstraint>): EncoderConstraint? {
            val hwOnly = candidates.filter { it.isHardwareAccelerated }
            val pool = if (hwOnly.isNotEmpty()) hwOnly else candidates
            return pool.sortedWith(
                compareByDescending<EncoderConstraint> { it.supportsSurfaceInput }
                    .thenByDescending { it.maxWidth.toLong() * it.maxHeight.toLong() }
                    .thenByDescending { it.maxBitrateBps }
            ).firstOrNull()
        }

        return DeviceEncoderCapabilities(
            hevcBest = pickBest(hevcCandidates),
            avcBest = pickBest(avcCandidates),
            glLimits = glLimits,
            allScannedEncoders = summaryLines
        )
    }

    /**
     * Builds a real MediaCodecInfo.VideoCapabilities + EGL/GL limit checker for [constraint].
     * Uses real `areSizeAndRateSupported`, `isSizeSupported`, `supportedWidths`/`supportedHeights`,
     * alignment, and `GL_MAX_VIEWPORT_DIMS` (never hardcodes a 4K ceiling!).
     */
    fun createCapabilitiesChecker(constraint: EncoderConstraint): SizeAndRateSupportChecker {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val info = list.codecInfos.firstOrNull { it.isEncoder && it.name == constraint.codecName }
        val vc = info?.let { runCatching { it.getCapabilitiesForType(constraint.mimeType)?.videoCapabilities }.getOrNull() }
        val gl = constraint.glLimits

        return SizeAndRateSupportChecker { width, height, fps ->
            if (width <= 0 || height <= 0) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.DIMENSION_OVERFLOW,
                    detail = "Invalid canvas ${width}x${height}"
                )
            }
            if (gl != null && gl.probed && (width > gl.maxViewportWidth || height > gl.maxViewportHeight)) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_GL_VIEWPORT_LIMIT,
                    detail = "${width}x${height} exceeds GL_MAX_VIEWPORT_DIMS ${gl.maxViewportWidth}x${gl.maxViewportHeight}"
                )
            }
            if (vc == null) {
                return@SizeAndRateSupportChecker SlideshowPlanCalculator.defaultConstraintChecker(constraint)
                    .check(width, height, fps)
            }
            val wAlign = vc.widthAlignment.coerceAtLeast(2)
            val hAlign = vc.heightAlignment.coerceAtLeast(2)
            if (width % wAlign != 0 || height % hAlign != 0) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.ALIGNMENT_MISMATCH,
                    detail = "${width}x${height} violates ${constraint.codecName} alignment ${wAlign}x${hAlign}"
                )
            }
            if (width !in vc.supportedWidths) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_WIDTH_RANGE,
                    detail = "Width $width outside ${constraint.codecName} range ${vc.supportedWidths.lower}..${vc.supportedWidths.upper}"
                )
            }
            if (height !in vc.supportedHeights) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_HEIGHT_RANGE,
                    detail = "Height $height outside ${constraint.codecName} range ${vc.supportedHeights.lower}..${vc.supportedHeights.upper}"
                )
            }
            val sizeOk = runCatching { vc.isSizeSupported(width, height) }.getOrDefault(false)
            if (!sizeOk) {
                val hForW = runCatching { vc.getSupportedHeightsFor(width) }.getOrNull()
                val hint = hForW?.let { " (supportedHeightsFor($width)=${it.lower}..${it.upper})" }.orEmpty()
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_SIZE_OR_RATE_LIMIT,
                    detail = "${constraint.codecName} isSizeSupported(${width}x${height})=false$hint"
                )
            }
            val rateOk = runCatching { vc.areSizeAndRateSupported(width, height, fps.toDouble()) }.getOrDefault(false)
            val maxFpsAtSize = runCatching { vc.getSupportedFrameRatesFor(width, height).upper }.getOrNull()
            if (!rateOk) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_SIZE_OR_RATE_LIMIT,
                    detail = "${constraint.codecName} areSizeAndRateSupported(${width}x${height}@${fps}fps)=false" +
                        (maxFpsAtSize?.let { " (maxFps=${String.format(Locale.US, "%.1f", it)})" }.orEmpty()),
                    maxFpsAtSize = maxFpsAtSize
                )
            }
            SizeSupportCheckResult(supported = true, maxFpsAtSize = maxFpsAtSize)
        }
    }

    /**
     * Validates real hardware encoder acceptance via MediaCodec.configure + createInputSurface + start,
     * catching vendor firmware/driver rejections that VideoCapabilities alone may not declare.
     * Cached per (codecName, mimeType, width, height, fps) to keep UI sheet previews responsive.
     */
    suspend fun probeRealEncoderConfigureStart(
        constraint: EncoderConstraint,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int
    ): RealEncoderProbeResult = withContext(Dispatchers.IO) {
        val cacheKey = "${constraint.codecName}|${constraint.mimeType}|${width}x${height}|$fps"
        realProbeCache[cacheKey]?.let { return@withContext it }

        val result = runRealConfigureStartCheck(constraint, width, height, fps, bitrateBps)
        realProbeCache[cacheKey] = result
        result
    }

    private fun runRealConfigureStartCheck(
        constraint: EncoderConstraint,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int
    ): RealEncoderProbeResult {
        val gl = constraint.glLimits
        if (gl != null && gl.probed && (width > gl.maxViewportWidth || height > gl.maxViewportHeight)) {
            return RealEncoderProbeResult(
                supported = false,
                codecName = constraint.codecName,
                mimeType = constraint.mimeType,
                width = width,
                height = height,
                fps = fps,
                bitrateBps = bitrateBps,
                stage = "GL_LIMIT_CHECK",
                detail = "Canvas ${width}x${height} exceeds GL_MAX_VIEWPORT_DIMS ${gl.maxViewportWidth}x${gl.maxViewportHeight}"
            )
        }

        val useSurface = constraint.supportsSurfaceInput
        val colorFormat = if (useSurface) {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        } else {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        }
        val clampedBr = bitrateBps.coerceIn(constraint.minBitrateBps, constraint.maxBitrateBps)
        var codec: MediaCodec? = null
        var surface: android.view.Surface? = null
        var stage = "ENCODER_CREATE"
        var usedMinimal = false

        try {
            codec = MediaCodec.createByCodecName(constraint.codecName)
            stage = "ENCODER_CONFIGURE"
            val fullFmt = buildVideoMediaFormat(constraint.mimeType, width, height, colorFormat, clampedBr, fps, minimal = false)
            try {
                codec.configure(fullFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (_: Exception) {
                usedMinimal = true
                val minFmt = buildVideoMediaFormat(constraint.mimeType, width, height, colorFormat, clampedBr, fps, minimal = true)
                codec.configure(minFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            if (useSurface) {
                stage = "CREATE_INPUT_SURFACE"
                surface = codec.createInputSurface()
            }
            stage = "ENCODER_START"
            codec.start()
            return RealEncoderProbeResult(
                supported = true,
                codecName = constraint.codecName,
                mimeType = constraint.mimeType,
                width = width,
                height = height,
                fps = fps,
                bitrateBps = clampedBr,
                usedMinimalFormat = usedMinimal,
                stage = "OK",
                detail = "configure+start succeeded (surface=$useSurface, minimal=$usedMinimal)"
            )
        } catch (e: Exception) {
            return RealEncoderProbeResult(
                supported = false,
                codecName = constraint.codecName,
                mimeType = constraint.mimeType,
                width = width,
                height = height,
                fps = fps,
                bitrateBps = clampedBr,
                usedMinimalFormat = usedMinimal,
                stage = stage,
                detail = "${e::class.simpleName}: ${e.message ?: "rejected"}"
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { surface?.release() }
        }
    }

    /**
     * Builds a preview plan using the device's real VideoCapabilities + GL limits (no silent downgrade).
     */
    fun buildPreviewPlan(
        photoDimensions: List<PhotoDimension>,
        options: SlideshowComposeOptions,
        audioDurationMs: Long?,
        deviceCaps: DeviceEncoderCapabilities?,
        rejectedRealProbeSize: Triple<Int, Int, String>? = null
    ): SlideshowPlan {
        val activeConstraint = deviceCaps?.pickFor(options.videoCodec)
        val altConstraint = deviceCaps?.pickAlternateFor(options.videoCodec)
        val baseChecker = activeConstraint?.let { createCapabilitiesChecker(it) }
            ?: SlideshowPlanCalculator.defaultConstraintChecker(null)
        val effectiveChecker = if (rejectedRealProbeSize != null) {
            SizeAndRateSupportChecker { w, h, f ->
                if (w == rejectedRealProbeSize.first && h == rejectedRealProbeSize.second) {
                    SizeSupportCheckResult(
                        supported = false,
                        reason = SizeUnsupportedReason.CODEC_CONFIGURE_REJECTED,
                        detail = rejectedRealProbeSize.third
                    )
                } else {
                    baseChecker.check(w, h, f)
                }
            }
        } else {
            baseChecker
        }
        val altChecker = altConstraint?.let { createCapabilitiesChecker(it) }
        return SlideshowPlanCalculator.buildPlan(
            photoDimensions = photoDimensions,
            options = options,
            audioDurationMs = audioDurationMs,
            encoderConstraint = activeConstraint,
            supportChecker = effectiveChecker,
            alternateCodecConstraint = altConstraint,
            alternateCodecChecker = altChecker
        )
    }

    private enum class ResolvedSlideKind {
        STATIC_IMAGE,
        LIVE_PHOTO_VIDEO,
        ANIMATED_GIF
    }

    private data class ResolvedSlideAsset(
        val input: SlideshowAssetInput,
        val kind: ResolvedSlideKind,
        val dimension: PhotoDimension,
        val clipDurationUs: Long = 0L,
        val videoRotationDegrees: Int = 0
    )

    suspend fun compose(
        photoFiles: List<File>,
        audioFile: File?,
        outputFile: File,
        options: SlideshowComposeOptions,
        control: DownloadControlHandle = DownloadControlHandle(),
        onProgress: (Int) -> Unit = {}
    ): SlideshowComposeResult = composeAssets(
        assets = photoFiles.mapIndexed { idx, f -> SlideshowAssetInput(stillFile = f, sourceIndex = idx) },
        audioFile = audioFile,
        outputFile = outputFile,
        options = options,
        control = control,
        onProgress = onProgress
    )

    suspend fun composeAssets(
        assets: List<SlideshowAssetInput>,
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
            diag.kv("photoCount", assets.size.toString())
            diag.kv("options", options.toString())

            if (assets.isEmpty()) {
                return@withContext SlideshowComposeResult.Failed(
                    reason = "No photos provided for slideshow synthesis",
                    stage = currentStage,
                    diagnosticReport = diag.build("EMPTY_INPUT", null)
                )
            }

            // Stage 1: Inspect real decoded dimensions, EXIF orientation, and motion containers of EVERY slide
            currentStage = "ASSET_INSPECT"
            val exifHistogram = linkedMapOf<Int, Int>()
            val resolvedAssets = mutableListOf<ResolvedSlideAsset>()
            val unsupportedAnimatedNotes = mutableListOf<String>()
            var liveVideoSlideCount = 0
            var animatedGifSlideCount = 0

            for ((idx, asset) in assets.withIndex()) {
                val file = asset.stillFile
                if (!file.exists() || file.length() < 12L) {
                    throw IllegalStateException("Photo #${idx + 1} missing or empty (${file.name})")
                }
                val allowMotion = options.motionPolicy == MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION
                val hasMotionMp4 = allowMotion &&
                    asset.motionVideoFile != null &&
                    asset.motionVideoFile.exists() &&
                    asset.motionVideoFile.length() > 64L

                if (hasMotionMp4) {
                    val videoMeta = inspectVideoTrack(asset.motionVideoFile!!)
                    if (videoMeta != null) {
                        liveVideoSlideCount++
                        exifHistogram[1] = (exifHistogram[1] ?: 0) + 1
                        resolvedAssets += ResolvedSlideAsset(
                            input = asset,
                            kind = ResolvedSlideKind.LIVE_PHOTO_VIDEO,
                            dimension = videoMeta.displayDimension,
                            clipDurationUs = videoMeta.durationUs,
                            videoRotationDegrees = videoMeta.rotationDegrees
                        )
                        continue
                    }
                }

                val headerMeta = ImageHeaderParser.parseImageFile(file)
                val inferredMotion = headerMeta.inferMotionAssetType()
                if (allowMotion && inferredMotion == MotionAssetType.ANIMATED_GIF && (headerMeta.frameCount ?: 0) > 1) {
                    val dim = readDisplayDimensionsWithExif(file, SlideSourceKind.ANIMATED_GIF)
                    animatedGifSlideCount++
                    exifHistogram[dim.exifOrientation] = (exifHistogram[dim.exifOrientation] ?: 0) + 1
                    resolvedAssets += ResolvedSlideAsset(
                        input = asset,
                        kind = ResolvedSlideKind.ANIMATED_GIF,
                        dimension = dim,
                        clipDurationUs = (headerMeta.durationMs ?: 0L) * 1000L
                    )
                    continue
                }

                if (allowMotion &&
                    (headerMeta.frameCount ?: 0) > 1 &&
                    inferredMotion in setOf(
                        MotionAssetType.ANIMATED_WEBP,
                        MotionAssetType.ANIMATED_APNG,
                        MotionAssetType.ANIMATED_HEIF
                    )
                ) {
                    unsupportedAnimatedNotes += "#${idx + 1}:${headerMeta.format}(${headerMeta.frameCount}f)"
                }

                val dim = readDisplayDimensionsWithExif(file)
                exifHistogram[dim.exifOrientation] = (exifHistogram[dim.exifOrientation] ?: 0) + 1
                resolvedAssets += ResolvedSlideAsset(
                    input = asset,
                    kind = ResolvedSlideKind.STATIC_IMAGE,
                    dimension = dim
                )
            }

            diag.kv(
                "motionAssetsSummary",
                "policy=${options.motionPolicy.name} audioPolicy=${options.motionAudioPolicy.name} " +
                    "liveMp4Slides=$liveVideoSlideCount animatedGifSlides=$animatedGifSlideCount " +
                    "unsupportedAnimated=${unsupportedAnimatedNotes.joinToString(",").ifBlank { "none" }}"
            )

            // Never silently pretend an unsupported animated container (e.g., animated WebP/APNG/HEIF)
            // is animated by rendering only frame 0 when the user asked for animated slideshow playback.
            if (unsupportedAnimatedNotes.isNotEmpty() &&
                options.motionPolicy == MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION
            ) {
                currentStage = "MOTION_CONTAINER_UNSUPPORTED"
                return@withContext SlideshowComposeResult.Failed(
                    reason = "Animated container(s) ${unsupportedAnimatedNotes.joinToString(", ")} cannot be decoded frame-by-frame yet; switch Motion Slideshow Policy to Static First Frame to compose explicitly as still images.",
                    stage = currentStage,
                    diagnosticReport = diag.build(currentStage, null)
                )
            }

            val photoDims = resolvedAssets.map { it.dimension }
            val minW = photoDims.minOf { it.width }
            val maxW = photoDims.maxOf { it.width }
            val minH = photoDims.minOf { it.height }
            val maxH = photoDims.maxOf { it.height }
            val oddCount = photoDims.count { (it.width and 1) != 0 || (it.height and 1) != 0 }
            val uniqueDims = photoDims.map { "${it.width}x${it.height}" }.distinct()
            diag.kv("inputPhotoDims", "count=${photoDims.size} w=$minW..$maxW h=$minH..$maxH oddDimCount=$oddCount uniqueSizes=${uniqueDims.size}")
            diag.kv("inputPhotoSizesSample", uniqueDims.take(12).joinToString(", "))
            diag.kv("inputExifOrientations", exifHistogram.entries.joinToString(", ") { "orient${it.key}=${it.value}" })

            // Stage 2: Query real MediaCodec VideoCapabilities & EGL/GL limits
            currentStage = "CAPABILITY_QUERY"
            val deviceCaps = queryDeviceCapabilities()
            val gl = deviceCaps.glLimits
            diag.kv(
                "glLimits",
                "probed=${gl.probed} maxTex=${gl.maxTextureSize} maxViewport=${gl.maxViewportWidth}x${gl.maxViewportHeight} " +
                    "maxRb=${gl.maxRenderbufferSize} renderer=${gl.glRenderer} version=${gl.glVersion}"
            )
            diag.kv("availableEncoders", deviceCaps.allScannedEncoders.joinToString(" | ").ifBlank { "NONE" })

            val selectedEncoder = deviceCaps.pickFor(options.videoCodec)
            if (selectedEncoder == null) {
                return@withContext SlideshowComposeResult.EncoderUnsupported(
                    reason = "No compatible HEVC or H.264 MediaCodec encoder found on device",
                    stage = currentStage,
                    diagnosticReport = diag.build("ENCODER_UNSUPPORTED", null)
                )
            }
            val altEncoder = deviceCaps.pickAlternateFor(options.videoCodec)

            // Stage 3: Build plan using real VideoCapabilities + GL limits (NEVER silently downscales!)
            currentStage = "PLAN_BUILD"
            val effectiveAudioFile: File? = when {
                audioFile != null && audioFile.exists() && audioFile.length() > 64L -> audioFile
                options.motionAudioPolicy == MotionAudioPolicy.KEEP_MOTION_AUDIO_WHEN_NO_BGM &&
                    resolvedAssets.size == 1 &&
                    resolvedAssets.first().kind == ResolvedSlideKind.LIVE_PHOTO_VIDEO -> {
                    resolvedAssets.first().input.motionVideoFile
                }
                else -> null
            }
            if (options.motionAudioPolicy == MotionAudioPolicy.KEEP_MOTION_AUDIO_WHEN_NO_BGM &&
                audioFile == null &&
                liveVideoSlideCount > 1
            ) {
                diag.kv("motionAudioPolicyNote", "Multi-slide stitched motion audio is not mixed; only single-clip pass-through or BGM is muxed")
            }
            val audioDurationMs = effectiveAudioFile?.let { probeAudioDurationMs(it) }
            diag.kv("audioFile", if (effectiveAudioFile != null) "present size=${effectiveAudioFile.length()} probedDurMs=$audioDurationMs" else "none")

            val baseChecker = createCapabilitiesChecker(selectedEncoder)
            val altChecker = altEncoder?.let { createCapabilitiesChecker(it) }
            val plan = SlideshowPlanCalculator.buildPlan(
                photoDimensions = photoDims,
                options = options,
                audioDurationMs = audioDurationMs,
                encoderConstraint = selectedEncoder,
                supportChecker = baseChecker,
                alternateCodecConstraint = altEncoder,
                alternateCodecChecker = altChecker
            )

            diag.kv(
                "selectedEncoder",
                "${selectedEncoder.codecName} (mime=${selectedEncoder.mimeType}, hw=${selectedEncoder.isHardwareAccelerated}, " +
                    "surface=${selectedEncoder.supportsSurfaceInput}, yuv=${selectedEncoder.supportsYuv420Flexible}, " +
                    "align=${selectedEncoder.widthAlignment}x${selectedEncoder.heightAlignment}, " +
                    "range=${selectedEncoder.minWidth}..${selectedEncoder.maxWidth}x${selectedEncoder.minHeight}..${selectedEncoder.maxHeight})"
            )

            if (plan.isBlockedByHardware && plan.blockInfo != null) {
                recordPlanDiagnostics(diag, plan)
                return@withContext SlideshowComposeResult.CanvasUnsupported(
                    reason = plan.blockInfo!!.detail,
                    stage = currentStage,
                    blockInfo = plan.blockInfo!!,
                    plan = plan,
                    diagnosticReport = diag.build("CANVAS_UNSUPPORTED", null)
                )
            }

            // Stage 4: Real MediaCodec configure + createInputSurface + start validation before full encode
            currentStage = "ENCODER_PREFLIGHT"
            val preflight = probeRealEncoderConfigureStart(
                constraint = selectedEncoder,
                width = plan.canvasWidth,
                height = plan.canvasHeight,
                fps = plan.fps,
                bitrateBps = plan.videoBitrateBps
            )
            diag.kv("encoderPreflight", "supported=${preflight.supported} stage=${preflight.stage} detail=${preflight.detail}")
            if (!preflight.supported) {
                val rejectingChecker = SizeAndRateSupportChecker { w, h, f ->
                    if (w == plan.canvasWidth && h == plan.canvasHeight) {
                        SizeSupportCheckResult(
                            supported = false,
                            reason = SizeUnsupportedReason.CODEC_CONFIGURE_REJECTED,
                            detail = "Real configure/start rejected ${w}x${h}@${f}fps at ${preflight.stage}: ${preflight.detail}"
                        )
                    } else {
                        baseChecker.check(w, h, f)
                    }
                }
                val blockedPlan = SlideshowPlanCalculator.buildPlan(
                    photoDimensions = photoDims,
                    options = options.copy(allowDownscaleFallback = false, approvedFallbackCanvasWidth = null, approvedFallbackCanvasHeight = null),
                    audioDurationMs = audioDurationMs,
                    encoderConstraint = selectedEncoder,
                    supportChecker = rejectingChecker,
                    alternateCodecConstraint = altEncoder,
                    alternateCodecChecker = altChecker
                )
                recordPlanDiagnostics(diag, blockedPlan)
                val info = blockedPlan.blockInfo ?: CanvasBlockInfo(
                    reason = SizeUnsupportedReason.CODEC_CONFIGURE_REJECTED,
                    detail = preflight.detail,
                    requestedCanvasWidth = plan.requestedCanvasWidth,
                    requestedCanvasHeight = plan.requestedCanvasHeight,
                    candidates = emptyList()
                )
                val isPreserveMode = plan.effectiveFitMode == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS ||
                    plan.effectiveFitMode == SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY
                if (isPreserveMode && !options.allowDownscaleFallback) {
                    return@withContext SlideshowComposeResult.CanvasUnsupported(
                        reason = info.detail,
                        stage = "ENCODER_PREFLIGHT",
                        blockInfo = info,
                        plan = blockedPlan,
                        diagnosticReport = diag.build("CANVAS_UNSUPPORTED", null)
                    )
                }
                throw IllegalStateException("MediaCodec preflight rejected ${plan.canvasWidth}x${plan.canvasHeight}: ${preflight.detail}")
            }

            recordPlanDiagnostics(diag, plan)

            // Stage 5: Check disk space (estimated output + 64 MB safety buffer)
            currentStage = "STORAGE_CHECK"
            val usableBytes = (outputFile.parentFile ?: outputFile).usableSpace
            val neededBytes = plan.estimatedFileSizeBytes + 64L * 1024L * 1024L
            diag.kv("storage", "usableBytes=$usableBytes estimatedNeededBytes=$neededBytes")
            if (usableBytes in 1 until neededBytes) {
                throw IllegalStateException("Insufficient storage: need ~${neededBytes / (1024 * 1024)} MB, available ${usableBytes / (1024 * 1024)} MB")
            }

            // Stage 6: Prepare audio BEFORE starting muxer (enables single-pass MP4 muxing!)
            currentStage = "AUDIO_PREPARE"
            var preparedAudio: PreparedAudio? = null
            if (plan.includeAudio && effectiveAudioFile != null && effectiveAudioFile.exists()) {
                preparedAudio = prepareAacAudio(effectiveAudioFile, aacTempFile, plan.totalDurationMs, control, diag)
                if (control.isCancelled) return@withContext SlideshowComposeResult.Cancelled
                diag.kv("preparedAudio", preparedAudio?.let { "ok transcoded=${it.transcoded} format=${it.format}" } ?: "unavailable (falling back to silent)")
            }

            if (outputFile.exists()) outputFile.delete()

            // Stage 7: Single-pass Video Encode + Audio Mux (Direct Tiled/Bicubic/OES EGL Surface primary, ByteBuffer fallback)
            val useSurface = selectedEncoder.supportsSurfaceInput
            val scalingPath = when {
                plan.allExact1To1 -> "DIRECT_1TO1_GL_NEAREST"
                plan.anyScaledUp -> "GPU_CATMULL_ROM_BICUBIC_UPSCALE"
                else -> "GL_LINEAR"
            }
            diag.kv(
                "encodeInputPath",
                if (useSurface) "DIRECT_TILED_EGL_SURFACE ($scalingPath, COLOR_FormatSurface)" else "BYTE_BUFFER ($scalingPath, COLOR_FormatYUV420Flexible)"
            )

            val stats = encodeAndMuxSinglePass(
                encoder = selectedEncoder,
                resolvedAssets = resolvedAssets,
                plan = plan,
                preparedAudio = preparedAudio,
                outputMp4 = outputFile,
                useSurfaceInput = useSurface,
                control = control,
                diag = diag,
                onStage = { currentStage = it },
                onProgress = onProgress
            )

            if (control.isCancelled || stats == null) {
                outputFile.delete()
                return@withContext SlideshowComposeResult.Cancelled
            }

            diag.kv(
                "encodeStats",
                "plannedFrames=${plan.totalVideoFrames} emittedFrames=${stats.emittedVideoFrames} " +
                    "muxedVideoSamples=${stats.muxedVideoSamples} firstVideoPtsUs=${stats.firstVideoPtsUs} " +
                    "lastVideoPtsUs=${stats.lastVideoPtsUs} audioSamples=${stats.muxedAudioSamples} " +
                    "lastAudioPtsUs=${stats.lastAudioPtsUs} maxTilesPerPhoto=${stats.maxTilesPerPhoto} " +
                    "motionSegments=${stats.renderedMotionSegments} motionFrames=${stats.renderedMotionFrames} " +
                    "bicubicUpscaling=${plan.anyScaledUp}"
            )
            onProgress(100)
            SlideshowComposeResult.Success(
                outputFile = outputFile,
                plan = plan,
                audioIncluded = preparedAudio != null,
                audioTranscoded = preparedAudio?.transcoded == true,
                encoderName = selectedEncoder.codecName,
                usedSurfacePath = useSurface,
                emittedVideoFrames = stats.emittedVideoFrames,
                muxedVideoSamples = stats.muxedVideoSamples,
                lastVideoPtsUs = stats.lastVideoPtsUs,
                lastAudioPtsUs = stats.lastAudioPtsUs,
                maxTilesPerPhoto = stats.maxTilesPerPhoto,
                diagnosticReport = diag.build("SUCCESS", null),
                renderedMotionSegments = stats.renderedMotionSegments,
                renderedMotionFrames = stats.renderedMotionFrames,
                usedBicubicUpscaling = plan.anyScaledUp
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

    private fun recordPlanDiagnostics(diag: DiagnosticRecorder, plan: SlideshowPlan) {
        diag.kv("fitMode", "${plan.effectiveFitMode.name} (approvedDownscale=${plan.usedApprovedDownscaleFallback}, blocked=${plan.isBlockedByHardware})")
        diag.kv("aspectDecision", plan.aspectDecisionNote)
        plan.autoAspectAnalysis?.let { aa ->
            diag.kv(
                "smartAutoAspect",
                "strategy=${aa.strategyUsed.name} selected=${aa.selectedLabel} (${aa.selectedA}:${aa.selectedB}) " +
                    "fullBleed=${aa.fullBleedSlotCount}/${aa.fullBleedSlotCount + aa.letterboxedSlotCount} " +
                    "avgVisible=${fmtPct(aa.avgVisibleAreaRatio)} tie=${aa.isTie} noClearMajority=${aa.hasNoClearMajority} " +
                    "clusters=[${aa.clusters.take(6).joinToString(",") { "${it.label}:${it.slotCount}" }}]"
            )
        }
        diag.kv(
            "canvasRequestedVsActual",
            "requested=${plan.requestedCanvasWidth}x${plan.requestedCanvasHeight} actual=${plan.canvasWidth}x${plan.canvasHeight} " +
                "maxSource=${plan.maxSourceWidth}x${plan.maxSourceHeight}"
        )
        diag.kv(
            "renderedRange",
            "w=${plan.minRenderedWidth}..${plan.maxRenderedWidth} h=${plan.minRenderedHeight}..${plan.maxRenderedHeight} " +
                "all1to1=${plan.allExact1To1} anyScaledDown=${plan.anyScaledDown} anyScaledUp=${plan.anyScaledUp} anyCropped=${plan.anyCropped} " +
                "scaleRange=${fmtPct(plan.minEffectiveScale)}..${fmtPct(plan.maxEffectiveScale)} " +
                "pixelRetentionMin=${fmtPct(plan.minPixelRetentionRatio)} avg=${fmtPct(plan.averagePixelRetentionRatio)}"
        )
        val perPhotoPreview = plan.segments.take(10).joinToString("; ") { seg ->
            "#${seg.photoIndex + 1}:${seg.sourceWidth}x${seg.sourceHeight}->${seg.destRect.width}x${seg.destRect.height}" +
                "@(${seg.destRect.left},${seg.destRect.top})[${seg.frameCount}f,1to1=${seg.isExact1To1},ret=${fmtPct(seg.pixelRetentionRatio)}]"
        }
        val suffix = if (plan.segments.size > 10) " ... (+${plan.segments.size - 10} more, last=#${plan.segments.size}:${plan.segments.last().sourceWidth}x${plan.segments.last().sourceHeight}->${plan.segments.last().destRect.width}x${plan.segments.last().destRect.height}[${plan.segments.last().frameCount}f])" else ""
        diag.kv("perPhotoRenderPlan", perPhotoPreview + suffix)
        diag.kv(
            "planTiming",
            "fps=${plan.fps} totalFrames=${plan.totalVideoFrames} plannedDurationMs=${plan.totalDurationMs} " +
                "videoBitrate=${plan.videoBitrateBps} estBytes=${plan.estimatedFileSizeBytes} " +
                "includeAudio=${plan.includeAudio} audioLoops=${plan.audioLoopCount}"
        )
        if (plan.adjustments.isNotEmpty()) {
            diag.kv("planAdjustments", plan.adjustments.joinToString("; ") { "${it.code}:${it.requested}->${it.actual}" })
        }
        plan.blockInfo?.let { b ->
            diag.kv("blockReason", "${b.reason.name}: ${b.detail}")
            if (b.candidates.isNotEmpty()) {
                diag.kv(
                    "fallbackCandidates",
                    b.candidates.joinToString("; ") {
                        "${it.canvasWidth}x${it.canvasHeight}(scaleMin=${fmtPct(it.minEffectiveScale)},retMin=${fmtPct(it.minPixelRetentionRatio)})"
                    }
                )
            }
        }
    }

    private data class EncodePassStats(
        val emittedVideoFrames: Long,
        val muxedVideoSamples: Long,
        val firstVideoPtsUs: Long,
        val lastVideoPtsUs: Long,
        val muxedAudioSamples: Long,
        val lastAudioPtsUs: Long,
        val maxTilesPerPhoto: Int,
        val renderedMotionSegments: Int = 0,
        val renderedMotionFrames: Long = 0L
    )

    private data class VideoTrackInfo(
        val displayDimension: PhotoDimension,
        val durationUs: Long,
        val rotationDegrees: Int,
        val cropSummary: String = ""
    ) {
        val displayWidth: Int get() = displayDimension.width
        val displayHeight: Int get() = displayDimension.height
    }

    private data class PreparedAudio(
        val file: File,
        val trackIndex: Int,
        val format: MediaFormat,
        val transcoded: Boolean
    )

    private suspend fun encodeAndMuxSinglePass(
        encoder: EncoderConstraint,
        resolvedAssets: List<ResolvedSlideAsset>,
        plan: SlideshowPlan,
        preparedAudio: PreparedAudio?,
        outputMp4: File,
        useSurfaceInput: Boolean,
        control: DownloadControlHandle,
        diag: DiagnosticRecorder,
        onStage: (String) -> Unit,
        onProgress: (Int) -> Unit
    ): EncodePassStats? {
        val width = plan.canvasWidth
        val height = plan.canvasHeight
        val fps = plan.fps
        val colorFormat = if (useSurfaceInput) {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        } else {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        }

        val format = buildVideoMediaFormat(encoder.mimeType, width, height, colorFormat, plan.videoBitrateBps, fps, minimal = false)
        diag.kv("configuredVideoFormat", format.toString())

        onStage("ENCODER_CREATE")
        val codec = MediaCodec.createByCodecName(encoder.codecName)
        var inputSurface: android.view.Surface? = null
        var eglRenderer: EglSurfaceRenderer? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var firstVideoPtsUs = -1L
        var lastVideoPtsUs = -1L
        var videoSamplesWritten = 0L
        var audioSamplesWritten = 0L
        var lastAudioPtsUs = -1L
        var activePhotoIdx = -1
        var maxTilesPerPhoto = 0
        var renderedMotionSegments = 0
        var renderedMotionFrames = 0L

        // Only allocate software canvasBitmap & ARGB buffer when Surface path is unavailable!
        val softwareCanvasBitmap = if (!useSurfaceInput) Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) else null
        val softwareCanvas = softwareCanvasBitmap?.let { Canvas(it) }
        val argbPixels = if (!useSurfaceInput) IntArray(width * height) else null

        try {
            onStage("ENCODER_CONFIGURE")
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (cfgErr: Exception) {
                diag.kv("configureRetryNote", "Initial configure failed (${cfgErr::class.simpleName}: ${cfgErr.message}); retrying minimal SDR MediaFormat")
                val minimalFormat = buildVideoMediaFormat(encoder.mimeType, width, height, colorFormat, plan.videoBitrateBps, fps, minimal = true)
                diag.kv("configuredVideoFormatMinimal", minimalFormat.toString())
                codec.configure(minimalFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }

            if (useSurfaceInput) {
                onStage("EGL_SURFACE_INIT")
                inputSurface = codec.createInputSurface()
                eglRenderer = EglSurfaceRenderer(inputSurface, width, height).apply { init() }
                val activeGl = eglRenderer.activeGlLimits
                diag.kv("activeEglLimits", "maxTex=${activeGl.maxTextureSize} maxViewport=${activeGl.maxViewportWidth}x${activeGl.maxViewportHeight}")
            }

            onStage("ENCODER_START")
            codec.start()

            onStage("MUXER_CREATE")
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val bufferInfo = MediaCodec.BufferInfo()
            val writeInfo = MediaCodec.BufferInfo()
            val minStepUs = max(1L, 1_000_000L / fps.toLong())
            val totalFrames = plan.totalVideoFrames.coerceAtLeast(1L)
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
                            if (emptyEosPolls > 500) return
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
                                    lastVideoPtsUs + minStepUs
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
                                if (firstVideoPtsUs < 0L) firstVideoPtsUs = safePts
                                lastVideoPtsUs = safePts
                                videoSamplesWritten++
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (isEos) return
                        }
                    }
                }
            }

            // Encode EVERY slide in exact original order (Static, Live Photo MP4, or Animated GIF)
            onStage("FRAME_RENDER_ENCODE")
            for (segment in plan.segments) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return null

                activePhotoIdx = segment.photoIndex
                val slideAsset = resolvedAssets[segment.photoIndex]
                val segmentFrames = segment.frameCount.coerceAtLeast(1)
                var remainingSegmentFrames = segmentFrames

                // Branch A: Live Photo MP4 real frame-by-frame decoding
                if (slideAsset.kind == ResolvedSlideKind.LIVE_PHOTO_VIDEO &&
                    slideAsset.input.motionVideoFile != null &&
                    useSurfaceInput &&
                    eglRenderer != null
                ) {
                    val decodedCount = renderLivePhotoVideoSegmentSurface(
                        videoFile = slideAsset.input.motionVideoFile,
                        videoRotationDegrees = slideAsset.videoRotationDegrees,
                        segment = segment,
                        segmentFrames = remainingSegmentFrames,
                        fps = fps,
                        startEmittedFrames = emittedFrames,
                        totalFrames = totalFrames,
                        eglRenderer = eglRenderer,
                        control = control,
                        diag = diag,
                        drainEncoder = { drainEncoder(false) },
                        onProgress = onProgress
                    )
                    if (control.isCancelled) return null
                    if (decodedCount > 0) {
                        emittedFrames += decodedCount
                        renderedMotionSegments++
                        renderedMotionFrames += decodedCount
                        remainingSegmentFrames -= decodedCount
                        if (remainingSegmentFrames <= 0) {
                            continue
                        }
                    } else {
                        diag.kv("livePhotoFallbackToStill_slot${segment.photoIndex + 1}", "decodedCount=0; recomputing static placement for stillFile")
                    }
                }

                // Branch B: Animated GIF real frame-by-frame decoding
                if (slideAsset.kind == ResolvedSlideKind.ANIMATED_GIF) {
                    val gifSeq = GifFrameDecoder.decodeFile(slideAsset.input.stillFile)
                    if (gifSeq != null && gifSeq.frames.size > 1) {
                        renderedMotionSegments++
                        var lastGifFrameObj: Any? = null
                        for (f in 0 until remainingSegmentFrames) {
                            currentCoroutineContext().ensureActive()
                            if (control.isCancelled) return null

                            val relMs = (f.toLong() * 1000L) / fps.toLong()
                            val gifFrame = gifSeq.frameAtTimeMs(relMs)
                            if (gifFrame !== lastGifFrameObj) {
                                lastGifFrameObj = gifFrame
                                val frameBmp = Bitmap.createBitmap(
                                    gifFrame.argbPixels,
                                    gifFrame.width,
                                    gifFrame.height,
                                    Bitmap.Config.ARGB_8888
                                )
                                try {
                                    if (useSurfaceInput) {
                                        val mappedSrc = mapSourceRectToDecodedBitmap(segment, frameBmp.width, frameBmp.height)
                                        val exact = segment.isExact1To1 &&
                                            mappedSrc.width == segment.destRect.width &&
                                            mappedSrc.height == segment.destRect.height
                                        val tilesUsed = eglRenderer!!.uploadPhotoForRect(
                                            photoBitmap = frameBmp,
                                            srcRect = mappedSrc,
                                            destRect = segment.destRect,
                                            isExact1To1 = exact,
                                            isScaledUp = segment.isScaledUp
                                        )
                                        maxTilesPerPhoto = max(maxTilesPerPhoto, tilesUsed)
                                    } else {
                                        drawBitmapOntoSoftwareCanvas(softwareCanvas!!, frameBmp, segment)
                                        softwareCanvasBitmap!!.getPixels(argbPixels!!, 0, width, 0, 0, width, height)
                                    }
                                } finally {
                                    frameBmp.recycle()
                                }
                            }

                            val ptsUs = SlideshowPlanCalculator.framePtsUs(emittedFrames, fps)
                            if (useSurfaceInput) {
                                drainEncoder(false)
                                eglRenderer!!.renderFrame(ptsUs)
                                drainEncoder(false)
                            } else {
                                val (yPlane, uPlane, vPlane) = SlideshowPlanCalculator.argbToI420(argbPixels!!, width, height)
                                var inputIdx = -1
                                while (inputIdx < 0) {
                                    drainEncoder(false)
                                    inputIdx = codec.dequeueInputBuffer(10_000L)
                                }
                                val queuedSize = fillYuvInputBufferSafe(codec, inputIdx, yPlane, uPlane, vPlane, width, height)
                                codec.queueInputBuffer(inputIdx, 0, queuedSize, ptsUs, 0)
                                drainEncoder(false)
                            }
                            emittedFrames++
                            renderedMotionFrames++
                            onProgress(((emittedFrames * 88L) / totalFrames).toInt().coerceIn(1, 88))
                        }
                        continue
                    }
                }

                // Branch C: Static Photo (1:1 GL_NEAREST or Unified Display Catmull-Rom Bicubic or Fit/Fill)
                // If falling back from a failed Live Photo decoder whose video dimensions differed from stillFile,
                // recompute srcRect/destRect strictly for stillFile so aspect ratio is NEVER distorted!
                val photoFile = slideAsset.input.stillFile
                val effectiveStaticSegment = if (slideAsset.kind == ResolvedSlideKind.LIVE_PHOTO_VIDEO) {
                    val stillDim = readDisplayDimensionsWithExif(photoFile)
                    val (reSrc, reDst) = when (plan.effectiveFitMode) {
                        SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS ->
                            SourceRect(0, 0, stillDim.width, stillDim.height) to SlideshowPlanCalculator.computeNoUpscaleFitRect(stillDim.width, stillDim.height, width, height)
                        SlideshowCanvasFitMode.FILL_CANVAS_CROP ->
                            SlideshowPlanCalculator.computeFillCropRects(stillDim.width, stillDim.height, width, height)
                        else ->
                            SourceRect(0, 0, stillDim.width, stillDim.height) to SlideshowPlanCalculator.computeFitRect(stillDim.width, stillDim.height, width, height)
                    }
                    segment.copy(
                        sourceWidth = stillDim.width,
                        sourceHeight = stillDim.height,
                        srcRect = reSrc,
                        destRect = reDst,
                        isExact1To1 = reSrc.width == stillDim.width && reSrc.height == stillDim.height && reDst.width == stillDim.width && reDst.height == stillDim.height,
                        isScaledUp = reDst.width > reSrc.width || reDst.height > reSrc.height
                    )
                } else {
                    segment
                }
                val decoded = decodeOrientedBitmapForSegment(photoFile, effectiveStaticSegment)

                if (useSurfaceInput) {
                    if (decoded != null) {
                        val mappedSrc = mapSourceRectToDecodedBitmap(effectiveStaticSegment, decoded.width, decoded.height)
                        val exact = effectiveStaticSegment.isExact1To1 &&
                            mappedSrc.width == effectiveStaticSegment.destRect.width &&
                            mappedSrc.height == effectiveStaticSegment.destRect.height
                        val tilesUsed = eglRenderer!!.uploadPhotoForRect(
                            photoBitmap = decoded,
                            srcRect = mappedSrc,
                            destRect = effectiveStaticSegment.destRect,
                            isExact1To1 = exact,
                            isScaledUp = effectiveStaticSegment.isScaledUp
                        )
                        maxTilesPerPhoto = max(maxTilesPerPhoto, tilesUsed)
                        decoded.recycle()
                    } else {
                        eglRenderer!!.clearUploadedTiles()
                    }

                    for (f in 0 until remainingSegmentFrames) {
                        currentCoroutineContext().ensureActive()
                        if (control.isCancelled) return null

                        drainEncoder(false)
                        val ptsUs = SlideshowPlanCalculator.framePtsUs(emittedFrames, fps)
                        eglRenderer.renderFrame(ptsUs)
                        emittedFrames++
                        drainEncoder(false)
                        onProgress(((emittedFrames * 88L) / totalFrames).toInt().coerceIn(1, 88))
                    }
                } else {
                    drawBitmapOntoSoftwareCanvas(softwareCanvas!!, decoded, effectiveStaticSegment)
                    decoded?.recycle()
                    softwareCanvasBitmap!!.getPixels(argbPixels!!, 0, width, 0, 0, width, height)
                    val (yPlane, uPlane, vPlane) = SlideshowPlanCalculator.argbToI420(argbPixels, width, height)
                    for (f in 0 until remainingSegmentFrames) {
                        currentCoroutineContext().ensureActive()
                        if (control.isCancelled) return null

                        var inputIdx = -1
                        while (inputIdx < 0) {
                            drainEncoder(false)
                            inputIdx = codec.dequeueInputBuffer(10_000L)
                        }
                        val ptsUs = SlideshowPlanCalculator.framePtsUs(emittedFrames, fps)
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
                val eosPtsUs = SlideshowPlanCalculator.framePtsUs(emittedFrames, fps)
                codec.queueInputBuffer(eosIdx, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainEncoder(true)

            // Write audio samples directly into the SAME muxer synced strictly to exact video track duration
            val exactTargetVideoUs = SlideshowPlanCalculator.framePtsUs(emittedFrames, fps)
            if (preparedAudio != null && muxerStarted && audioTrackIndex >= 0) {
                onStage("AUDIO_MUX")
                val (aCount, aLastPts) = writeLoopedAudioTrack(
                    preparedAudio = preparedAudio,
                    muxer = muxer!!,
                    audioTrackDst = audioTrackIndex,
                    targetDurationUs = exactTargetVideoUs,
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

            return EncodePassStats(
                emittedVideoFrames = emittedFrames,
                muxedVideoSamples = videoSamplesWritten,
                firstVideoPtsUs = firstVideoPtsUs,
                lastVideoPtsUs = lastVideoPtsUs,
                muxedAudioSamples = audioSamplesWritten,
                lastAudioPtsUs = lastAudioPtsUs,
                maxTilesPerPhoto = maxTilesPerPhoto,
                renderedMotionSegments = renderedMotionSegments,
                renderedMotionFrames = renderedMotionFrames
            )
        } catch (e: Exception) {
            diag.kv(
                "failureContext",
                "activePhotoIndex=$activePhotoIdx videoSamples=$videoSamplesWritten lastVideoPtsUs=$lastVideoPtsUs " +
                    "audioSamples=$audioSamplesWritten lastAudioPtsUs=$lastAudioPtsUs muxerStarted=$muxerStarted " +
                    "videoTrack=$videoTrackIndex audioTrack=$audioTrackIndex"
            )
            throw e
        } finally {
            softwareCanvasBitmap?.recycle()
            runCatching { eglRenderer?.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { inputSurface?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private fun buildVideoMediaFormat(
        mimeType: String,
        width: Int,
        height: Int,
        colorFormat: Int,
        bitrateBps: Int,
        fps: Int,
        minimal: Boolean
    ): MediaFormat = MediaFormat.createVideoFormat(mimeType, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (!minimal) {
            // Honest SDR BT.709 signaling (never fake HDR or 10-bit)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
    }

    private fun mapSourceRectToDecodedBitmap(
        segment: SlideshowSegmentPlan,
        decodedW: Int,
        decodedH: Int
    ): SourceRect {
        if (decodedW == segment.sourceWidth && decodedH == segment.sourceHeight) {
            return segment.srcRect
        }
        val sx = decodedW.toDouble() / segment.sourceWidth.coerceAtLeast(1).toDouble()
        val sy = decodedH.toDouble() / segment.sourceHeight.coerceAtLeast(1).toDouble()
        val l = (segment.srcRect.left * sx).roundToInt().coerceIn(0, (decodedW - 1).coerceAtLeast(0))
        val t = (segment.srcRect.top * sy).roundToInt().coerceIn(0, (decodedH - 1).coerceAtLeast(0))
        val r = (segment.srcRect.right * sx).roundToInt().coerceIn(l + 1, decodedW)
        val b = (segment.srcRect.bottom * sy).roundToInt().coerceIn(t + 1, decodedH)
        return SourceRect(l, t, r, b)
    }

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
                var passFirstRawPts = -1L
                var passMaxRelPts = 0L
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
                    if (passFirstRawPts < 0L) passFirstRawPts = rawPts
                    val relPts = (rawPts - passFirstRawPts).coerceAtLeast(0L)
                    val outPts = loopOffsetUs + relPts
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
                    passMaxRelPts = max(passMaxRelPts, relPts)
                    writtenCount++
                    wroteAny = true
                    audioExt.advance()
                }
                if (!wroteAny) break
                loopOffsetUs += passMaxRelPts + aacFrameDurUs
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

    private fun readDisplayDimensionsWithExif(
        file: File,
        sourceKind: SlideSourceKind = SlideSourceKind.STATIC_IMAGE
    ): PhotoDimension {
        val opts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inScaled = false
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val rawW = opts.outWidth.coerceAtLeast(1)
        val rawH = opts.outHeight.coerceAtLeast(1)
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return PhotoDimension.fromRawWithExif(rawW, rawH, orientation, sourceKind)
    }

    /**
     * Decodes a photo respecting EXIF orientation:
     * - In 1:1 original mode (segment.isExact1To1), STRICTLY enforces inSampleSize = 1, inScaled = false,
     *   inDither = false, and filter = false for exact 90/180/270/flip pixel permutation!
     * - In scaled modes (FIT/FILL/approved downscale), computes non-degrading inSampleSize accounting
     *   for any source crop so decoded resolution is never lower than rendered destRect.
     */
    private fun decodeOrientedBitmapForSegment(file: File, segment: SlideshowSegmentPlan): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inScaled = false
        }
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

        val preserveFullDecode = segment.isExact1To1 || segment.isScaledUp
        val reqOrientedW = if (preserveFullDecode) {
            segment.sourceWidth
        } else {
            val cropRatioW = segment.sourceWidth.toDouble() / segment.srcRect.width.coerceAtLeast(1).toDouble()
            ceil(segment.destRect.width * cropRatioW).toInt().coerceAtMost(segment.sourceWidth)
        }
        val reqOrientedH = if (preserveFullDecode) {
            segment.sourceHeight
        } else {
            val cropRatioH = segment.sourceHeight.toDouble() / segment.srcRect.height.coerceAtLeast(1).toDouble()
            ceil(segment.destRect.height * cropRatioH).toInt().coerceAtMost(segment.sourceHeight)
        }
        val effectiveReqW = if (rotated90) reqOrientedH else reqOrientedW
        val effectiveReqH = if (rotated90) reqOrientedW else reqOrientedH

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = SlideshowPlanCalculator.computeInSampleSize(
                srcW = bounds.outWidth,
                srcH = bounds.outHeight,
                reqW = effectiveReqW,
                reqH = effectiveReqH,
                forceOriginal1To1 = preserveFullDecode
            )
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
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
        // Use filter=false: 90/180/270 rotations & axis flips are exact integer pixel permutations (zero blur!)
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, false)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun drawBitmapOntoSoftwareCanvas(
        canvas: Canvas,
        decoded: Bitmap?,
        segment: SlideshowSegmentPlan
    ) {
        canvas.drawColor(Color.BLACK)
        if (decoded == null) return
        val mappedSrc = mapSourceRectToDecodedBitmap(segment, decoded.width, decoded.height)
        val exact = segment.isExact1To1 &&
            mappedSrc.width == segment.destRect.width &&
            mappedSrc.height == segment.destRect.height
        val dst = Rect(segment.destRect.left, segment.destRect.top, segment.destRect.right, segment.destRect.bottom)
        if (segment.isScaledUp && !exact && mappedSrc.width > 0 && mappedSrc.height > 0) {
            val srcPixels = IntArray(mappedSrc.width * mappedSrc.height)
            decoded.getPixels(srcPixels, 0, mappedSrc.width, mappedSrc.left, mappedSrc.top, mappedSrc.width, mappedSrc.height)
            val upscaled = SlideshowPlanCalculator.resampleArgbBicubic(
                src = srcPixels,
                srcW = mappedSrc.width,
                srcH = mappedSrc.height,
                dstW = segment.destRect.width,
                dstH = segment.destRect.height
            )
            val outBmp = Bitmap.createBitmap(upscaled, segment.destRect.width, segment.destRect.height, Bitmap.Config.ARGB_8888)
            try {
                canvas.drawBitmap(outBmp, null, dst, Paint().apply { isFilterBitmap = false; isDither = false })
            } finally {
                outBmp.recycle()
            }
            return
        }
        val drawPaint = Paint().apply {
            isAntiAlias = !exact
            isFilterBitmap = !exact
            isDither = false
        }
        val src = Rect(mappedSrc.left, mappedSrc.top, mappedSrc.right, mappedSrc.bottom)
        canvas.drawBitmap(decoded, src, dst, drawPaint)
    }

    private fun inspectVideoTrack(videoFile: File): VideoTrackInfo? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(videoFile.absolutePath)
            val trackIdx = findTrackByPrefix(extractor, "video/")
            if (trackIdx < 0) return null
            val fmt = extractor.getTrackFormat(trackIdx)
            val rawW = runCatching { fmt.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(0)
            val rawH = runCatching { fmt.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(0)
            val cropL = if (fmt.containsKey("crop-left")) runCatching { fmt.getInteger("crop-left") }.getOrNull() else null
            val cropT = if (fmt.containsKey("crop-top")) runCatching { fmt.getInteger("crop-top") }.getOrNull() else null
            val cropR = if (fmt.containsKey("crop-right")) runCatching { fmt.getInteger("crop-right") }.getOrNull() else null
            val cropB = if (fmt.containsKey("crop-bottom")) runCatching { fmt.getInteger("crop-bottom") }.getOrNull() else null
            val sarW = if (fmt.containsKey("sar-width")) runCatching { fmt.getInteger("sar-width") }.getOrDefault(1) else 1
            val sarH = if (fmt.containsKey("sar-height")) runCatching { fmt.getInteger("sar-height") }.getOrDefault(1) else 1
            var rot = runCatching { fmt.getInteger(MediaFormat.KEY_ROTATION) }.getOrDefault(0)
            var durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L

            if (rot == 0 || durUs <= 0L) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(videoFile.absolutePath)
                    if (rot == 0) {
                        rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    }
                    if (durUs <= 0L) {
                        durUs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { mmr.release() }
                }
            }
            if (rawW <= 0 || rawH <= 0) return null
            val displayDim = PhotoDimension.fromVideoTrack(
                codedWidth = rawW,
                codedHeight = rawH,
                cropLeft = cropL,
                cropTop = cropT,
                cropRight = cropR,
                cropBottom = cropB,
                rotationDegrees = rot,
                sarNum = sarW,
                sarDen = sarH
            )
            return VideoTrackInfo(
                displayDimension = displayDim,
                durationUs = durUs.coerceAtLeast(0L),
                rotationDegrees = displayDim.rotationDegrees,
                cropSummary = if (cropL != null && cropR != null) "crop=($cropL,$cropT..$cropR,$cropB)" else "uncropped"
            )
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes a Live Photo MP4 clip via hardware MediaCodec onto an external OES SurfaceTexture
     * and renders real frames in order into [eglRenderer], looping smoothly if the slide duration
     * exceeds the clip duration and trimming cleanly if the clip is longer than the slide duration.
     *
     * Returns the exact number of video frames emitted for this segment (0 if decoder init fails,
     * allowing caller to fall back cleanly with explicit diagnostic logging).
     */
    private suspend fun renderLivePhotoVideoSegmentSurface(
        videoFile: File,
        videoRotationDegrees: Int,
        segment: SlideshowSegmentPlan,
        segmentFrames: Int,
        fps: Int,
        startEmittedFrames: Long,
        totalFrames: Long,
        eglRenderer: EglSurfaceRenderer,
        control: DownloadControlHandle,
        diag: DiagnosticRecorder,
        drainEncoder: () -> Unit,
        onProgress: (Int) -> Unit
    ): Int {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var surfaceTexture: SurfaceTexture? = null
        var decoderSurface: Surface? = null
        var oesTexId = 0
        var handlerThread: HandlerThread? = null

        try {
            extractor.setDataSource(videoFile.absolutePath)
            val videoTrackIdx = findTrackByPrefix(extractor, "video/")
            if (videoTrackIdx < 0) return 0
            extractor.selectTrack(videoTrackIdx)
            val trackFmt = extractor.getTrackFormat(videoTrackIdx)
            val mime = trackFmt.getString(MediaFormat.KEY_MIME) ?: return 0
            // Ensure MediaCodec applies rotation metadata into SurfaceTexture.getTransformMatrix consistently
            if (videoRotationDegrees != 0 && !trackFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                trackFmt.setInteger(MediaFormat.KEY_ROTATION, videoRotationDegrees)
            }

            handlerThread = HandlerThread("YuaDL-LivePhotoDec").apply { start() }
            val callbackHandler = Handler(handlerThread.looper)

            eglRenderer.makeCurrent()
            oesTexId = eglRenderer.createExternalOesTexture()
            surfaceTexture = SurfaceTexture(oesTexId)
            val frameLock = Object()
            var frameAvailable = false
            surfaceTexture.setOnFrameAvailableListener({
                synchronized(frameLock) {
                    frameAvailable = true
                    frameLock.notifyAll()
                }
            }, callbackHandler)
            decoderSurface = Surface(surfaceTexture)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(trackFmt, decoderSurface, null, 0)
            decoder.start()

            val decInfo = MediaCodec.BufferInfo()
            val texMatrix = FloatArray(16)
            var inputEos = false
            var outputEos = false
            var lastDecodedPtsUs = -1L
            var hasRenderedAtLeastOneFrame = false
            var loggedFirstMatrix = false
            var loopBaseUs = 0L
            var emittedInSeg = 0

            fun decodeNextFrameToTexture(): Boolean {
                var spin = 0
                while (!outputEos && spin < 200) {
                    spin++
                    if (!inputEos) {
                        val inIdx = decoder.dequeueInputBuffer(5_000L)
                        if (inIdx >= 0) {
                            val buf = decoder.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(buf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 10_000L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (segment.photoIndex < 3) {
                            diag.kv("liveDecOutFmt_slot${segment.photoIndex + 1}", decoder.outputFormat.toString())
                        }
                        continue
                    }
                    if (outIdx >= 0) {
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val doRender = decInfo.size > 0
                        if (doRender) {
                            synchronized(frameLock) { frameAvailable = false }
                        }
                        decoder.releaseOutputBuffer(outIdx, doRender)
                        if (doRender) {
                            synchronized(frameLock) {
                                val deadline = System.nanoTime() + 500_000_000L
                                while (!frameAvailable) {
                                    val waitMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                                    if (System.nanoTime() >= deadline) break
                                    frameLock.wait(waitMs)
                                }
                            }
                            eglRenderer.makeCurrent()
                            surfaceTexture.updateTexImage()
                            surfaceTexture.getTransformMatrix(texMatrix)
                            if (!loggedFirstMatrix && segment.photoIndex < 3) {
                                loggedFirstMatrix = true
                                diag.kv(
                                    "liveOesMatrix_slot${segment.photoIndex + 1}",
                                    "src=${segment.sourceWidth}x${segment.sourceHeight} dst=${segment.destRect.width}x${segment.destRect.height}@(${segment.destRect.left},${segment.destRect.top}) rot=$videoRotationDegrees " +
                                        "m=[${texMatrix.joinToString(",") { String.format(Locale.US, "%.2f", it) }}]"
                                )
                            }
                            lastDecodedPtsUs = decInfo.presentationTimeUs.coerceAtLeast(0L)
                            hasRenderedAtLeastOneFrame = true
                            if (isEos) outputEos = true
                            return true
                        }
                        if (isEos) {
                            outputEos = true
                            return false
                        }
                    }
                }
                return false
            }

            // Prime first frame
            decodeNextFrameToTexture()
            if (!hasRenderedAtLeastOneFrame) return 0

            for (f in 0 until segmentFrames) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return emittedInSeg

                val relTargetUs = (f.toLong() * 1_000_000L) / fps.toLong()
                var targetClipUs = (relTargetUs - loopBaseUs).coerceAtLeast(0L)

                while (lastDecodedPtsUs < targetClipUs) {
                    if (outputEos) {
                        // Loop live photo clip smoothly from timestamp 0
                        loopBaseUs = relTargetUs
                        targetClipUs = 0L
                        extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        decoder.flush()
                        inputEos = false
                        outputEos = false
                        lastDecodedPtsUs = -1L
                        if (!decodeNextFrameToTexture()) break
                    } else {
                        if (!decodeNextFrameToTexture()) {
                            if (outputEos) continue else break
                        }
                    }
                }

                drainEncoder()
                val ptsUs = SlideshowPlanCalculator.framePtsUs(startEmittedFrames + emittedInSeg.toLong(), fps)
                eglRenderer.makeCurrent()
                eglRenderer.renderExternalOesFrame(
                    oesTextureId = oesTexId,
                    texMatrix = texMatrix,
                    srcWidth = segment.sourceWidth,
                    srcHeight = segment.sourceHeight,
                    srcRect = segment.srcRect,
                    destRect = segment.destRect,
                    ptsUs = ptsUs,
                    isExact1To1 = segment.isExact1To1,
                    isScaledUp = segment.isScaledUp
                )
                emittedInSeg++
                drainEncoder()
                onProgress((((startEmittedFrames + emittedInSeg.toLong()) * 88L) / totalFrames).toInt().coerceIn(1, 88))
            }
            return emittedInSeg
        } catch (e: Exception) {
            diag.kv("liveDecError_slot${segment.photoIndex + 1}", "${e::class.simpleName}: ${e.message ?: "decode failed"}")
            return 0
        } finally {
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.release() }
            if (oesTexId != 0) runCatching { eglRenderer.deleteTexture(oesTexId) }
            runCatching { extractor.release() }
            runCatching { handlerThread?.quitSafely() }
        }
    }

    private fun probeAudioDurationMs(file: File): Long? {
        var extDurMs: Long? = null
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val idx = findTrackByPrefix(extractor, "audio/")
            if (idx >= 0) {
                val fmt = extractor.getTrackFormat(idx)
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    extDurMs = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).takeIf { it > 0L }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { extractor.release() }
        }

        var mmrDurMs: Long? = null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            mmrDurMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
        } catch (_: Exception) {
        } finally {
            runCatching { mmr.release() }
        }

        return extDurMs ?: mmrDurMs
    }

    private fun findTrackByPrefix(extractor: MediaExtractor, prefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun fmtPct(ratio: Double): String = String.format(Locale.US, "%.1f%%", ratio * 100.0)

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
