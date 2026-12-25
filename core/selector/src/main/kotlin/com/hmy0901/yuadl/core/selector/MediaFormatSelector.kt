package com.hmy0901.yuadl.core.selector

import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Multi-factor quality ranker & selector.
 *
 * Strictly obeys non-bitrate-only comparison across codecs:
 * evaluates resolution (pixel count & short edge), frame rate, codec compression
 * efficiency (AV1 > HEVC > VP9 > H.264), HDR/SDR, codec-normalized effective bitrate,
 * audio quality, watermark-free status, and probed vs declared confidence.
 */
class MediaFormatSelector {

    data class SelectionConfig(
        val qualityPreference: QualityPreference = QualityPreference.BEST,
        val codecPreference: CodecPreference = CodecPreference.AUTO_BEST,
        val preferWatermarkFree: Boolean = true,
        val preferHdr: Boolean = true
    )

    fun rankFormats(
        formats: List<MediaFormat>,
        config: SelectionConfig = SelectionConfig()
    ): List<MediaFormat> {
        if (formats.isEmpty()) return emptyList()

        val scored = formats.map { format ->
            val score = computeScore(format, config)
            format.copy(qualityScore = score, isRecommended = false)
        }.sortedWith(
            compareByDescending<MediaFormat> { it.qualityScore }
                .thenByDescending { it.shortEdge ?: 0 }
                .thenByDescending { it.effectiveFps ?: 0.0 }
                .thenByDescending { it.effectiveTotalBitrateBps ?: 0L }
        )

        return scored.mapIndexed { idx, fmt ->
            fmt.copy(isRecommended = idx == 0)
        }
    }

    fun selectBest(
        formats: List<MediaFormat>,
        config: SelectionConfig = SelectionConfig(),
        manualFormatId: String? = null
    ): MediaFormat? {
        if (formats.isEmpty()) return null
        val ranked = rankFormats(formats, config)
        if (!manualFormatId.isNullOrBlank()) {
            ranked.firstOrNull { it.id == manualFormatId }?.let { return it }
        }
        return ranked.firstOrNull()
    }

    fun computeScore(format: MediaFormat, config: SelectionConfig = SelectionConfig()): Double {
        var score = 0.0

        // 1. Watermark preference (strong priority for legally watermark-free streams)
        if (config.preferWatermarkFree) {
            score += when (format.watermarkStatus) {
                WatermarkStatus.NO_WATERMARK -> 1500.0
                WatermarkStatus.UNKNOWN -> 700.0
                WatermarkStatus.HAS_WATERMARK -> -1200.0
            }
        }

        // 2. Resolution score (pixel area & short-edge tier, honoring user target cap)
        val w = format.effectiveWidth
        val h = format.effectiveHeight
        val shortEdge = format.shortEdge ?: 0
        val pixels = if (w != null && h != null && w > 0 && h > 0) w.toLong() * h.toLong() else 0L

        val resolutionBase = if (pixels > 0) {
            // Smooth perceptual curve based on sqrt(pixels), plus tier bonuses for 720p/1080p/2K/4K
            sqrt(pixels.toDouble()) * 0.55 + when {
                shortEdge >= 2160 -> 600.0
                shortEdge >= 1440 -> 450.0
                shortEdge >= 1080 -> 320.0
                shortEdge >= 720 -> 180.0
                shortEdge >= 540 -> 80.0
                else -> 0.0
            }
        } else {
            0.0
        }

        score += applyQualityPreference(resolutionBase, shortEdge, config.qualityPreference)

        // 3. Frame rate score (60fps / 50fps / 120fps bonus over 24/25/30fps)
        val fps = format.effectiveFps ?: 0.0
        score += when {
            fps >= 115.0 -> 260.0
            fps >= 55.0 -> 210.0
            fps >= 45.0 -> 130.0
            fps >= 29.0 -> 45.0
            fps >= 23.0 -> 25.0
            else -> 0.0
        }

        // 4. Dynamic range (HDR10 / HLG / Dolby Vision)
        if (config.preferHdr) {
            score += when (format.effectiveDynamicRange) {
                DynamicRange.DOLBY_VISION -> 190.0
                DynamicRange.HDR10 -> 170.0
                DynamicRange.HLG -> 150.0
                DynamicRange.HDR_GENERIC -> 130.0
                DynamicRange.SDR -> 0.0
                DynamicRange.UNKNOWN -> 0.0
            }
        }

        // 5. Codec-normalized effective bitrate (NEVER compare raw bitrate across different codecs!)
        val codec = format.effectiveVideoCodec
        val rawBitrateBps = format.effectiveVideoBitrateBps ?: format.effectiveTotalBitrateBps ?: 0L
        if (rawBitrateBps > 0) {
            // Normalize bitrate to H.264-equivalent kbps using codec compression efficiency
            val equivalentKbps = (rawBitrateBps.toDouble() / 1000.0) * codec.efficiencyMultiplier
            score += ln(max(equivalentKbps, 1.0)) * 42.0
        }

        // 6. Codec preference bonus
        score += when (config.codecPreference) {
            CodecPreference.AUTO_BEST -> when (codec) {
                VideoCodec.AV1 -> 75.0
                VideoCodec.HEVC -> 60.0
                VideoCodec.VP9 -> 40.0
                VideoCodec.H264 -> 15.0
                VideoCodec.UNKNOWN -> 0.0
            }
            CodecPreference.PREFER_MODERN_HEVC_AV1 -> when (codec) {
                VideoCodec.AV1 -> 190.0
                VideoCodec.HEVC -> 170.0
                VideoCodec.VP9 -> 90.0
                VideoCodec.H264 -> 0.0
                VideoCodec.UNKNOWN -> 0.0
            }
            CodecPreference.PREFER_H264_COMPATIBLE -> when (codec) {
                VideoCodec.H264 -> 180.0
                VideoCodec.HEVC -> 40.0
                VideoCodec.VP9 -> 20.0
                VideoCodec.AV1 -> 0.0
                VideoCodec.UNKNOWN -> 0.0
            }
        }

        // 7. Audio bitrate / quality tiebreaker
        val audioBitrate = format.effectiveAudioBitrateBps ?: 0L
        if (audioBitrate >= 120_000L) score += 28.0
        else if (audioBitrate >= 90_000L) score += 16.0
        else if (audioBitrate >= 60_000L) score += 6.0

        // 8. Small confidence bonus for directly probed streams over unprobed declarations
        if (format.resolutionSource == ValueSource.PROBED) {
            score += 20.0
        }

        return score
    }

    private fun applyQualityPreference(
        baseScore: Double,
        shortEdge: Int,
        pref: QualityPreference
    ): Double {
        if (shortEdge <= 0) return baseScore
        val targetCap = when (pref) {
            QualityPreference.BEST -> return baseScore
            QualityPreference.UHD_4K -> 2160
            QualityPreference.QHD_2K -> 1440
            QualityPreference.FHD_1080P -> 1080
            QualityPreference.HD_720P -> 720
            QualityPreference.DATA_SAVER -> 540
        }
        return if (shortEdge <= targetCap) {
            baseScore + 1200.0 // Prefer formats within user's requested cap
        } else {
            // Decisive penalty for exceeding cap so closest tier <= cap wins when available
            baseScore - 2000.0 - (shortEdge - targetCap) * 0.6
        }
    }
}
