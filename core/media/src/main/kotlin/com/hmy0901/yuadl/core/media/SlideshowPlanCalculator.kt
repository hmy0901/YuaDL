package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowBitrateMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class PhotoDimension(val width: Int, val height: Int)

data class DestRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * Pure Kotlin snapshot of Android MediaCodecInfo.VideoCapabilities for deterministic planning & testing.
 */
data class EncoderConstraint(
    val codecName: String,
    val mimeType: String,
    val isHardwareAccelerated: Boolean,
    val supportsSurfaceInput: Boolean,
    val supportsYuv420Flexible: Boolean,
    val minWidth: Int = 64,
    val maxWidth: Int = 3840,
    val minHeight: Int = 64,
    val maxHeight: Int = 2160,
    val widthAlignment: Int = 16,
    val heightAlignment: Int = 16,
    val minBitrateBps: Int = 500_000,
    val maxBitrateBps: Int = 100_000_000,
    val maxSupportedFps: Double = 60.0
)

enum class PlanAdjustmentCode {
    CANVAS_CLAMPED_TO_ENCODER_MAX,
    CANVAS_ALIGNED_TO_ENCODER,
    NO_UPSCALE_APPLIED_TO_ORIGINAL,
    FPS_CLAMPED_TO_ENCODER,
    BITRATE_CLAMPED_TO_ENCODER,
    CODEC_FALLBACK_TO_H264
}

data class PlanAdjustment(
    val code: PlanAdjustmentCode,
    val requested: String,
    val actual: String
)

data class SlideshowSegmentPlan(
    val photoIndex: Int,
    val startMs: Long,
    val durationMs: Long,
    val destRect: DestRect
)

data class SlideshowPlan(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val fps: Int,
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
    val adjustments: List<PlanAdjustment> = emptyList()
)

/**
 * Pure Kotlin planner for high-quality local slideshow synthesis.
 * Guarantees:
 * - Supports ORIGINAL_MAX (default, no meaningless upscaling), 4K, 2K, 1080p, 720p & orientation presets
 * - Aligns dimensions to actual encoder alignment & clamps to encoder capabilities with explicit [PlanAdjustment] notices
 * - Aspect-ratio preserving letterbox/pillarbox placement (NEVER crops original photos)
 * - Safe power-of-2 inSampleSize downsampling that NEVER degrades below actual target draw rectangle
 * - Explicit music length handling (trim / seamless loop / fit-to-music / silent)
 * - Honest SDR BT.709 bitrate estimation & manual bitrate clamping (never fakes HDR/10-bit)
 */
object SlideshowPlanCalculator {

    fun buildPlan(
        photoDimensions: List<PhotoDimension>,
        options: SlideshowComposeOptions,
        audioDurationMs: Long?,
        encoderConstraint: EncoderConstraint? = null
    ): SlideshowPlan {
        require(photoDimensions.isNotEmpty()) { "At least one photo is required for slideshow composition" }

        val adjustments = mutableListOf<PlanAdjustment>()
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

        val wAlign = (encoderConstraint?.widthAlignment ?: 16).coerceAtLeast(2)
        val hAlign = (encoderConstraint?.heightAlignment ?: 16).coerceAtLeast(2)
        val maxW = encoderConstraint?.maxWidth ?: 4096
        val maxH = encoderConstraint?.maxHeight ?: 4096
        val minW = encoderConstraint?.minWidth ?: 64
        val minH = encoderConstraint?.minHeight ?: 64

        val (rawW, rawH) = computeRawCanvasSize(photoDimensions, options.resolutionPreset, options.canvasOrientation, adjustments)

        var targetW = rawW
        var targetH = rawH

        // Clamp proportionally if encoder max dimensions are exceeded (handle landscape & portrait bounds)
        if (targetW > maxW || targetH > maxH) {
            val scale = min(maxW.toDouble() / targetW.toDouble(), maxH.toDouble() / targetH.toDouble())
            targetW = (targetW * scale).toInt().coerceAtLeast(minW)
            targetH = (targetH * scale).toInt().coerceAtLeast(minH)
            adjustments += PlanAdjustment(
                code = PlanAdjustmentCode.CANVAS_CLAMPED_TO_ENCODER_MAX,
                requested = "${rawW}x${rawH}",
                actual = "${alignDown(targetW, wAlign)}x${alignDown(targetH, hAlign)}"
            )
        }

        val alignedW = alignDown(targetW, wAlign).coerceIn(alignUp(minW, wAlign), alignDown(maxW, wAlign))
        val alignedH = alignDown(targetH, hAlign).coerceIn(alignUp(minH, hAlign), alignDown(maxH, hAlign))
        if ((alignedW != targetW || alignedH != targetH) && adjustments.none { it.code == PlanAdjustmentCode.CANVAS_CLAMPED_TO_ENCODER_MAX }) {
            adjustments += PlanAdjustment(
                code = PlanAdjustmentCode.CANVAS_ALIGNED_TO_ENCODER,
                requested = "${targetW}x${targetH}",
                actual = "${alignedW}x${alignedH}"
            )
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

        val requestedPerPhotoMs = (options.secondsPerPhoto.coerceIn(0.8, 15.0) * 1000.0).roundToLong()
        val hasAudio = audioDurationMs != null && audioDurationMs > 0L && options.musicPolicy != MusicLengthPolicy.NO_AUDIO

        val perPhotoMs: Long = when {
            options.musicPolicy == MusicLengthPolicy.MATCH_MUSIC_DURATION && hasAudio -> {
                val evenMs = audioDurationMs!! / photoDimensions.size
                evenMs.coerceIn(800L, 10_000L)
            }
            else -> requestedPerPhotoMs
        }

        val totalDurationMs = perPhotoMs * photoDimensions.size
        val audioLoopCount = if (!hasAudio) {
            0
        } else {
            val dur = audioDurationMs!!
            max(1, ((totalDurationMs + dur - 1L) / dur).toInt())
        }

        val rawBitrateBps = computeTargetBitrateBps(
            width = alignedW,
            height = alignedH,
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

        val audioBr = if (hasAudio) 128_000 else 0
        val estimatedBytes = (((finalBitrateBps.toLong() + audioBr.toLong()) * totalDurationMs) / 8000L).coerceAtLeast(1024L)

        val segments = photoDimensions.mapIndexed { idx, dim ->
            SlideshowSegmentPlan(
                photoIndex = idx,
                startMs = idx * perPhotoMs,
                durationMs = perPhotoMs,
                destRect = computeFitRect(dim.width, dim.height, alignedW, alignedH)
            )
        }

        return SlideshowPlan(
            canvasWidth = alignedW,
            canvasHeight = alignedH,
            fps = effectiveFps,
            videoBitrateBps = finalBitrateBps,
            audioBitrateBps = audioBr,
            estimatedFileSizeBytes = estimatedBytes,
            videoCodec = effectiveCodec,
            totalDurationMs = totalDurationMs,
            effectiveSecondsPerPhoto = perPhotoMs / 1000.0,
            includeAudio = hasAudio,
            audioTrimMs = if (hasAudio) totalDurationMs else null,
            audioLoopCount = audioLoopCount,
            segments = segments,
            adjustments = adjustments
        )
    }

    fun computeRawCanvasSize(
        photoDimensions: List<PhotoDimension>,
        preset: SlideshowResolutionPreset,
        orientation: SlideshowCanvasOrientation,
        adjustmentsOut: MutableList<PlanAdjustment>? = null
    ): Pair<Int, Int> {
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

        // Highest real photo short edge / long edge (never perform meaningless upscaling!)
        val maxPhotoShort = valid.maxOfOrNull { min(it.width, it.height) } ?: 1080
        val maxPhotoLong = valid.maxOfOrNull { max(it.width, it.height) } ?: 1920

        val (presetShort, presetLong) = when (preset) {
            SlideshowResolutionPreset.ORIGINAL_MAX -> min(maxPhotoShort, 2160) to min(maxPhotoLong, 3840)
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
        return clampedW to clampedH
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
            return (manualBitrateMbps.coerceIn(2, 100) * 1_000_000)
        }
        val pixels = width.toLong() * height.toLong()
        val fpsScale = when {
            fps >= 55 -> 1.35
            fps >= 28 -> 1.0
            else -> 0.85
        }
        // High-quality SDR auto target (HEVC achieves equivalent clarity at ~0.78x H.264 bitrate)
        val baseH264Mbps = when {
            pixels >= 3840L * 2000L -> 35.0
            pixels >= 2560L * 1400L -> 22.0
            pixels >= 1920L * 1000L -> 12.0
            pixels >= 1280L * 700L -> 7.0
            else -> 4.0
        }
        val codecFactor = if (codec == SlideshowVideoCodecPreference.HEVC) 0.78 else 1.0
        return (baseH264Mbps * fpsScale * codecFactor * 1_000_000.0).roundToInt().coerceIn(2_000_000, 80_000_000)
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
        val (w, h) = computeRawCanvasSize(photoDimensions, preset, SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS)
        return alignDown(w, 16) to alignDown(h, 16)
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
     * Computes power-of-2 BitmapFactory.Options.inSampleSize that avoids OOM on 30MP+ photos
     * while guaranteeing decoded dimensions are NEVER smaller than the required target [reqW] x [reqH].
     */
    fun computeInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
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

    fun aspectRatioPreserved(srcW: Int, srcH: Int, rect: DestRect, tolerance: Double = 0.02): Boolean {
        if (srcW <= 0 || srcH <= 0 || rect.width <= 0 || rect.height <= 0) return false
        val srcRatio = srcW.toDouble() / srcH.toDouble()
        val dstRatio = rect.width.toDouble() / rect.height.toDouble()
        return abs(srcRatio - dstRatio) / srcRatio <= tolerance
    }
}
