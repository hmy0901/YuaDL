package com.hmy0901.yuadl.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Platform {
    DOUYIN,
    WEIBO,
    UNKNOWN
}

@Serializable
enum class ValueSource {
    PROBED,
    DECLARED,
    UNKNOWN
}

@Serializable
enum class WatermarkStatus {
    NO_WATERMARK,
    HAS_WATERMARK,
    UNKNOWN
}

@Serializable
enum class StreamDeliveryType {
    PROGRESSIVE_MP4,
    SEPARATE_AV,
    HLS_M3U8,
    UNKNOWN
}

@Serializable
enum class DynamicRange {
    SDR,
    HDR10,
    HLG,
    DOLBY_VISION,
    HDR_GENERIC,
    UNKNOWN;

    val isHdr: Boolean
        get() = this == HDR10 || this == HLG || this == DOLBY_VISION || this == HDR_GENERIC
}

@Serializable
enum class VideoCodec(val displayName: String, val efficiencyMultiplier: Double) {
    AV1("AV1", 1.55),
    HEVC("HEVC (H.265)", 1.35),
    VP9("VP9", 1.25),
    H264("H.264 (AVC)", 1.0),
    UNKNOWN("Unknown", 1.0);

    companion object {
        fun fromString(raw: String?): VideoCodec {
            if (raw.isNullOrBlank()) return UNKNOWN
            val s = raw.lowercase()
            return when {
                s.contains("av01") || s.contains("av1") -> AV1
                s.contains("hvc1") || s.contains("hev1") || s.contains("hevc") || s.contains("h265") || s.contains("265") || s.contains("bytevc1") -> HEVC
                s.contains("vp09") || s.contains("vp9") -> VP9
                s.contains("avc") || s.contains("h264") || s.contains("264") -> H264
                else -> UNKNOWN
            }
        }
    }
}

@Serializable
enum class AudioCodec(val displayName: String) {
    FLAC("FLAC"),
    OPUS("Opus"),
    AAC("AAC"),
    MP3("MP3"),
    UNKNOWN("Unknown");

    companion object {
        fun fromString(raw: String?): AudioCodec {
            if (raw.isNullOrBlank()) return UNKNOWN
            val s = raw.lowercase()
            return when {
                s.contains("flac") -> FLAC
                s.contains("opus") -> OPUS
                s.contains("mp4a") || s.contains("aac") -> AAC
                s.contains("mp3") || s.contains("mp4a.6b") -> MP3
                else -> UNKNOWN
            }
        }
    }
}

@Serializable
data class DeclaredMediaMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val fps: Double? = null,
    val videoCodec: VideoCodec = VideoCodec.UNKNOWN,
    val rawVideoCodec: String? = null,
    val audioCodec: AudioCodec = AudioCodec.UNKNOWN,
    val rawAudioCodec: String? = null,
    val videoBitrateBps: Long? = null,
    val audioBitrateBps: Long? = null,
    val totalBitrateBps: Long? = null,
    val dynamicRange: DynamicRange = DynamicRange.UNKNOWN,
    val container: String? = null,
    val fileSizeBytes: Long? = null,
    val durationMs: Long? = null,
    val audioSampleRateHz: Int? = null,
    val audioChannels: Int? = null
)

@Serializable
data class ProbedMediaMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val fps: Double? = null,
    val videoCodec: VideoCodec = VideoCodec.UNKNOWN,
    val rawVideoCodec: String? = null,
    val audioCodec: AudioCodec = AudioCodec.UNKNOWN,
    val rawAudioCodec: String? = null,
    val videoBitrateBps: Long? = null,
    val audioBitrateBps: Long? = null,
    val totalBitrateBps: Long? = null,
    val dynamicRange: DynamicRange = DynamicRange.UNKNOWN,
    val colorPrimaries: Int? = null,
    val colorTransfer: Int? = null,
    val colorMatrix: Int? = null,
    val container: String? = null,
    val fileSizeBytes: Long? = null,
    val durationMs: Long? = null,
    val audioSampleRateHz: Int? = null,
    val audioChannels: Int? = null,
    val hasVideoTrack: Boolean = false,
    val hasAudioTrack: Boolean = false,
    val isIntegrityValid: Boolean = false,
    val integrityDetails: String? = null
)

@Serializable
data class MediaFormat(
    val id: String,
    val formatLabel: String,
    val videoUrl: String,
    val audioUrl: String? = null,
    val backupUrls: List<String> = emptyList(),
    val deliveryType: StreamDeliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
    val httpHeaders: Map<String, String> = emptyMap(),
    val watermarkStatus: WatermarkStatus = WatermarkStatus.UNKNOWN,
    val declared: DeclaredMediaMetadata = DeclaredMediaMetadata(),
    val probed: ProbedMediaMetadata? = null,
    val qualityScore: Double = 0.0,
    val isRecommended: Boolean = false,
    val requiresLogin: Boolean = false,
    val sourceNote: String? = null
) {
    val effectiveWidth: Int? get() = probed?.width ?: declared.width
    val effectiveHeight: Int? get() = probed?.height ?: declared.height
    val resolutionSource: ValueSource
        get() = when {
            probed?.width != null && probed.height != null -> ValueSource.PROBED
            declared.width != null && declared.height != null -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveFps: Double? get() = probed?.fps ?: declared.fps
    val fpsSource: ValueSource
        get() = when {
            probed?.fps != null -> ValueSource.PROBED
            declared.fps != null -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveVideoCodec: VideoCodec
        get() = probed?.videoCodec?.takeIf { it != VideoCodec.UNKNOWN }
            ?: declared.videoCodec

    val videoCodecSource: ValueSource
        get() = when {
            probed?.videoCodec != null && probed.videoCodec != VideoCodec.UNKNOWN -> ValueSource.PROBED
            declared.videoCodec != VideoCodec.UNKNOWN -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveAudioCodec: AudioCodec
        get() = probed?.audioCodec?.takeIf { it != AudioCodec.UNKNOWN }
            ?: declared.audioCodec

    val effectiveDynamicRange: DynamicRange
        get() = probed?.dynamicRange?.takeIf { it != DynamicRange.UNKNOWN }
            ?: declared.dynamicRange

    val dynamicRangeSource: ValueSource
        get() = when {
            probed?.dynamicRange != null && probed.dynamicRange != DynamicRange.UNKNOWN -> ValueSource.PROBED
            declared.dynamicRange != DynamicRange.UNKNOWN -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveVideoBitrateBps: Long?
        get() = probed?.videoBitrateBps?.takeIf { it > 0 }
            ?: declared.videoBitrateBps?.takeIf { it > 0 }

    val effectiveAudioBitrateBps: Long?
        get() = probed?.audioBitrateBps?.takeIf { it > 0 }
            ?: declared.audioBitrateBps?.takeIf { it > 0 }

    val effectiveTotalBitrateBps: Long?
        get() = probed?.totalBitrateBps?.takeIf { it > 0 }
            ?: declared.totalBitrateBps?.takeIf { it > 0 }

    val bitrateSource: ValueSource
        get() = when {
            (probed?.totalBitrateBps ?: 0) > 0 || (probed?.videoBitrateBps ?: 0) > 0 -> ValueSource.PROBED
            (declared.totalBitrateBps ?: 0) > 0 || (declared.videoBitrateBps ?: 0) > 0 -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveContainer: String? get() = probed?.container ?: declared.container
    val effectiveFileSizeBytes: Long?
        get() = probed?.fileSizeBytes?.takeIf { it > 0 } ?: declared.fileSizeBytes?.takeIf { it > 0 }
    val effectiveDurationMs: Long?
        get() = probed?.durationMs?.takeIf { it > 0 } ?: declared.durationMs?.takeIf { it > 0 }

    /** Short edge (e.g., 1080 for 1080x1920 or 1920x1080, 2160 for 3840x2160). */
    val shortEdge: Int?
        get() {
            val w = effectiveWidth ?: return null
            val h = effectiveHeight ?: return null
            return minOf(w, h)
        }

    /** Long edge (e.g., 1920 for 1080x1920, 3840 for 3840x2160). */
    val longEdge: Int?
        get() {
            val w = effectiveWidth ?: return null
            val h = effectiveHeight ?: return null
            return maxOf(w, h)
        }

    val qualityTierLabel: String
        get() {
            val s = shortEdge ?: return "Unknown"
            val l = longEdge ?: s
            return when {
                s >= 2160 || l >= 3840 -> "4K"
                s >= 1440 || l >= 2560 -> "2K"
                s >= 1080 || l >= 1920 -> "1080p"
                s >= 720 || l >= 1280 -> "720p"
                s >= 540 -> "${s}p"
                s >= 480 -> "480p"
                else -> "${s}p"
            }
        }

    val resolutionText: String
        get() {
            val w = effectiveWidth
            val h = effectiveHeight
            return if (w != null && h != null) "${w}x${h}" else "Unknown"
        }
}

@Serializable
enum class ExtractionNoticeCode {
    LOGIN_MAY_UNLOCK_HIGHER_QUALITY,
    FALLBACK_SHARE_ENDPOINT_USED,
    WATERMARK_FREE_UNAVAILABLE,
    MULTI_VIDEO_POST_DETECTED,
    SOME_FORMATS_UNPROBED
}

@Serializable
data class ExtractionNotice(
    val code: ExtractionNoticeCode,
    val message: String
)

@Serializable
data class MediaItem(
    val id: String,
    val platform: Platform,
    val sourceUrl: String,
    val canonicalUrl: String,
    val title: String,
    val description: String = "",
    val authorName: String = "",
    val authorId: String = "",
    val coverUrl: String? = null,
    val durationMs: Long? = null,
    val createdAtEpochSec: Long? = null,
    val formats: List<MediaFormat> = emptyList(),
    val notices: List<ExtractionNotice> = emptyList(),
    val extractedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
enum class QualityPreference {
    BEST,
    UHD_4K,
    QHD_2K,
    FHD_1080P,
    HD_720P,
    DATA_SAVER
}

@Serializable
enum class CodecPreference {
    AUTO_BEST,
    PREFER_MODERN_HEVC_AV1,
    PREFER_H264_COMPATIBLE
}

@Serializable
enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    MUXING,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

@Serializable
enum class UpdateChannel {
    STABLE,
    BETA
}

sealed class ExtractorError(open val message: String, open val cause: Throwable? = null) {
    data class UnsupportedUrl(override val message: String) : ExtractorError(message)
    data class InvalidInput(override val message: String) : ExtractorError(message)
    data class LoginRequired(val platform: Platform, override val message: String) : ExtractorError(message)
    data class ContentUnavailable(override val message: String) : ExtractorError(message)
    data class AccessRestricted(override val message: String) : ExtractorError(message)
    data class RateLimited(override val message: String) : ExtractorError(message)
    data class NetworkError(override val message: String, override val cause: Throwable? = null) : ExtractorError(message, cause)
    data class ParseError(override val message: String, override val cause: Throwable? = null) : ExtractorError(message, cause)
}

sealed class ExtractionResult {
    data class Success(
        val items: List<MediaItem>,
        val notices: List<ExtractionNotice> = emptyList()
    ) : ExtractionResult()

    data class Failure(
        val error: ExtractorError
    ) : ExtractionResult()
}
