package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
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
    val totalDurationMs: Long,
    val effectiveSecondsPerPhoto: Double,
    val includeAudio: Boolean,
    val audioTrimMs: Long?,
    val audioLoopCount: Int,
    val segments: List<SlideshowSegmentPlan>
)

/**
 * Pure Kotlin planner for local slideshow synthesis.
 * Guarantees:
 * - 16-pixel aligned H.264-compatible canvas dimensions (max short edge 1080, max long edge 1920)
 * - Aspect-ratio preserving letterbox/pillarbox placement (NEVER crops original photos)
 * - Safe power-of-2 inSampleSize downsampling calculation to avoid OOM on >20MP images
 * - Explicit music length handling (trim / seamless loop / fit-to-music / silent)
 */
object SlideshowPlanCalculator {

    fun buildPlan(
        photoDimensions: List<PhotoDimension>,
        options: SlideshowComposeOptions,
        audioDurationMs: Long?
    ): SlideshowPlan {
        require(photoDimensions.isNotEmpty()) { "At least one photo is required for slideshow composition" }

        val fps = options.fps.coerceIn(10, 30)
        val (canvasW, canvasH) = chooseCanvasSize(photoDimensions, options.maxShortEdge.coerceIn(480, 1080))

        val requestedPerPhotoMs = (options.secondsPerPhoto.coerceIn(0.8, 15.0) * 1000.0).roundToLong()
        val hasAudio = audioDurationMs != null && audioDurationMs > 0L && options.musicPolicy != MusicLengthPolicy.NO_AUDIO

        val perPhotoMs: Long = when {
            options.musicPolicy == MusicLengthPolicy.MATCH_MUSIC_DURATION && hasAudio -> {
                val evenMs = audioDurationMs!! / photoDimensions.size
                evenMs.coerceIn(1000L, 10_000L)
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

        val segments = photoDimensions.mapIndexed { idx, dim ->
            SlideshowSegmentPlan(
                photoIndex = idx,
                startMs = idx * perPhotoMs,
                durationMs = perPhotoMs,
                destRect = computeFitRect(dim.width, dim.height, canvasW, canvasH)
            )
        }

        return SlideshowPlan(
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            fps = fps,
            totalDurationMs = totalDurationMs,
            effectiveSecondsPerPhoto = perPhotoMs / 1000.0,
            includeAudio = hasAudio,
            audioTrimMs = if (hasAudio) totalDurationMs else null,
            audioLoopCount = audioLoopCount,
            segments = segments
        )
    }

    /**
     * Picks a 16-aligned H.264-safe canvas matching the median aspect ratio of the photo set,
     * keeping short edge <= maxShortEdge and long edge <= 1920.
     */
    fun chooseCanvasSize(
        photoDimensions: List<PhotoDimension>,
        maxShortEdge: Int = 1080
    ): Pair<Int, Int> {
        val valid = photoDimensions.filter { it.width > 0 && it.height > 0 }
        if (valid.isEmpty()) return align16(1080) to align16(1920)

        val ratios = valid.map { it.width.toDouble() / it.height.toDouble() }.sorted()
        val medianRatio = ratios[ratios.size / 2].coerceIn(9.0 / 16.0, 16.0 / 9.0)

        val (rawW, rawH) = if (medianRatio >= 1.0) {
            // Landscape or square
            val h = maxShortEdge.toDouble()
            val w = h * medianRatio
            if (w > 1920.0) {
                1920.0 to (1920.0 / medianRatio)
            } else {
                w to h
            }
        } else {
            // Portrait
            val w = maxShortEdge.toDouble()
            val h = w / medianRatio
            if (h > 1920.0) {
                (1920.0 * medianRatio) to 1920.0
            } else {
                w to h
            }
        }
        return align16(rawW.roundToInt()) to align16(rawH.roundToInt())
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
     * Computes a safe power-of-2 BitmapFactory.Options.inSampleSize so huge photos (e.g. 4805x6407)
     * are downsampled cleanly during decode without causing OutOfMemoryError.
     */
    fun computeInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (srcH > reqH || srcW > reqW) {
            val halfH = srcH / 2
            val halfW = srcW / 2
            while ((halfH / inSampleSize) >= reqH && (halfW / inSampleSize) >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    /**
     * Converts an ARGB_8888 pixel array (width * height) into planar I420 (Y, U, V) byte arrays
     * using ITU-R BT.601 studio-swing coefficients.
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

    fun align16(value: Int): Int {
        val clamped = value.coerceAtLeast(16)
        val rem = clamped % 16
        return if (rem == 0) clamped else if (rem >= 8) clamped + (16 - rem) else clamped - rem
    }

    fun aspectRatioPreserved(srcW: Int, srcH: Int, rect: DestRect, tolerance: Double = 0.02): Boolean {
        if (srcW <= 0 || srcH <= 0 || rect.width <= 0 || rect.height <= 0) return false
        val srcRatio = srcW.toDouble() / srcH.toDouble()
        val dstRatio = rect.width.toDouble() / rect.height.toDouble()
        return abs(srcRatio - dstRatio) / srcRatio <= tolerance
    }
}
