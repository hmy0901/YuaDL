package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowBitrateMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class PhotoDimension(
    val width: Int,
    val height: Int,
    val exifOrientation: Int = EXIF_ORIENTATION_NORMAL
) {
    companion object {
        const val EXIF_ORIENTATION_NORMAL = 1
        const val EXIF_ORIENTATION_TRANSPOSE = 5
        const val EXIF_ORIENTATION_ROTATE_90 = 6
        const val EXIF_ORIENTATION_TRANSVERSE = 7
        const val EXIF_ORIENTATION_ROTATE_270 = 8

        fun fromRawWithExif(rawWidth: Int, rawHeight: Int, exifOrientation: Int): PhotoDimension {
            val w = rawWidth.coerceAtLeast(1)
            val h = rawHeight.coerceAtLeast(1)
            return if (exifOrientation == EXIF_ORIENTATION_ROTATE_90 ||
                exifOrientation == EXIF_ORIENTATION_ROTATE_270 ||
                exifOrientation == EXIF_ORIENTATION_TRANSPOSE ||
                exifOrientation == EXIF_ORIENTATION_TRANSVERSE
            ) {
                PhotoDimension(width = h, height = w, exifOrientation = exifOrientation)
            } else {
                PhotoDimension(width = w, height = h, exifOrientation = exifOrientation)
            }
        }
    }
}

data class SourceRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class DestRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class RenderTile(
    val srcLeft: Int,
    val srcTop: Int,
    val srcWidth: Int,
    val srcHeight: Int,
    val dstLeftPx: Double,
    val dstTopPx: Double,
    val dstRightPx: Double,
    val dstBottomPx: Double,
    val ndcLeft: Float,
    val ndcRight: Float,
    val ndcTop: Float,
    val ndcBottom: Float
)

data class GlSurfaceLimits(
    val maxTextureSize: Int = 4096,
    val maxViewportWidth: Int = 4096,
    val maxViewportHeight: Int = 4096,
    val maxRenderbufferSize: Int = 4096,
    val glRenderer: String = "unknown",
    val glVersion: String = "unknown",
    val probed: Boolean = false
)

/**
 * Pure Kotlin snapshot of Android MediaCodecInfo.VideoCapabilities + EGL/GL limits for deterministic planning & testing.
 */
data class EncoderConstraint(
    val codecName: String,
    val mimeType: String,
    val isHardwareAccelerated: Boolean,
    val supportsSurfaceInput: Boolean,
    val supportsYuv420Flexible: Boolean,
    val minWidth: Int = 64,
    val maxWidth: Int = 8192,
    val minHeight: Int = 64,
    val maxHeight: Int = 8192,
    val widthAlignment: Int = 2,
    val heightAlignment: Int = 2,
    val minBitrateBps: Int = 500_000,
    val maxBitrateBps: Int = 100_000_000,
    val maxSupportedFps: Double = 60.0,
    val maxPixelsPerFrame: Long? = null,
    val glLimits: GlSurfaceLimits? = null
)

enum class SizeUnsupportedReason {
    SUPPORTED,
    EXCEEDS_WIDTH_RANGE,
    EXCEEDS_HEIGHT_RANGE,
    ALIGNMENT_MISMATCH,
    EXCEEDS_SIZE_OR_RATE_LIMIT,
    EXCEEDS_GL_VIEWPORT_LIMIT,
    DIMENSION_OVERFLOW,
    CODEC_CONFIGURE_REJECTED,
    NO_COMPATIBLE_ENCODER
}

data class SizeSupportCheckResult(
    val supported: Boolean,
    val reason: SizeUnsupportedReason = SizeUnsupportedReason.SUPPORTED,
    val detail: String = "",
    val maxFpsAtSize: Double? = null
)

fun interface SizeAndRateSupportChecker {
    fun check(width: Int, height: Int, fps: Int): SizeSupportCheckResult
}

data class FallbackCanvasCandidate(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val minEffectiveScale: Double,
    val maxEffectiveScale: Double,
    val minPixelRetentionRatio: Double,
    val averagePixelRetentionRatio: Double,
    val scaledDownPhotoCount: Int,
    val totalPhotoCount: Int,
    val estimatedFileSizeBytes: Long
)

data class CanvasBlockInfo(
    val reason: SizeUnsupportedReason,
    val detail: String,
    val requestedCanvasWidth: Long,
    val requestedCanvasHeight: Long,
    val candidates: List<FallbackCanvasCandidate>,
    val autoAspectCanvasIfSupported: Pair<Int, Int>? = null,
    val suggestedLowerFps: Int? = null,
    val suggestedOtherCodec: SlideshowVideoCodecPreference? = null
)

data class ComputedCanvasSize(
    val width: Long,
    val height: Long,
    val aspectA: Long? = null,
    val aspectB: Long? = null,
    val multiplierK: Long? = null,
    val overflowed: Boolean = false,
    val decisionNote: String = ""
)

enum class PlanAdjustmentCode {
    CANVAS_CLAMPED_TO_ENCODER_MAX,
    CANVAS_ALIGNED_TO_ENCODER,
    NO_UPSCALE_APPLIED_TO_ORIGINAL,
    FPS_CLAMPED_TO_ENCODER,
    BITRATE_CLAMPED_TO_ENCODER,
    CODEC_FALLBACK_TO_H264,
    FIXED_PRESET_DISABLES_ORIGINAL_1TO1,
    USER_APPROVED_DOWNSCALE_FALLBACK,
    CANVAS_BLOCKED_HARDWARE_UNSUPPORTED
}

data class PlanAdjustment(
    val code: PlanAdjustmentCode,
    val requested: String,
    val actual: String
)

data class SlideshowSegmentPlan(
    val photoIndex: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val startFrame: Long,
    val frameCount: Int,
    val startMs: Long,
    val durationMs: Long,
    val srcRect: SourceRect,
    val destRect: DestRect,
    val effectiveScaleX: Double,
    val effectiveScaleY: Double,
    val pixelRetentionRatio: Double,
    val isExact1To1: Boolean,
    val isScaledDown: Boolean,
    val isScaledUp: Boolean,
    val isCropped: Boolean
)

data class SlideshowPlan(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val requestedCanvasWidth: Long,
    val requestedCanvasHeight: Long,
    val maxSourceWidth: Int,
    val maxSourceHeight: Int,
    val effectiveFitMode: SlideshowCanvasFitMode,
    val aspectDecisionNote: String,
    val fps: Int,
    val totalVideoFrames: Long,
    val videoBitrateBps: Int,
    val audioBitrateBps: Int,
    val estimatedFileSizeBytes: Long,
    val videoCodec: SlideshowVideoCodecPreference,
    val totalDurationMs: Long,
    val effectiveSecondsPerPhoto: Double,
    val includeAudio: Boolean,
    val audioTrimMs: Long?,
    val audioLoopCount: Int,
    val segments: List<SlideshowSegmentPlan>,
    val adjustments: List<PlanAdjustment> = emptyList(),
    val isBlockedByHardware: Boolean = false,
    val blockInfo: CanvasBlockInfo? = null,
    val usedApprovedDownscaleFallback: Boolean = false
) {
    val minRenderedWidth: Int get() = segments.minOfOrNull { it.destRect.width } ?: 0
    val maxRenderedWidth: Int get() = segments.maxOfOrNull { it.destRect.width } ?: 0
    val minRenderedHeight: Int get() = segments.minOfOrNull { it.destRect.height } ?: 0
    val maxRenderedHeight: Int get() = segments.maxOfOrNull { it.destRect.height } ?: 0
    val minEffectiveScale: Double get() = segments.minOfOrNull { min(it.effectiveScaleX, it.effectiveScaleY) } ?: 1.0
    val maxEffectiveScale: Double get() = segments.maxOfOrNull { max(it.effectiveScaleX, it.effectiveScaleY) } ?: 1.0
    val minPixelRetentionRatio: Double get() = segments.minOfOrNull { it.pixelRetentionRatio } ?: 1.0
    val averagePixelRetentionRatio: Double get() = if (segments.isEmpty()) 1.0 else segments.map { it.pixelRetentionRatio }.average()
    val anyScaledDown: Boolean get() = segments.any { it.isScaledDown }
    val anyScaledUp: Boolean get() = segments.any { it.isScaledUp }
    val anyCropped: Boolean get() = segments.any { it.isCropped }
    val allExact1To1: Boolean get() = segments.isNotEmpty() && segments.all { it.isExact1To1 }
    val allOriginalResolutionPreserved: Boolean get() = segments.isNotEmpty() && !anyScaledDown && !anyCropped
}

/**
 * Pure Kotlin planner for high-quality local slideshow synthesis.
 *
 * Beta.7 guarantees:
 * - Three explicit canvas fit modes:
 *   1. PRESERVE_ORIGINAL_PIXELS (default with ORIGINAL_MAX): extends canvas with black background to hold
 *      EVERY photo at exact 1:1 native pixels (Wmax/Hmax after EXIF), using Long-safe ratio/alignment math
 *      (e.g., 3240x2160 -> 9:16 = 3240x5760; 1920x1080 -> 9:16 = 1926x3424). Never hardcodes a 4K cap or
 *      long-edge 3240 ceiling, and never silently downscales when hardware cannot encode the requested canvas.
 *   2. FIT_CANVAS: aspect-preserving letterbox/pillarbox fit without cropping.
 *   3. FILL_CANVAS_CROP: explicit centered crop filling the full output canvas.
 * - Fixed resolution presets (720p/1080p/2K/4K) cannot simultaneously promise 1:1 original preservation.
 * - Frame-exact cumulative segment scheduling & exact rational PTS ((frameIndex * 1_000_000L) / fps)
 *   guarantee zero frame loss and exact match to planned/music duration across all 58+ photos.
 * - Pure-Kotlin tiled rendering geometry supports textures larger than GL_MAX_TEXTURE_SIZE without blurring.
 */
object SlideshowPlanCalculator {

    private const val MAX_REASONABLE_CANVAS_DIM = 65_536L

    fun aspectRatioPairFor(orientation: SlideshowCanvasOrientation): Pair<Long, Long>? = when (orientation) {
        SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS -> null
        SlideshowCanvasOrientation.PORTRAIT_9_16 -> 9L to 16L
        SlideshowCanvasOrientation.PORTRAIT_3_4 -> 3L to 4L
        SlideshowCanvasOrientation.LANDSCAPE_16_9 -> 16L to 9L
        SlideshowCanvasOrientation.LANDSCAPE_3_2 -> 3L to 2L
        SlideshowCanvasOrientation.SQUARE_1_1 -> 1L to 1L
    }

    fun defaultConstraintChecker(constraint: EncoderConstraint?): SizeAndRateSupportChecker =
        SizeAndRateSupportChecker { width, height, fps ->
            if (width <= 0 || height <= 0) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.DIMENSION_OVERFLOW,
                    detail = "Non-positive canvas dimensions ${width}x${height}"
                )
            }
            if (constraint == null) {
                if ((width and 1) != 0 || (height and 1) != 0) {
                    return@SizeAndRateSupportChecker SizeSupportCheckResult(
                        supported = false,
                        reason = SizeUnsupportedReason.ALIGNMENT_MISMATCH,
                        detail = "Dimensions ${width}x${height} must be even (YUV420)"
                    )
                }
                return@SizeAndRateSupportChecker SizeSupportCheckResult(supported = true, maxFpsAtSize = fps.toDouble())
            }
            if (width < constraint.minWidth || width > constraint.maxWidth) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_WIDTH_RANGE,
                    detail = "Width $width outside encoder range ${constraint.minWidth}..${constraint.maxWidth}"
                )
            }
            if (height < constraint.minHeight || height > constraint.maxHeight) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_HEIGHT_RANGE,
                    detail = "Height $height outside encoder range ${constraint.minHeight}..${constraint.maxHeight}"
                )
            }
            val wAlign = constraint.widthAlignment.coerceAtLeast(2)
            val hAlign = constraint.heightAlignment.coerceAtLeast(2)
            if (width % wAlign != 0 || height % hAlign != 0) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.ALIGNMENT_MISMATCH,
                    detail = "${width}x${height} does not satisfy encoder alignment ${wAlign}x${hAlign}"
                )
            }
            if (constraint.maxPixelsPerFrame != null && width.toLong() * height.toLong() > constraint.maxPixelsPerFrame) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_SIZE_OR_RATE_LIMIT,
                    detail = "${width}x${height} exceeds encoder max pixel count ${constraint.maxPixelsPerFrame}"
                )
            }
            if (fps.toDouble() > constraint.maxSupportedFps + 0.01) {
                return@SizeAndRateSupportChecker SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.EXCEEDS_SIZE_OR_RATE_LIMIT,
                    detail = "${fps}fps exceeds encoder max ${constraint.maxSupportedFps}fps",
                    maxFpsAtSize = constraint.maxSupportedFps
                )
            }
            val gl = constraint.glLimits
            if (gl != null && gl.probed) {
                if (width > gl.maxViewportWidth || height > gl.maxViewportHeight) {
                    return@SizeAndRateSupportChecker SizeSupportCheckResult(
                        supported = false,
                        reason = SizeUnsupportedReason.EXCEEDS_GL_VIEWPORT_LIMIT,
                        detail = "${width}x${height} exceeds GL_MAX_VIEWPORT_DIMS ${gl.maxViewportWidth}x${gl.maxViewportHeight}"
                    )
                }
            }
            SizeSupportCheckResult(supported = true, maxFpsAtSize = constraint.maxSupportedFps)
        }

    fun buildPlan(
        photoDimensions: List<PhotoDimension>,
        options: SlideshowComposeOptions,
        audioDurationMs: Long?,
        encoderConstraint: EncoderConstraint? = null,
        supportChecker: SizeAndRateSupportChecker? = null,
        alternateCodecConstraint: EncoderConstraint? = null,
        alternateCodecChecker: SizeAndRateSupportChecker? = null
    ): SlideshowPlan {
        require(photoDimensions.isNotEmpty()) { "At least one photo is required for slideshow composition" }

        val validDims = photoDimensions.map {
            PhotoDimension(it.width.coerceAtLeast(1), it.height.coerceAtLeast(1), it.exifOrientation)
        }
        val maxSourceW = validDims.maxOf { it.width }
        val maxSourceH = validDims.maxOf { it.height }

        val adjustments = mutableListOf<PlanAdjustment>()
        val checker = supportChecker ?: defaultConstraintChecker(encoderConstraint)

        val requestedFps = options.fps.coerceIn(10, 60)
        val effectiveFps = if (encoderConstraint != null && requestedFps > encoderConstraint.maxSupportedFps) {
            val clamped = encoderConstraint.maxSupportedFps.toInt().coerceIn(10, 60)
            adjustments += PlanAdjustment(
                code = PlanAdjustmentCode.FPS_CLAMPED_TO_ENCODER,
                requested = "${requestedFps}fps",
                actual = "${clamped}fps"
            )
            clamped
        } else {
            requestedFps
        }

        val effectiveCodec = when {
            encoderConstraint?.mimeType?.contains("avc", ignoreCase = true) == true &&
                options.videoCodec == SlideshowVideoCodecPreference.HEVC -> {
                adjustments += PlanAdjustment(
                    code = PlanAdjustmentCode.CODEC_FALLBACK_TO_H264,
                    requested = "HEVC",
                    actual = "H.264"
                )
                SlideshowVideoCodecPreference.H264
            }
            else -> options.videoCodec
        }

        // Enforce mutual-consistency rule: fixed resolution presets (720p/1080p/2K/4K) cannot promise
        // original-resolution preservation (neither unified display nor strict 1:1).
        val effectiveFitMode = if (options.resolutionPreset != SlideshowResolutionPreset.ORIGINAL_MAX &&
            isPreserveQualityMode(options.canvasFitMode)
        ) {
            adjustments += PlanAdjustment(
                code = PlanAdjustmentCode.FIXED_PRESET_DISABLES_ORIGINAL_1TO1,
                requested = "${options.resolutionPreset.name}+${options.canvasFitMode.name}",
                actual = "${options.resolutionPreset.name}+FIT_CANVAS"
            )
            SlideshowCanvasFitMode.FIT_CANVAS
        } else {
            options.canvasFitMode
        }

        val wAlign = (encoderConstraint?.widthAlignment ?: 2).coerceAtLeast(2)
        val hAlign = (encoderConstraint?.heightAlignment ?: 2).coerceAtLeast(2)
        val minW = (encoderConstraint?.minWidth ?: 2).coerceAtLeast(2)
        val minH = (encoderConstraint?.minHeight ?: 2).coerceAtLeast(2)

        // Frame-exact duration & audio scheduling
        val hasAudio = audioDurationMs != null && audioDurationMs > 0L && options.musicPolicy != MusicLengthPolicy.NO_AUDIO
        val requestedPerPhotoMs = (options.secondsPerPhoto.coerceIn(0.8, 15.0) * 1000.0).roundToLong()
        val desiredTotalDurationMs = when {
            options.musicPolicy == MusicLengthPolicy.MATCH_MUSIC_DURATION && hasAudio -> audioDurationMs!!
            else -> requestedPerPhotoMs * validDims.size.toLong()
        }
        val totalVideoFrames = ((desiredTotalDurationMs * effectiveFps.toLong() + 500L) / 1000L)
            .coerceAtLeast(validDims.size.toLong())
        val totalDurationMs = (totalVideoFrames * 1000L) / effectiveFps.toLong()
        val effectiveSecondsPerPhoto = (totalDurationMs.toDouble() / validDims.size.toDouble()) / 1000.0

        val audioLoopCount = if (!hasAudio) {
            0
        } else {
            val dur = audioDurationMs!!
            if (options.musicPolicy == MusicLengthPolicy.MATCH_MUSIC_DURATION) {
                1
            } else {
                max(1, ((totalDurationMs + dur - 1L) / dur).toInt())
            }
        }
        val audioBr = if (hasAudio) 128_000 else 0

        // Compute canvas dimensions according to fit mode & preset
        var finalCanvasW: Int
        var finalCanvasH: Int
        var requestedCanvasWLong: Long
        var requestedCanvasHLong: Long
        var aspectDecisionNote: String
        var isBlockedByHardware = false
        var blockInfo: CanvasBlockInfo? = null
        var usedApprovedDownscaleFallback = false

        if (isPreserveQualityMode(effectiveFitMode)) {
            val computed = computeOriginalPreserveCanvasSize(
                photoDimensions = validDims,
                orientation = options.canvasOrientation,
                alignW = wAlign.toLong(),
                alignH = hAlign.toLong(),
                minW = minW.toLong(),
                minH = minH.toLong()
            )
            requestedCanvasWLong = computed.width
            requestedCanvasHLong = computed.height
            aspectDecisionNote = computed.decisionNote

            val supportCheck = if (computed.overflowed ||
                computed.width > MAX_REASONABLE_CANVAS_DIM ||
                computed.height > MAX_REASONABLE_CANVAS_DIM ||
                computed.width > Int.MAX_VALUE.toLong() ||
                computed.height > Int.MAX_VALUE.toLong()
            ) {
                SizeSupportCheckResult(
                    supported = false,
                    reason = SizeUnsupportedReason.DIMENSION_OVERFLOW,
                    detail = "Requested preserve-quality canvas ${computed.width}x${computed.height} overflows safe video encoding bounds"
                )
            } else {
                checker.check(computed.width.toInt(), computed.height.toInt(), effectiveFps)
            }

            if (supportCheck.supported) {
                finalCanvasW = computed.width.toInt()
                finalCanvasH = computed.height.toInt()
            } else {
                val candidates = generateFallbackCandidates(
                    photoDimensions = validDims,
                    orientation = options.canvasOrientation,
                    requestedWidthLong = computed.width,
                    requestedHeightLong = computed.height,
                    fps = effectiveFps,
                    codec = effectiveCodec,
                    options = options,
                    totalDurationMs = totalDurationMs,
                    audioBitrateBps = audioBr,
                    encoderConstraint = encoderConstraint,
                    checker = checker,
                    targetFitMode = effectiveFitMode
                )

                val autoAspectCanvas = if (options.canvasOrientation != SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS) {
                    val autoComputed = computeOriginalPreserveCanvasSize(
                        photoDimensions = validDims,
                        orientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                        alignW = wAlign.toLong(),
                        alignH = hAlign.toLong(),
                        minW = minW.toLong(),
                        minH = minH.toLong()
                    )
                    if (!autoComputed.overflowed &&
                        autoComputed.width <= Int.MAX_VALUE.toLong() &&
                        autoComputed.height <= Int.MAX_VALUE.toLong() &&
                        checker.check(autoComputed.width.toInt(), autoComputed.height.toInt(), effectiveFps).supported
                    ) {
                        autoComputed.width.toInt() to autoComputed.height.toInt()
                    } else null
                } else null

                val suggestedLowerFps = if (!computed.overflowed &&
                    computed.width <= MAX_REASONABLE_CANVAS_DIM &&
                    computed.height <= MAX_REASONABLE_CANVAS_DIM
                ) {
                    listOf(30, 24)
                        .filter { it < effectiveFps }
                        .firstOrNull { lower -> checker.check(computed.width.toInt(), computed.height.toInt(), lower).supported }
                } else null

                val suggestedOtherCodec = if (!computed.overflowed &&
                    alternateCodecConstraint != null &&
                    computed.width <= MAX_REASONABLE_CANVAS_DIM &&
                    computed.height <= MAX_REASONABLE_CANVAS_DIM
                ) {
                    val altChecker = alternateCodecChecker ?: defaultConstraintChecker(alternateCodecConstraint)
                    val altComputed = computeOriginalPreserveCanvasSize(
                        photoDimensions = validDims,
                        orientation = options.canvasOrientation,
                        alignW = alternateCodecConstraint.widthAlignment.coerceAtLeast(2).toLong(),
                        alignH = alternateCodecConstraint.heightAlignment.coerceAtLeast(2).toLong(),
                        minW = alternateCodecConstraint.minWidth.coerceAtLeast(2).toLong(),
                        minH = alternateCodecConstraint.minHeight.coerceAtLeast(2).toLong()
                    )
                    if (!altComputed.overflowed &&
                        altComputed.width <= Int.MAX_VALUE.toLong() &&
                        altComputed.height <= Int.MAX_VALUE.toLong() &&
                        altChecker.check(altComputed.width.toInt(), altComputed.height.toInt(), effectiveFps).supported
                    ) {
                        if (alternateCodecConstraint.mimeType.contains("hevc", ignoreCase = true)) {
                            SlideshowVideoCodecPreference.HEVC
                        } else {
                            SlideshowVideoCodecPreference.H264
                        }
                    } else null
                } else null

                val builtBlockInfo = CanvasBlockInfo(
                    reason = supportCheck.reason,
                    detail = supportCheck.detail,
                    requestedCanvasWidth = computed.width,
                    requestedCanvasHeight = computed.height,
                    candidates = candidates,
                    autoAspectCanvasIfSupported = autoAspectCanvas,
                    suggestedLowerFps = suggestedLowerFps,
                    suggestedOtherCodec = suggestedOtherCodec
                )

                val approvedW = options.approvedFallbackCanvasWidth
                val approvedH = options.approvedFallbackCanvasHeight
                val approvedCand = when {
                    !options.allowDownscaleFallback -> null
                    approvedW != null && approvedH != null && approvedW > 0 && approvedH > 0 &&
                        checker.check(approvedW, approvedH, effectiveFps).supported -> approvedW to approvedH
                    approvedW == null && approvedH == null && candidates.isNotEmpty() ->
                        candidates.first().canvasWidth to candidates.first().canvasHeight
                    else -> null
                }

                if (approvedCand != null) {
                    finalCanvasW = approvedCand.first
                    finalCanvasH = approvedCand.second
                    usedApprovedDownscaleFallback = true
                    adjustments += PlanAdjustment(
                        code = PlanAdjustmentCode.USER_APPROVED_DOWNSCALE_FALLBACK,
                        requested = "${computed.width}x${computed.height}",
                        actual = "${finalCanvasW}x${finalCanvasH}"
                    )
                } else {
                    isBlockedByHardware = true
                    blockInfo = builtBlockInfo
                    finalCanvasW = computed.width.coerceIn(minW.toLong(), MAX_REASONABLE_CANVAS_DIM).toInt()
                    finalCanvasH = computed.height.coerceIn(minH.toLong(), MAX_REASONABLE_CANVAS_DIM).toInt()
                    adjustments += PlanAdjustment(
                        code = PlanAdjustmentCode.CANVAS_BLOCKED_HARDWARE_UNSUPPORTED,
                        requested = "${computed.width}x${computed.height}",
                        actual = supportCheck.reason.name
                    )
                }
            }
        } else {
            // FIT_CANVAS or FILL_CANVAS_CROP (on fixed preset 720p/1080p/2K/4K or ORIGINAL_MAX)
            val (rawW, rawH, rawNote) = computeRawScaledCanvasSize(
                photoDimensions = validDims,
                preset = options.resolutionPreset,
                orientation = options.canvasOrientation,
                adjustmentsOut = adjustments
            )
            requestedCanvasWLong = rawW.toLong()
            requestedCanvasHLong = rawH.toLong()
            aspectDecisionNote = rawNote

            val alignedW = alignDown(rawW, wAlign).coerceAtLeast(alignUp(minW, wAlign))
            val alignedH = alignDown(rawH, hAlign).coerceAtLeast(alignUp(minH, hAlign))
            val checkAligned = checker.check(alignedW, alignedH, effectiveFps)

            if (checkAligned.supported) {
                finalCanvasW = alignedW
                finalCanvasH = alignedH
                if (alignedW != rawW || alignedH != rawH) {
                    adjustments += PlanAdjustment(
                        code = PlanAdjustmentCode.CANVAS_ALIGNED_TO_ENCODER,
                        requested = "${rawW}x${rawH}",
                        actual = "${alignedW}x${alignedH}"
                    )
                }
            } else {
                // Clamp proportionally to largest hardware-supported size preserving ratio
                val candidates = generateFallbackCandidates(
                    photoDimensions = validDims,
                    orientation = options.canvasOrientation,
                    requestedWidthLong = rawW.toLong(),
                    requestedHeightLong = rawH.toLong(),
                    fps = effectiveFps,
                    codec = effectiveCodec,
                    options = options,
                    totalDurationMs = totalDurationMs,
                    audioBitrateBps = audioBr,
                    encoderConstraint = encoderConstraint,
                    checker = checker,
                    targetFitMode = effectiveFitMode
                )
                val bestCand = candidates.firstOrNull()
                if (bestCand != null) {
                    finalCanvasW = bestCand.canvasWidth
                    finalCanvasH = bestCand.canvasHeight
                    adjustments += PlanAdjustment(
                        code = PlanAdjustmentCode.CANVAS_CLAMPED_TO_ENCODER_MAX,
                        requested = "${rawW}x${rawH}",
                        actual = "${finalCanvasW}x${finalCanvasH}"
                    )
                } else {
                    isBlockedByHardware = true
                    blockInfo = CanvasBlockInfo(
                        reason = checkAligned.reason,
                        detail = checkAligned.detail,
                        requestedCanvasWidth = rawW.toLong(),
                        requestedCanvasHeight = rawH.toLong(),
                        candidates = emptyList()
                    )
                    finalCanvasW = alignedW
                    finalCanvasH = alignedH
                    adjustments += PlanAdjustment(
                        code = PlanAdjustmentCode.CANVAS_BLOCKED_HARDWARE_UNSUPPORTED,
                        requested = "${rawW}x${rawH}",
                        actual = checkAligned.reason.name
                    )
                }
            }
        }

        val rawBitrateBps = computeTargetBitrateBps(
            width = finalCanvasW,
            height = finalCanvasH,
            fps = effectiveFps,
            codec = effectiveCodec,
            bitrateMode = options.bitrateMode,
            manualBitrateMbps = options.manualBitrateMbps
        )
        val minBr = encoderConstraint?.minBitrateBps ?: 500_000
        val maxBr = encoderConstraint?.maxBitrateBps ?: 100_000_000
        val finalBitrateBps = rawBitrateBps.coerceIn(minBr, maxBr)
        if (finalBitrateBps != rawBitrateBps) {
            adjustments += PlanAdjustment(
                code = PlanAdjustmentCode.BITRATE_CLAMPED_TO_ENCODER,
                requested = "${rawBitrateBps / 1_000_000} Mbps",
                actual = "${finalBitrateBps / 1_000_000} Mbps"
            )
        }

        val estimatedBytes = estimateFileSizeBytes(finalBitrateBps, audioBr, totalDurationMs)

        // Frame-exact cumulative segment placement
        val segments = buildSegments(
            photoDimensions = validDims,
            canvasW = finalCanvasW,
            canvasH = finalCanvasH,
            effectiveFitMode = effectiveFitMode,
            noUpscaleFit = usedApprovedDownscaleFallback,
            fps = effectiveFps,
            totalVideoFrames = totalVideoFrames
        )

        return SlideshowPlan(
            canvasWidth = finalCanvasW,
            canvasHeight = finalCanvasH,
            requestedCanvasWidth = requestedCanvasWLong,
            requestedCanvasHeight = requestedCanvasHLong,
            maxSourceWidth = maxSourceW,
            maxSourceHeight = maxSourceH,
            effectiveFitMode = effectiveFitMode,
            aspectDecisionNote = aspectDecisionNote,
            fps = effectiveFps,
            totalVideoFrames = totalVideoFrames,
            videoBitrateBps = finalBitrateBps,
            audioBitrateBps = audioBr,
            estimatedFileSizeBytes = estimatedBytes,
            videoCodec = effectiveCodec,
            totalDurationMs = totalDurationMs,
            effectiveSecondsPerPhoto = effectiveSecondsPerPhoto,
            includeAudio = hasAudio,
            audioTrimMs = if (hasAudio) totalDurationMs else null,
            audioLoopCount = audioLoopCount,
            segments = segments,
            adjustments = adjustments,
            isBlockedByHardware = isBlockedByHardware,
            blockInfo = blockInfo,
            usedApprovedDownscaleFallback = usedApprovedDownscaleFallback
        )
    }

    /**
     * Exact Long-safe canvas computation for PRESERVE_ORIGINAL_PIXELS mode:
     * - Fixed aspect a:b (reduced): k >= max(ceil(Wmax/a), ceil(Hmax/b)),
     *   stepped upward to satisfy BOTH alignW and alignH simultaneously.
     * - AUTO_MATCH_PHOTOS: minimum aligned enclosing canvas ceil_align(Wmax) x ceil_align(Hmax)
     *   so EVERY photo fits at exact 1:1 pixels with zero downscaling and minimum black area.
     */
    fun computeOriginalPreserveCanvasSize(
        photoDimensions: List<PhotoDimension>,
        orientation: SlideshowCanvasOrientation,
        alignW: Long = 2L,
        alignH: Long = 2L,
        minW: Long = 2L,
        minH: Long = 2L
    ): ComputedCanvasSize {
        val valid = photoDimensions.filter { it.width > 0 && it.height > 0 }
        val wMax = (valid.maxOfOrNull { it.width } ?: 1080).toLong()
        val hMax = (valid.maxOfOrNull { it.height } ?: 1920).toLong()
        val aw = alignW.coerceAtLeast(2L)
        val ah = alignH.coerceAtLeast(2L)

        val ratio = aspectRatioPairFor(orientation)
            ?: return computeAutoPreserveCanvasLong(wMax, hMax, aw, ah, minW, minH)

        return computeRatioCanvasLong(
            wMax = wMax,
            hMax = hMax,
            rawA = ratio.first,
            rawB = ratio.second,
            alignW = aw,
            alignH = ah,
            minW = minW,
            minH = minH
        )
    }

    fun computeAutoPreserveCanvasLong(
        wMax: Long,
        hMax: Long,
        alignW: Long = 2L,
        alignH: Long = 2L,
        minW: Long = 2L,
        minH: Long = 2L
    ): ComputedCanvasSize {
        val aw = alignW.coerceAtLeast(2L)
        val ah = alignH.coerceAtLeast(2L)
        val cw = safeAlignUpLong(maxOf(wMax, minW), aw)
        val ch = safeAlignUpLong(maxOf(hMax, minH), ah)
        if (cw == null || ch == null || cw > Int.MAX_VALUE.toLong() || ch > Int.MAX_VALUE.toLong()) {
            return ComputedCanvasSize(
                width = cw ?: Long.MAX_VALUE,
                height = ch ?: Long.MAX_VALUE,
                overflowed = true,
                decisionNote = "AUTO_MIN_ENCLOSING_OVERFLOW(Wmax=$wMax,Hmax=$hMax)"
            )
        }
        return ComputedCanvasSize(
            width = cw,
            height = ch,
            overflowed = false,
            decisionNote = "AUTO_MIN_ENCLOSING_1TO1(Wmax=$wMax,Hmax=$hMax,align=${aw}x${ah})"
        )
    }

    fun computeRatioCanvasLong(
        wMax: Long,
        hMax: Long,
        rawA: Long,
        rawB: Long,
        alignW: Long = 2L,
        alignH: Long = 2L,
        minW: Long = 2L,
        minH: Long = 2L
    ): ComputedCanvasSize {
        require(rawA > 0L && rawB > 0L) { "Aspect ratio must be positive" }
        val g = gcdLong(rawA, rawB)
        val a = rawA / g
        val b = rawB / g
        val aw = alignW.coerceAtLeast(2L)
        val ah = alignH.coerceAtLeast(2L)

        val effW = maxOf(wMax, minW)
        val effH = maxOf(hMax, minH)
        val kW = ceilDivLong(effW, a)
        val kH = ceilDivLong(effH, b)
        val kMin = maxOf(kW, kH)

        val stepW = aw / gcdLong(a, aw)
        val stepH = ah / gcdLong(b, ah)
        val kStep = safeLcmLong(stepW, stepH)
            ?: return ComputedCanvasSize(
                width = Long.MAX_VALUE,
                height = Long.MAX_VALUE,
                aspectA = a,
                aspectB = b,
                overflowed = true,
                decisionNote = "RATIO_ALIGNMENT_OVERFLOW(${a}:${b},align=${aw}x${ah})"
            )

        val stepsNeeded = ceilDivLong(kMin, kStep)
        val k = safeMulLong(stepsNeeded, kStep)
        val cw = k?.let { safeMulLong(a, it) }
        val ch = k?.let { safeMulLong(b, it) }
        val overflowed = k == null || cw == null || ch == null ||
            cw > Int.MAX_VALUE.toLong() || ch > Int.MAX_VALUE.toLong()

        return ComputedCanvasSize(
            width = cw ?: Long.MAX_VALUE,
            height = ch ?: Long.MAX_VALUE,
            aspectA = a,
            aspectB = b,
            multiplierK = k,
            overflowed = overflowed,
            decisionNote = "EXACT_RATIO_1TO1(${a}:${b},k=${k ?: -1},align=${aw}x${ah},Wmax=$wMax,Hmax=$hMax)"
        )
    }

    private fun generateFallbackCandidates(
        photoDimensions: List<PhotoDimension>,
        orientation: SlideshowCanvasOrientation,
        requestedWidthLong: Long,
        requestedHeightLong: Long,
        fps: Int,
        codec: SlideshowVideoCodecPreference,
        options: SlideshowComposeOptions,
        totalDurationMs: Long,
        audioBitrateBps: Int,
        encoderConstraint: EncoderConstraint?,
        checker: SizeAndRateSupportChecker,
        targetFitMode: SlideshowCanvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS
    ): List<FallbackCanvasCandidate> {
        val wAlign = (encoderConstraint?.widthAlignment ?: 2).coerceAtLeast(2)
        val hAlign = (encoderConstraint?.heightAlignment ?: 2).coerceAtLeast(2)
        val minW = (encoderConstraint?.minWidth ?: 64).coerceAtLeast(2)
        val minH = (encoderConstraint?.minHeight ?: 64).coerceAtLeast(2)
        val glMaxW = encoderConstraint?.glLimits?.takeIf { it.probed }?.maxViewportWidth ?: Int.MAX_VALUE
        val glMaxH = encoderConstraint?.glLimits?.takeIf { it.probed }?.maxViewportHeight ?: Int.MAX_VALUE
        val capW = minOf(encoderConstraint?.maxWidth ?: 8192, glMaxW).coerceAtLeast(minW)
        val capH = minOf(encoderConstraint?.maxHeight ?: 8192, glMaxH).coerceAtLeast(minH)

        val candidateDims = linkedSetOf<Pair<Int, Int>>()
        val ratioPair = aspectRatioPairFor(orientation)

        if (ratioPair != null) {
            val g = gcdLong(ratioPair.first, ratioPair.second)
            val a = ratioPair.first / g
            val b = ratioPair.second / g
            val stepW = wAlign.toLong() / gcdLong(a, wAlign.toLong())
            val stepH = hAlign.toLong() / gcdLong(b, hAlign.toLong())
            val kStep = safeLcmLong(stepW, stepH) ?: 2L

            val kMinBound = maxOf(ceilDivLong(minW.toLong(), a), ceilDivLong(minH.toLong(), b))
            val reqKCap = if (requestedWidthLong in 1L until Long.MAX_VALUE && requestedHeightLong in 1L until Long.MAX_VALUE) {
                minOf(requestedWidthLong / a, requestedHeightLong / b).coerceAtLeast(kMinBound)
            } else {
                Long.MAX_VALUE
            }
            val kMaxBound = minOf(capW.toLong() / a, capH.toLong() / b, reqKCap)
            val kUpperStep = (kMaxBound / kStep)
            val kLowerStep = ceilDivLong(kMinBound, kStep)

            if (kUpperStep >= kLowerStep) {
                // Binary search largest supported step in [kLowerStep..kUpperStep]
                var lo = kLowerStep
                var hi = kUpperStep
                var bestStep = -1L
                while (lo <= hi) {
                    val mid = lo + (hi - lo) / 2L
                    val k = mid * kStep
                    val w = (a * k).toInt()
                    val h = (b * k).toInt()
                    if (checker.check(w, h, fps).supported) {
                        bestStep = mid
                        lo = mid + 1L
                    } else {
                        hi = mid - 1L
                    }
                }
                if (bestStep >= kLowerStep) {
                    val maxK = bestStep * kStep
                    candidateDims += (a * maxK).toInt() to (b * maxK).toInt()

                    // Add well-known standard step-downs strictly smaller than maxK that also pass checker
                    val targetLongEdges = listOf(4320L, 3840L, 2560L, 1920L, 1280L)
                    val longRatio = maxOf(a, b)
                    for (targetLong in targetLongEdges) {
                        val targetStep = ((targetLong / longRatio) / kStep).coerceIn(kLowerStep, bestStep)
                        val k = targetStep * kStep
                        val w = (a * k).toInt()
                        val h = (b * k).toInt()
                        if (checker.check(w, h, fps).supported) {
                            candidateDims += w to h
                        }
                    }
                }
            }
        } else {
            // AUTO aspect ratio: preserve Wmax:Hmax aspect proportionally while honoring encoder alignment
            val aspect = if (requestedHeightLong > 0L) {
                requestedWidthLong.toDouble() / requestedHeightLong.toDouble()
            } else 1.0

            fun alignedAtScale(maxEdgeW: Int, maxEdgeH: Int): Pair<Int, Int>? {
                val (rawW, rawH) = if (maxEdgeW.toDouble() / maxEdgeH.toDouble() > aspect) {
                    (maxEdgeH * aspect).roundToInt() to maxEdgeH
                } else {
                    maxEdgeW to (maxEdgeW / aspect).roundToInt()
                }
                val aw = alignDown(rawW, wAlign).coerceIn(alignUp(minW, wAlign), alignDown(capW, wAlign))
                val ah = alignDown(rawH, hAlign).coerceIn(alignUp(minH, hAlign), alignDown(capH, hAlign))
                return if (aw >= minW && ah >= minH) aw to ah else null
            }

            val effCapW = if (requestedWidthLong in 1L..capW.toLong()) requestedWidthLong.toInt() else capW
            val effCapH = if (requestedHeightLong in 1L..capH.toLong()) requestedHeightLong.toInt() else capH

            // Binary search scale in 1/1000 increments from 10..1000
            var lo = 10
            var hi = 1000
            var bestPair: Pair<Int, Int>? = null
            while (lo <= hi) {
                val mid = (lo + hi) / 2
                val frac = mid / 1000.0
                val p = alignedAtScale((effCapW * frac).roundToInt().coerceAtLeast(minW), (effCapH * frac).roundToInt().coerceAtLeast(minH))
                if (p != null && checker.check(p.first, p.second, fps).supported) {
                    bestPair = p
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (bestPair != null) {
                candidateDims += bestPair
                listOf(0.85, 0.70, 0.55, 0.40).forEach { factor ->
                    val sw = alignDown((bestPair.first * factor).roundToInt(), wAlign)
                    val sh = alignDown((bestPair.second * factor).roundToInt(), hAlign)
                    if (sw >= minW && sh >= minH && checker.check(sw, sh, fps).supported) {
                        candidateDims += sw to sh
                    }
                }
            }
        }

        val minBr = encoderConstraint?.minBitrateBps ?: 500_000
        val maxBr = encoderConstraint?.maxBitrateBps ?: 100_000_000

        return candidateDims
            .sortedByDescending { it.first.toLong() * it.second.toLong() }
            .take(4)
            .map { (cw, ch) ->
                val segs = buildSegments(
                    photoDimensions = photoDimensions,
                    canvasW = cw,
                    canvasH = ch,
                    effectiveFitMode = targetFitMode,
                    noUpscaleFit = targetFitMode == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                    fps = fps,
                    totalVideoFrames = max(photoDimensions.size.toLong(), 1L)
                )
                val br = computeTargetBitrateBps(cw, ch, fps, codec, options.bitrateMode, options.manualBitrateMbps)
                    .coerceIn(minBr, maxBr)
                FallbackCanvasCandidate(
                    canvasWidth = cw,
                    canvasHeight = ch,
                    minEffectiveScale = segs.minOf { min(it.effectiveScaleX, it.effectiveScaleY) },
                    maxEffectiveScale = segs.maxOf { max(it.effectiveScaleX, it.effectiveScaleY) },
                    minPixelRetentionRatio = segs.minOf { it.pixelRetentionRatio },
                    averagePixelRetentionRatio = segs.map { it.pixelRetentionRatio }.average(),
                    scaledDownPhotoCount = segs.count { it.isScaledDown },
                    totalPhotoCount = segs.size,
                    estimatedFileSizeBytes = estimateFileSizeBytes(br, audioBitrateBps, totalDurationMs)
                )
            }
    }

    private fun buildSegments(
        photoDimensions: List<PhotoDimension>,
        canvasW: Int,
        canvasH: Int,
        effectiveFitMode: SlideshowCanvasFitMode,
        noUpscaleFit: Boolean,
        fps: Int,
        totalVideoFrames: Long
    ): List<SlideshowSegmentPlan> {
        val count = photoDimensions.size.toLong()
        return photoDimensions.mapIndexed { idx, dim ->
            val startFrame = (idx.toLong() * totalVideoFrames) / count
            val endFrame = ((idx + 1).toLong() * totalVideoFrames) / count
            val frameCount = (endFrame - startFrame).toInt().coerceAtLeast(1)
            val startMs = (startFrame * 1000L) / fps.toLong()
            val endMs = (endFrame * 1000L) / fps.toLong()
            val durationMs = (endMs - startMs).coerceAtLeast(1L)

            val (srcRect, destRect) = when (effectiveFitMode) {
                SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY -> {
                    // Unified display sizing on enclosing original canvas:
                    // s = min(Cw / Wi, Ch / Hi). In normal preserve-quality mode Cw >= Wi and Ch >= Hi so s >= 1.0
                    // (upscales smaller photos isotropically so same-aspect photos match display size, never shrinks larger photos, never crops).
                    SourceRect(0, 0, dim.width, dim.height) to computeFitRect(dim.width, dim.height, canvasW, canvasH)
                }
                SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS -> {
                    if (!noUpscaleFit && dim.width <= canvasW && dim.height <= canvasH) {
                        SourceRect(0, 0, dim.width, dim.height) to computeExact1To1Rect(dim.width, dim.height, canvasW, canvasH)
                    } else {
                        SourceRect(0, 0, dim.width, dim.height) to computeNoUpscaleFitRect(dim.width, dim.height, canvasW, canvasH)
                    }
                }
                SlideshowCanvasFitMode.FIT_CANVAS -> {
                    SourceRect(0, 0, dim.width, dim.height) to computeFitRect(dim.width, dim.height, canvasW, canvasH)
                }
                SlideshowCanvasFitMode.FILL_CANVAS_CROP -> {
                    computeFillCropRects(dim.width, dim.height, canvasW, canvasH)
                }
            }

            val scaleX = destRect.width.toDouble() / srcRect.width.coerceAtLeast(1).toDouble()
            val scaleY = destRect.height.toDouble() / srcRect.height.coerceAtLeast(1).toDouble()
            val isCropped = srcRect.left > 0 || srcRect.top > 0 || srcRect.width < dim.width || srcRect.height < dim.height
            val isExact1To1 = !isCropped && destRect.width == dim.width && destRect.height == dim.height
            val isScaledDown = destRect.width < srcRect.width || destRect.height < srcRect.height
            val isScaledUp = destRect.width > srcRect.width || destRect.height > srcRect.height

            val linearDown = min(1.0, min(scaleX, scaleY))
            val cropAreaRatio = (srcRect.width.toDouble() * srcRect.height.toDouble()) /
                (dim.width.toDouble() * dim.height.toDouble()).coerceAtLeast(1.0)
            val pixelRetention = (linearDown * linearDown * cropAreaRatio).coerceIn(0.0, 1.0)

            SlideshowSegmentPlan(
                photoIndex = idx,
                sourceWidth = dim.width,
                sourceHeight = dim.height,
                startFrame = startFrame,
                frameCount = frameCount,
                startMs = startMs,
                durationMs = durationMs,
                srcRect = srcRect,
                destRect = destRect,
                effectiveScaleX = scaleX,
                effectiveScaleY = scaleY,
                pixelRetentionRatio = pixelRetention,
                isExact1To1 = isExact1To1,
                isScaledDown = isScaledDown,
                isScaledUp = isScaledUp,
                isCropped = isCropped
            )
        }
    }

    private fun computeRawScaledCanvasSize(
        photoDimensions: List<PhotoDimension>,
        preset: SlideshowResolutionPreset,
        orientation: SlideshowCanvasOrientation,
        adjustmentsOut: MutableList<PlanAdjustment>? = null
    ): Triple<Int, Int, String> {
        val valid = photoDimensions.filter { it.width > 0 && it.height > 0 }
        val medianRatio = if (valid.isEmpty()) {
            9.0 / 16.0
        } else {
            val ratios = valid.map { it.width.toDouble() / it.height.toDouble() }.sorted()
            ratios[ratios.size / 2].coerceIn(9.0 / 16.0, 16.0 / 9.0)
        }

        val aspectRatio = when (orientation) {
            SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS -> medianRatio
            SlideshowCanvasOrientation.PORTRAIT_9_16 -> 9.0 / 16.0
            SlideshowCanvasOrientation.PORTRAIT_3_4 -> 3.0 / 4.0
            SlideshowCanvasOrientation.LANDSCAPE_16_9 -> 16.0 / 9.0
            SlideshowCanvasOrientation.LANDSCAPE_3_2 -> 3.0 / 2.0
            SlideshowCanvasOrientation.SQUARE_1_1 -> 1.0
        }

        val maxPhotoShort = valid.maxOfOrNull { min(it.width, it.height) } ?: 1080
        val maxPhotoLong = valid.maxOfOrNull { max(it.width, it.height) } ?: 1920

        val (presetShort, presetLong) = when (preset) {
            SlideshowResolutionPreset.ORIGINAL_MAX -> maxPhotoShort to maxPhotoLong
            SlideshowResolutionPreset.UHD_4K -> 2160 to 3840
            SlideshowResolutionPreset.QHD_2K -> 1440 to 2560
            SlideshowResolutionPreset.FHD_1080P -> 1080 to 1920
            SlideshowResolutionPreset.HD_720P -> 720 to 1280
        }

        val capShort = min(presetShort, maxPhotoShort)
        val capLong = min(presetLong, maxPhotoLong)

        fun dimsForCaps(s: Int, l: Int): Pair<Int, Int> {
            val (w, h) = if (aspectRatio >= 1.0) {
                val hh = s.toDouble()
                val ww = hh * aspectRatio
                if (ww > l.toDouble()) l.toDouble() to (l.toDouble() / aspectRatio) else ww to hh
            } else {
                val ww = s.toDouble()
                val hh = ww / aspectRatio
                if (hh > l.toDouble()) (l.toDouble() * aspectRatio) to l.toDouble() else ww to hh
            }
            return w.roundToInt().coerceAtLeast(64) to h.roundToInt().coerceAtLeast(64)
        }

        val (reqW, reqH) = dimsForCaps(presetShort, presetLong)
        val (clampedW, clampedH) = dimsForCaps(capShort, capLong)
        if (preset != SlideshowResolutionPreset.ORIGINAL_MAX && (clampedW < reqW || clampedH < reqH)) {
            adjustmentsOut?.add(
                PlanAdjustment(
                    code = PlanAdjustmentCode.NO_UPSCALE_APPLIED_TO_ORIGINAL,
                    requested = "${reqW}x${reqH}",
                    actual = "${clampedW}x${clampedH}"
                )
            )
        }
        val note = if (orientation == SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS) {
            "FIXED_PRESET_MEDIAN_RATIO(${String.format("%.4f", medianRatio)})"
        } else {
            "FIXED_PRESET_${preset.name}_${orientation.name}"
        }
        return Triple(clampedW, clampedH, note)
    }

    /**
     * Exact rational PTS for frame index k (zero cumulative truncation error at 24/30/60fps).
     */
    fun framePtsUs(frameIndex: Long, fps: Int): Long {
        require(fps > 0) { "FPS must be positive" }
        return (frameIndex * 1_000_000L) / fps.toLong()
    }

    fun computeTargetBitrateBps(
        width: Int,
        height: Int,
        fps: Int,
        codec: SlideshowVideoCodecPreference,
        bitrateMode: SlideshowBitrateMode,
        manualBitrateMbps: Int?
    ): Int {
        if (bitrateMode == SlideshowBitrateMode.MANUAL && manualBitrateMbps != null && manualBitrateMbps > 0) {
            return (manualBitrateMbps.coerceIn(2, 150) * 1_000_000)
        }
        val pixels = width.toLong() * height.toLong()
        val fpsScale = when {
            fps >= 55 -> 1.35
            fps >= 28 -> 1.0
            else -> 0.85
        }
        // High-quality SDR auto target scaled to real canvas pixels (HEVC achieves equivalent clarity at ~0.78x H.264)
        val baseH264Mbps = when {
            pixels >= 33_000_000L -> 75.0 // 8K class
            pixels >= 16_000_000L -> 55.0 // 5K-6K class (e.g., 3240x5760 = 18.66 MP)
            pixels >= 3840L * 2000L -> 35.0 // 4K class
            pixels >= 2560L * 1400L -> 22.0 // 2K class
            pixels >= 1920L * 1000L -> 12.0 // 1080p class
            pixels >= 1280L * 700L -> 7.0 // 720p class
            else -> 4.0
        }
        val codecFactor = if (codec == SlideshowVideoCodecPreference.HEVC) 0.78 else 1.0
        return (baseH264Mbps * fpsScale * codecFactor * 1_000_000.0).roundToInt().coerceIn(2_000_000, 100_000_000)
    }

    fun estimateFileSizeBytes(videoBitrateBps: Int, audioBitrateBps: Int, totalDurationMs: Long): Long =
        (((videoBitrateBps.toLong() + audioBitrateBps.toLong()) * totalDurationMs) / 8000L).coerceAtLeast(1024L)

    /**
     * Exact 1:1 centered placement (no scaling, no cropping; handles odd dimensions cleanly).
     */
    fun computeExact1To1Rect(srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): DestRect {
        val w = srcW.coerceIn(1, canvasW)
        val h = srcH.coerceIn(1, canvasH)
        val left = (canvasW - w) / 2
        val top = (canvasH - h) / 2
        return DestRect(left, top, left + w, top + h)
    }

    /**
     * Fit without upscaling: keeps small photos at exact 1:1 pixels while scaling oversized photos
     * down proportionally with black bars (used for user-approved hardware downscale fallback).
     */
    fun computeNoUpscaleFitRect(srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): DestRect {
        if (srcW <= 0 || srcH <= 0) return DestRect(0, 0, canvasW, canvasH)
        if (srcW <= canvasW && srcH <= canvasH) return computeExact1To1Rect(srcW, srcH, canvasW, canvasH)
        val scale = min(1.0, min(canvasW.toDouble() / srcW.toDouble(), canvasH.toDouble() / srcH.toDouble()))
        val drawW = (srcW * scale).roundToInt().coerceIn(1, canvasW)
        val drawH = (srcH * scale).roundToInt().coerceIn(1, canvasH)
        val left = (canvasW - drawW) / 2
        val top = (canvasH - drawH) / 2
        return DestRect(left, top, left + drawW, top + drawH)
    }

    /**
     * Computes a centered aspect-ratio-preserving destination rectangle inside (canvasW, canvasH).
     * Never crops any edge of the original photo.
     */
    fun computeFitRect(srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): DestRect {
        if (srcW <= 0 || srcH <= 0) return DestRect(0, 0, canvasW, canvasH)
        val scale = min(canvasW.toDouble() / srcW.toDouble(), canvasH.toDouble() / srcH.toDouble())
        val drawW = (srcW * scale).roundToInt().coerceIn(1, canvasW)
        val drawH = (srcH * scale).roundToInt().coerceIn(1, canvasH)
        val left = (canvasW - drawW) / 2
        val top = (canvasH - drawH) / 2
        return DestRect(left, top, left + drawW, top + drawH)
    }

    /**
     * Computes centered source crop rectangle and full-canvas destination rectangle for FILL_CANVAS_CROP.
     */
    fun computeFillCropRects(srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): Pair<SourceRect, DestRect> {
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) {
            return SourceRect(0, 0, srcW.coerceAtLeast(1), srcH.coerceAtLeast(1)) to DestRect(0, 0, canvasW.coerceAtLeast(1), canvasH.coerceAtLeast(1))
        }
        val canvasRatio = canvasW.toDouble() / canvasH.toDouble()
        val srcRatio = srcW.toDouble() / srcH.toDouble()
        val (cropW, cropH) = if (srcRatio > canvasRatio) {
            (srcH * canvasRatio).roundToInt().coerceIn(1, srcW) to srcH
        } else {
            srcW to (srcW / canvasRatio).roundToInt().coerceIn(1, srcH)
        }
        val left = (srcW - cropW) / 2
        val top = (srcH - cropH) / 2
        return SourceRect(left, top, left + cropW, top + cropH) to DestRect(0, 0, canvasW, canvasH)
    }

    /**
     * Partitions [srcRect] -> [destRect] into GL-safe tiles (each <= maxTileSize x maxTileSize)
     * with exact OpenGL NDC coordinates (top-left Android pixel coordinates -> GL [-1, +1] NDC).
     * Guarantees zero gaps, zero overlaps, and exact pixel-center texel alignment for 1:1 rendering.
     */
    fun partitionRenderTiles(
        srcRect: SourceRect,
        destRect: DestRect,
        canvasW: Int,
        canvasH: Int,
        maxTileSize: Int
    ): List<RenderTile> {
        require(canvasW > 0 && canvasH > 0) { "Canvas dimensions must be positive" }
        require(srcRect.width > 0 && srcRect.height > 0) { "Source rect must be non-empty" }
        require(destRect.width > 0 && destRect.height > 0) { "Dest rect must be non-empty" }
        val step = maxTileSize.coerceAtLeast(64)
        val scaleX = destRect.width.toDouble() / srcRect.width.toDouble()
        val scaleY = destRect.height.toDouble() / srcRect.height.toDouble()

        val tiles = mutableListOf<RenderTile>()
        var y = srcRect.top
        while (y < srcRect.bottom) {
            val th = min(step, srcRect.bottom - y)
            var x = srcRect.left
            while (x < srcRect.right) {
                val tw = min(step, srcRect.right - x)
                val dstL = destRect.left + (x - srcRect.left) * scaleX
                val dstR = destRect.left + (x + tw - srcRect.left) * scaleX
                val dstT = destRect.top + (y - srcRect.top) * scaleY
                val dstB = destRect.top + (y + th - srcRect.top) * scaleY

                val ndcL = ((2.0 * dstL / canvasW.toDouble()) - 1.0).toFloat()
                val ndcR = ((2.0 * dstR / canvasW.toDouble()) - 1.0).toFloat()
                val ndcT = (1.0 - (2.0 * dstT / canvasH.toDouble())).toFloat()
                val ndcB = (1.0 - (2.0 * dstB / canvasH.toDouble())).toFloat()

                tiles += RenderTile(
                    srcLeft = x,
                    srcTop = y,
                    srcWidth = tw,
                    srcHeight = th,
                    dstLeftPx = dstL,
                    dstTopPx = dstT,
                    dstRightPx = dstR,
                    dstBottomPx = dstB,
                    ndcLeft = ndcL,
                    ndcRight = ndcR,
                    ndcTop = ndcT,
                    ndcBottom = ndcB
                )
                x += tw
            }
            y += th
        }
        return tiles
    }

    /**
     * Legacy overload preserved for compatibility with existing callers/tests.
     */
    fun chooseCanvasSize(
        photoDimensions: List<PhotoDimension>,
        maxShortEdge: Int = 1080
    ): Pair<Int, Int> {
        val preset = when {
            maxShortEdge >= 2160 -> SlideshowResolutionPreset.UHD_4K
            maxShortEdge >= 1440 -> SlideshowResolutionPreset.QHD_2K
            maxShortEdge >= 1080 -> SlideshowResolutionPreset.FHD_1080P
            else -> SlideshowResolutionPreset.HD_720P
        }
        val (w, h, _) = computeRawScaledCanvasSize(photoDimensions, preset, SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS)
        return alignDown(w, 16) to alignDown(h, 16)
    }

    /**
     * Computes power-of-2 BitmapFactory.Options.inSampleSize that avoids OOM on 30MP+ photos
     * while guaranteeing decoded dimensions are NEVER smaller than the required target [reqW] x [reqH].
     * When [forceOriginal1To1] is true, ALWAYS returns 1 (never subsamples!).
     */
    fun computeInSampleSize(
        srcW: Int,
        srcH: Int,
        reqW: Int,
        reqH: Int,
        forceOriginal1To1: Boolean = false
    ): Int {
        if (forceOriginal1To1) return 1
        if (srcW <= 0 || srcH <= 0 || reqW <= 0 || reqH <= 0) return 1
        var inSampleSize = 1
        while ((srcW / (inSampleSize * 2)) >= reqW && (srcH / (inSampleSize * 2)) >= reqH) {
            inSampleSize *= 2
        }
        return inSampleSize.coerceAtLeast(1)
    }

    /**
     * Converts an ARGB_8888 pixel array (width * height) into planar I420 (Y, U, V) byte arrays
     * using ITU-R BT.601 studio-swing coefficients (used only as ByteBuffer fallback when Surface is unavailable).
     */
    fun argbToI420(argb: IntArray, width: Int, height: Int): Triple<ByteArray, ByteArray, ByteArray> {
        val yPlane = ByteArray(width * height)
        val uvW = width / 2
        val uvH = height / 2
        val uPlane = ByteArray(uvW * uvH)
        val vPlane = ByteArray(uvW * uvH)

        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val p = argb[rowOff + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF

                val yVal = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yPlane[rowOff + x] = yVal.coerceIn(16, 235).toByte()

                if ((y and 1) == 0 && (x and 1) == 0) {
                    val uvIdx = (y shr 1) * uvW + (x shr 1)
                    val uVal = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val vVal = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    uPlane[uvIdx] = uVal.coerceIn(16, 240).toByte()
                    vPlane[uvIdx] = vVal.coerceIn(16, 240).toByte()
                }
            }
        }
        return Triple(yPlane, uPlane, vPlane)
    }

    fun alignDown(value: Int, alignment: Int): Int {
        val a = alignment.coerceAtLeast(2)
        val aligned = (value / a) * a
        return aligned.coerceAtLeast(a)
    }

    fun alignUp(value: Int, alignment: Int): Int {
        val a = alignment.coerceAtLeast(2)
        return ((value + a - 1) / a) * a
    }

    fun align16(value: Int): Int = alignDown(value, 16)

    fun ceilDivLong(numerator: Long, denominator: Long): Long {
        require(numerator >= 0L && denominator > 0L) { "ceilDivLong requires numerator >= 0 and denominator > 0" }
        if (numerator == 0L) return 0L
        return ((numerator - 1L) / denominator) + 1L
    }

    fun gcdLong(x: Long, y: Long): Long {
        var a = abs(x)
        var b = abs(y)
        while (b != 0L) {
            val t = a % b
            a = b
            b = t
        }
        return if (a == 0L) 1L else a
    }

    fun safeMulLong(a: Long, b: Long): Long? {
        if (a == 0L || b == 0L) return 0L
        if (a < 0L || b < 0L) return null
        if (a > Long.MAX_VALUE / b) return null
        return a * b
    }

    fun safeLcmLong(a: Long, b: Long): Long? {
        if (a <= 0L || b <= 0L) return null
        val g = gcdLong(a, b)
        return safeMulLong(a / g, b)
    }

    fun safeAlignUpLong(value: Long, alignment: Long): Long? {
        if (value <= 0L || alignment <= 0L) return null
        val q = ceilDivLong(value, alignment)
        return safeMulLong(q, alignment)
    }

    fun aspectRatioPreserved(srcW: Int, srcH: Int, rect: DestRect, tolerance: Double = 0.02): Boolean {
        if (srcW <= 0 || srcH <= 0 || rect.width <= 0 || rect.height <= 0) return false
        val srcRatio = srcW.toDouble() / srcH.toDouble()
        val dstRatio = rect.width.toDouble() / rect.height.toDouble()
        return abs(srcRatio - dstRatio) / srcRatio <= tolerance
    }

    fun isPreserveQualityMode(mode: SlideshowCanvasFitMode): Boolean =
        mode == SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY ||
            mode == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS

    /**
     * Catmull-Rom cubic kernel (a = -0.5) used for high-quality isotropic upscaling
     * (matches our GPU GLES2 bicubic shader exactly for deterministic testing and software fallback).
     */
    fun catmullRomWeight(x: Double): Double {
        val ax = abs(x)
        return when {
            ax <= 1.0 -> (1.5 * ax - 2.5) * ax * ax + 1.0
            ax < 2.0 -> ((-0.5 * ax + 2.5) * ax - 4.0) * ax + 2.0
            else -> 0.0
        }
    }

    /**
     * High-quality Catmull-Rom bicubic ARGB_8888 resampler with strict boundary clamping
     * (zero black-border bleeding, zero AI hallucination).
     */
    fun resampleArgbBicubic(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): IntArray {
        if (srcW == dstW && srcH == dstH) return src.copyOf()
        val out = IntArray(dstW * dstH)
        val scaleX = srcW.toDouble() / dstW.toDouble()
        val scaleY = srcH.toDouble() / dstH.toDouble()
        for (dy in 0 until dstH) {
            val sy = (dy + 0.5) * scaleY - 0.5
            val iy = kotlin.math.floor(sy).toInt()
            val fy = sy - iy
            val wy0 = catmullRomWeight(fy + 1.0)
            val wy1 = catmullRomWeight(fy)
            val wy2 = catmullRomWeight(1.0 - fy)
            val wy3 = catmullRomWeight(2.0 - fy)
            val y0 = (iy - 1).coerceIn(0, srcH - 1) * srcW
            val y1 = iy.coerceIn(0, srcH - 1) * srcW
            val y2 = (iy + 1).coerceIn(0, srcH - 1) * srcW
            val y3 = (iy + 2).coerceIn(0, srcH - 1) * srcW

            val dstRow = dy * dstW
            for (dx in 0 until dstW) {
                val sx = (dx + 0.5) * scaleX - 0.5
                val ix = kotlin.math.floor(sx).toInt()
                val fx = sx - ix
                val wx0 = catmullRomWeight(fx + 1.0)
                val wx1 = catmullRomWeight(fx)
                val wx2 = catmullRomWeight(1.0 - fx)
                val wx3 = catmullRomWeight(2.0 - fx)
                val x0 = (ix - 1).coerceIn(0, srcW - 1)
                val x1 = ix.coerceIn(0, srcW - 1)
                val x2 = (ix + 1).coerceIn(0, srcW - 1)
                val x3 = (ix + 2).coerceIn(0, srcW - 1)

                var r = 0.0; var g = 0.0; var b = 0.0; var wSum = 0.0
                val ys = intArrayOf(y0, y1, y2, y3)
                val wys = doubleArrayOf(wy0, wy1, wy2, wy3)
                val xs = intArrayOf(x0, x1, x2, x3)
                val wxs = doubleArrayOf(wx0, wx1, wx2, wx3)
                for (ry in 0..3) {
                    val wy = wys[ry]
                    val rowOff = ys[ry]
                    for (rx in 0..3) {
                        val w = wy * wxs[rx]
                        val px = src[rowOff + xs[rx]]
                        r += ((px ushr 16) and 0xFF) * w
                        g += ((px ushr 8) and 0xFF) * w
                        b += (px and 0xFF) * w
                        wSum += w
                    }
                }
                val inv = if (wSum != 0.0) 1.0 / wSum else 1.0
                val ri = (r * inv).roundToInt().coerceIn(0, 255)
                val gi = (g * inv).roundToInt().coerceIn(0, 255)
                val bi = (b * inv).roundToInt().coerceIn(0, 255)
                out[dstRow + dx] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }
        return out
    }
}
