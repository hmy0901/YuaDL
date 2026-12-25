package com.hmy0901.yuadl.core.selector

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.SelectionStrategy
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Multi-factor quality ranker & selector supporting:
 * - HIGHEST_OVERALL: resolution, FPS, codec efficiency (AV1/HEVC/VP9/H.264), HDR, 10-bit depth,
 *   codec-normalized effective bitrate, audio quality, watermark-free status, probed confidence
 * - HIGHEST_VIDEO_BITRATE: highest verified video bitrate (falling back gracefully when unknown)
 * - HIGHEST_COMPATIBILITY: highest quality H.264 + AAC MP4 without transcoding
 */
class MediaFormatSelector {

    data class SelectionConfig(
        val strategy: SelectionStrategy = SelectionStrategy.HIGHEST_OVERALL,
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
                .thenByDescending { it.effectiveVideoBitrateBps ?: it.effectiveTotalBitrateBps ?: 0L }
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
        return when (config.strategy) {
            SelectionStrategy.HIGHEST_OVERALL -> computeOverallScore(format, config)
            SelectionStrategy.HIGHEST_VIDEO_BITRATE -> computeHighestVideoBitrateScore(format, config)
            SelectionStrategy.HIGHEST_COMPATIBILITY -> computeCompatibilityScore(format, config)
        }
    }

    private fun computeOverallScore(format: MediaFormat, config: SelectionConfig): Double {
        var score = watermarkScore(format, config.preferWatermarkFree)

        val w = format.effectiveWidth
        val h = format.effectiveHeight
        val shortEdge = format.shortEdge ?: 0
        val pixels = if (w != null && h != null && w > 0 && h > 0) w.toLong() * h.toLong() else 0L

        val resolutionBase = if (pixels > 0) {
            sqrt(pixels.toDouble()) * 0.55 + when {
                shortEdge >= 2160 -> 650.0
                shortEdge >= 1440 -> 480.0
                shortEdge >= 1080 -> 320.0
                shortEdge >= 720 -> 180.0
                shortEdge >= 540 -> 80.0
                else -> 0.0
            }
        } else {
            // Do NOT crush unknown resolution to zero below terrible streams; give neutral baseline
            200.0
        }
        score += applyQualityPreference(resolutionBase, shortEdge, config.qualityPreference)

        val fps = format.effectiveFps ?: 0.0
        score += when {
            fps >= 115.0 -> 260.0
            fps >= 55.0 -> 210.0
            fps >= 45.0 -> 130.0
            fps >= 29.0 -> 45.0
            fps >= 23.0 -> 25.0
            else -> 0.0
        }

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

        // 10-bit color precision bonus (e.g. HEVC Main 10)
        if ((format.effectiveVideoBitDepth ?: 8) >= 10) {
            score += 55.0
        }

        // Codec-normalized effective bitrate (NEVER compare raw bitrate across different codecs!)
        val codec = format.effectiveVideoCodec
        val rawBitrateBps = format.effectiveVideoBitrateBps ?: format.effectiveTotalBitrateBps ?: 0L
        if (rawBitrateBps > 0) {
            val equivalentKbps = (rawBitrateBps.toDouble() / 1000.0) * codec.efficiencyMultiplier
            score += ln(max(equivalentKbps, 1.0)) * 48.0
        }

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

        val audioBitrate = format.effectiveAudioBitrateBps ?: 0L
        score += when {
            audioBitrate >= 240_000L -> 42.0
            audioBitrate >= 120_000L -> 28.0
            audioBitrate >= 90_000L -> 16.0
            audioBitrate >= 60_000L -> 6.0
            else -> 0.0
        }

        if (format.resolutionSource == ValueSource.PROBED) {
            score += 25.0
        }
        return score
    }

    private fun computeHighestVideoBitrateScore(format: MediaFormat, config: SelectionConfig): Double {
        var score = watermarkScore(format, config.preferWatermarkFree)
        val verifiedVideoBr = format.effectiveVideoBitrateBps
        val fallbackTotalBr = format.effectiveTotalBitrateBps
        val effectiveBr = verifiedVideoBr ?: fallbackTotalBr

        if (effectiveBr != null && effectiveBr > 0L) {
            // Verified video-only bitrate gets priority over estimated container-only bitrate
            val verifiedBonus = if (verifiedVideoBr != null && format.videoBitrateSource == ValueSource.PROBED) 300.0 else 0.0
            score += verifiedBonus + ln(max(effectiveBr.toDouble() / 1000.0, 1.0)) * 220.0
        } else {
            // Unknown bitrate: do not rank as zero crash; sort gently by resolution below verified high-bitrate streams
            score += (format.shortEdge ?: 0) * 0.1
        }
        val shortEdge = format.shortEdge ?: 0
        score += applyQualityPreference(shortEdge * 0.25, shortEdge, config.qualityPreference)
        return score
    }

    private fun computeCompatibilityScore(format: MediaFormat, config: SelectionConfig): Double {
        var score = computeOverallScore(
            format,
            config.copy(codecPreference = CodecPreference.PREFER_H264_COMPATIBLE)
        )
        val isH264 = format.effectiveVideoCodec == VideoCodec.H264
        val isAacOrUnknown = format.effectiveAudioCodec == AudioCodec.AAC || format.effectiveAudioCodec == AudioCodec.UNKNOWN
        val isMp4 = (format.effectiveContainer ?: "mp4").equals("mp4", ignoreCase = true)
        val is8BitSdr = (format.effectiveVideoBitDepth ?: 8) <= 8 && !format.effectiveDynamicRange.isHdr

        if (isH264 && isAacOrUnknown && isMp4) score += 2200.0
        else if (isH264) score += 1400.0
        if (is8BitSdr) score += 150.0
        return score
    }

    private fun watermarkScore(format: MediaFormat, preferWatermarkFree: Boolean): Double {
        if (!preferWatermarkFree) return 0.0
        return when (format.watermarkStatus) {
            WatermarkStatus.NO_WATERMARK -> 1500.0
            WatermarkStatus.UNKNOWN -> 700.0
            WatermarkStatus.HAS_WATERMARK -> -1200.0
        }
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
            baseScore + 1200.0
        } else {
            baseScore - 2000.0 - (shortEdge - targetCap) * 0.6
        }
    }
}
