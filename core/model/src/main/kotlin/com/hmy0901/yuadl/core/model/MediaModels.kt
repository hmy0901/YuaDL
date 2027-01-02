package com.hmy0901.yuadl.core.model

import kotlinx.serialization.Serializable
import java.net.URI

@Serializable
enum class Platform {
    DOUYIN,
    WEIBO,
    UNKNOWN
}

@Serializable
enum class MediaType {
    VIDEO,
    PHOTO_NOTE,
    MIXED,
    AUDIO
}

@Serializable
enum class MusicLengthPolicy {
    MATCH_PHOTOS_TRIM_OR_LOOP,
    MATCH_MUSIC_DURATION,
    NO_AUDIO
}

@Serializable
enum class SlideshowResolutionPreset {
    ORIGINAL_MAX,
    UHD_4K,
    QHD_2K,
    FHD_1080P,
    HD_720P
}

@Serializable
enum class SlideshowCanvasOrientation {
    AUTO_MATCH_PHOTOS,
    PORTRAIT_9_16,
    PORTRAIT_3_4,
    LANDSCAPE_16_9,
    LANDSCAPE_3_2,
    SQUARE_1_1
}

@Serializable
enum class SlideshowVideoCodecPreference {
    HEVC,
    H264
}

@Serializable
enum class SlideshowBitrateMode {
    AUTO_HIGH,
    MANUAL
}

@Serializable
enum class SlideshowCanvasFitMode {
    PRESERVE_QUALITY_UNIFIED_DISPLAY,
    PRESERVE_ORIGINAL_PIXELS,
    FIT_CANVAS,
    FILL_CANVAS_CROP
}

@Serializable
enum class SlideshowAutoAspectStrategy {
    SMART_DOMINANT_RATIO,
    LEGACY_MIN_ENCLOSING
}

@Serializable
enum class MotionSlideshowPolicy {
    LOOP_OR_TRIM_TO_SLIDE_DURATION,
    USE_STILL_FRAME_ONLY
}

@Serializable
enum class MotionAudioPolicy {
    MUTE_MOTION_KEEP_BGM,
    KEEP_MOTION_AUDIO_WHEN_NO_BGM
}

@Serializable
data class SlideshowComposeOptions(
    val secondsPerPhoto: Double = 3.0,
    val musicPolicy: MusicLengthPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP,
    val fps: Int = 30,
    val resolutionPreset: SlideshowResolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
    val canvasFitMode: SlideshowCanvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
    val canvasOrientation: SlideshowCanvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
    val videoCodec: SlideshowVideoCodecPreference = SlideshowVideoCodecPreference.HEVC,
    val bitrateMode: SlideshowBitrateMode = SlideshowBitrateMode.AUTO_HIGH,
    val manualBitrateMbps: Int? = null,
    val allowDownscaleFallback: Boolean = false,
    val approvedFallbackCanvasWidth: Int? = null,
    val approvedFallbackCanvasHeight: Int? = null,
    val maxShortEdge: Int = 2160,
    val motionPolicy: MotionSlideshowPolicy = MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION,
    val motionAudioPolicy: MotionAudioPolicy = MotionAudioPolicy.MUTE_MOTION_KEEP_BGM,
    val autoAspectStrategy: SlideshowAutoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO
)

/**
 * Unified duration rounding rule across filenames, UI duration display, history records, and detail sheets.
 * Rounds half-up to nearest integer second (minimum 1s for any positive duration > 0ms).
 */
object DurationRounding {
    fun msToDisplaySeconds(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        return ((durationMs + 500L) / 1000L).coerceAtLeast(1L)
    }
}

@Serializable
enum class AuthContext {
    ANONYMOUS,
    AUTHENTICATED
}

@Serializable
enum class ValueSource {
    PROBED,
    DECLARED,
    ESTIMATED,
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
    IMAGE_ASSET,
    AUDIO_ASSET,
    MOTION_PHOTO_PAIR,
    MOTION_PHOTO_SINGLE,
    LOCAL_SLIDESHOW_SYNTH,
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
    val videoBitDepth: Int? = null,
    val audioCodec: AudioCodec = AudioCodec.UNKNOWN,
    val rawAudioCodec: String? = null,
    val videoBitrateBps: Long? = null,
    val audioBitrateBps: Long? = null,
    val totalBitrateBps: Long? = null,
    val dynamicRange: DynamicRange = DynamicRange.UNKNOWN,
    val container: String? = null,
    val fileSizeBytes: Long? = null,
    val durationMs: Long? = null,
    val videoTrackDurationMs: Long? = null,
    val audioTrackDurationMs: Long? = null,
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
    val videoBitDepth: Int? = null,
    val audioCodec: AudioCodec = AudioCodec.UNKNOWN,
    val rawAudioCodec: String? = null,
    val videoBitrateBps: Long? = null,
    val audioBitrateBps: Long? = null,
    val totalBitrateBps: Long? = null,
    val totalBitrateIsEstimated: Boolean = false,
    val dynamicRange: DynamicRange = DynamicRange.UNKNOWN,
    val colorPrimaries: Int? = null,
    val colorTransfer: Int? = null,
    val colorMatrix: Int? = null,
    val container: String? = null,
    val fileSizeBytes: Long? = null,
    val durationMs: Long? = null,
    val videoTrackDurationMs: Long? = null,
    val audioTrackDurationMs: Long? = null,
    val audioSampleRateHz: Int? = null,
    val audioChannels: Int? = null,
    val hasVideoTrack: Boolean = false,
    val hasAudioTrack: Boolean = false,
    val supportsRangeResume: Boolean? = null,
    val resourceEtag: String? = null,
    val isPartialHeaderProbe: Boolean = false,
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
    val isMasterSource: Boolean = false,
    val requiresLogin: Boolean = false,
    val urlExpiresAtEpochSec: Long? = null,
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

    val effectiveVideoBitDepth: Int?
        get() = probed?.videoBitDepth ?: declared.videoBitDepth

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

    val videoBitrateSource: ValueSource
        get() = when {
            (probed?.videoBitrateBps ?: 0L) > 0L -> ValueSource.PROBED
            (declared.videoBitrateBps ?: 0L) > 0L -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveAudioBitrateBps: Long?
        get() = probed?.audioBitrateBps?.takeIf { it > 0 }
            ?: declared.audioBitrateBps?.takeIf { it > 0 }

    val effectiveTotalBitrateBps: Long?
        get() = probed?.totalBitrateBps?.takeIf { it > 0 }
            ?: declared.totalBitrateBps?.takeIf { it > 0 }

    val bitrateSource: ValueSource
        get() = when {
            (probed?.videoBitrateBps ?: 0L) > 0L -> ValueSource.PROBED
            (probed?.totalBitrateBps ?: 0L) > 0L ->
                if (probed?.totalBitrateIsEstimated == true) ValueSource.ESTIMATED else ValueSource.PROBED
            (declared.totalBitrateBps ?: 0L) > 0L || (declared.videoBitrateBps ?: 0L) > 0L -> ValueSource.DECLARED
            else -> ValueSource.UNKNOWN
        }

    val effectiveContainer: String? get() = probed?.container ?: declared.container
    val effectiveFileSizeBytes: Long?
        get() = probed?.fileSizeBytes?.takeIf { it > 0 } ?: declared.fileSizeBytes?.takeIf { it > 0 }
    val effectiveDurationMs: Long?
        get() = probed?.durationMs?.takeIf { it > 0 } ?: declared.durationMs?.takeIf { it > 0 }

    val shortEdge: Int?
        get() {
            val w = effectiveWidth ?: return null
            val h = effectiveHeight ?: return null
            return minOf(w, h)
        }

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

    val isDirectUrlSafeToCopy: Boolean
        get() = SafeDirectUrlPolicy.evaluate(videoUrl, httpHeaders).isSafe
}

data class DirectUrlSafetyResult(
    val isSafe: Boolean,
    val isShortLived: Boolean,
    val reason: String? = null
)

/**
 * Inspects a media URL before exposing "Copy Direct Link" to prevent accidental leakage
 * of cookies, auth tokens, PATs, or personal user identifiers.
 */
object SafeDirectUrlPolicy {
    private val blockedQueryKeys = setOf(
        "cookie", "sessionid", "sid_tt", "session_id", "sub", "subp",
        "access_token", "auth_token", "authorization", "token", "pat",
        "secret", "password", "uifid", "uid", "user_id", "sec_uid", "sec_user_id"
    )
    private val expiryQueryKeys = setOf("expires", "x-expires", "dy_q", "ssig")

    fun evaluate(url: String, headers: Map<String, String> = emptyMap()): DirectUrlSafetyResult {
        if (url.isBlank() || (!url.startsWith("https://", true) && !url.startsWith("http://", true))) {
            return DirectUrlSafetyResult(isSafe = false, isShortLived = false, reason = "INVALID_URL")
        }
        // Reject if request headers carry user auth/cookies (indicates session-bound URL)
        val hasSensitiveHeader = headers.keys.any { k ->
            val l = k.lowercase()
            l == "cookie" || l == "authorization" || l == "x-auth-token"
        }
        if (hasSensitiveHeader) {
            return DirectUrlSafetyResult(isSafe = false, isShortLived = true, reason = "REQUIRES_SESSION_AUTH")
        }
        val uri = runCatching { URI(url) }.getOrNull()
            ?: return DirectUrlSafetyResult(isSafe = false, isShortLived = false, reason = "MALFORMED_URL")
        if (!uri.userInfo.isNullOrBlank()) {
            return DirectUrlSafetyResult(isSafe = false, isShortLived = false, reason = "CONTAINS_USERINFO")
        }

        val query = uri.rawQuery.orEmpty()
        var shortLived = false
        if (query.isNotEmpty()) {
            query.split('&').forEach { pair ->
                val key = pair.substringBefore('=').lowercase()
                if (key in blockedQueryKeys) {
                    return DirectUrlSafetyResult(isSafe = false, isShortLived = true, reason = "CONTAINS_SENSITIVE_PARAM")
                }
                if (key in expiryQueryKeys) {
                    shortLived = true
                }
            }
        }
        val host = uri.host?.lowercase().orEmpty()
        if (host.contains("douyinvod.com") || host.contains("zjcdn.com") || host.contains("weibocdn.com")) {
            shortLived = true
        }
        return DirectUrlSafetyResult(isSafe = true, isShortLived = shortLived)
    }
}

@Serializable
enum class ExtractionNoticeCode {
    LOGIN_MAY_UNLOCK_HIGHER_QUALITY,
    FALLBACK_SHARE_ENDPOINT_USED,
    WATERMARK_FREE_UNAVAILABLE,
    MULTI_VIDEO_POST_DETECTED,
    SOME_FORMATS_UNPROBED,
    MASTER_STREAM_DISCOVERED,
    PARTIAL_MOOV_PROBED,
    PHOTO_POST_NO_PLATFORM_VIDEO,
    DOUYIN_PARTIAL_ORIGINAL_IMAGES,
    MIXED_MEDIA_POST_DETECTED,
    MOTION_PHOTOS_DETECTED,
    MOTION_PHOTO_SOURCE_UNAVAILABLE
}

@Serializable
enum class MotionAssetType {
    STATIC_IMAGE,
    ANIMATED_GIF,
    ANIMATED_WEBP,
    ANIMATED_APNG,
    ANIMATED_HEIF,
    LIVE_PHOTO_PAIR,
    SINGLE_FILE_MOTION_PHOTO,
    MOTION_UNAVAILABLE
}

@Serializable
enum class MotionDownloadMode {
    COMPLETE_MOTION_PHOTO,
    STATIC_IMAGE_ONLY,
    MOTION_VIDEO_ONLY,
    ORIGINAL_ANIMATED_FILE
}

@Serializable
enum class MotionPhotoOutputMode {
    PAIRED_STILL_AND_VIDEO,
    EXPERIMENTAL_SINGLE_FILE_MOTION_PHOTO
}

@Serializable
data class MotionVideoVariant(
    val id: String,
    val label: String,
    val url: String,
    val backupUrls: List<String> = emptyList(),
    val videoUri: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val resolutionSource: ValueSource = ValueSource.DECLARED,
    val fps: Double? = null,
    val durationMs: Long? = null,
    val videoCodec: VideoCodec = VideoCodec.UNKNOWN,
    val videoBitDepth: Int? = null,
    val bitrateBps: Long? = null,
    val fileSizeBytes: Long? = null,
    val hasAudio: Boolean? = null,
    val container: String = "mp4",
    val mimeType: String = "video/mp4",
    val isMasterSource: Boolean = false,
    val httpHeaders: Map<String, String> = emptyMap(),
    val sourceNote: String? = null
) {
    val resolutionText: String?
        get() = if (width != null && height != null && width > 0 && height > 0) "${width}x${height}" else null

    val isDirectUrlSafeToCopy: Boolean
        get() = SafeDirectUrlPolicy.evaluate(url, httpHeaders).isSafe
}

@Serializable
data class ExtractionNotice(
    val code: ExtractionNoticeCode,
    val message: String,
    val detailArg: String? = null
)

@Serializable
data class ImageVariant(
    val id: String,
    val label: String,
    val url: String,
    val backupUrls: List<String> = emptyList(),
    val width: Int? = null,
    val height: Int? = null,
    val resolutionSource: ValueSource = ValueSource.DECLARED,
    val format: String? = null,
    val mimeType: String? = null,
    val fileSizeBytes: Long? = null,
    val watermarkStatus: WatermarkStatus = WatermarkStatus.UNKNOWN,
    val isUnresizedOriginal: Boolean = false,
    val httpHeaders: Map<String, String> = emptyMap(),
    val sourceNote: String? = null
) {
    val resolutionText: String?
        get() = if (width != null && height != null && width > 0 && height > 0) "${width}x${height}" else null

    val isDirectUrlSafeToCopy: Boolean
        get() = SafeDirectUrlPolicy.evaluate(url, httpHeaders).isSafe
}

@Serializable
data class PhotoAsset(
    val index: Int,
    val id: String,
    val originUri: String? = null,
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val isAnimatedGif: Boolean = false,
    val livePhotoVideoUrl: String? = null,
    val livePhotoHeaders: Map<String, String> = emptyMap(),
    val variants: List<ImageVariant> = emptyList(),
    val itemId: String? = null,
    val pairId: String? = null,
    val motionType: MotionAssetType = when {
        isAnimatedGif -> MotionAssetType.ANIMATED_GIF
        !livePhotoVideoUrl.isNullOrBlank() -> MotionAssetType.LIVE_PHOTO_PAIR
        else -> MotionAssetType.STATIC_IMAGE
    },
    val clipType: Int? = null,
    val motionVariants: List<MotionVideoVariant> = emptyList(),
    val motionUnavailableReason: String? = null,
    val animationFrameCount: Int? = null,
    val animationDurationMs: Long? = null,
    val animationLoopCount: Int? = null
) {
    val bestVariant: ImageVariant? get() = variants.firstOrNull()
    val bestMotionVariant: MotionVideoVariant? get() = motionVariants.firstOrNull()
    val effectiveWidth: Int? get() = bestVariant?.width ?: width
    val effectiveHeight: Int? get() = bestVariant?.height ?: height
    val effectiveFormat: String? get() = bestVariant?.format
    val effectiveMimeType: String? get() = bestVariant?.mimeType
    val effectiveSizeBytes: Long? get() = bestVariant?.fileSizeBytes
    val previewUrl: String? get() = thumbnailUrl ?: bestVariant?.url
    val effectiveMotionVideoUrl: String? get() = bestMotionVariant?.url ?: livePhotoVideoUrl
    val hasMotionVideo: Boolean get() = !effectiveMotionVideoUrl.isNullOrBlank()
    val isSingleAnimatedImage: Boolean
        get() = motionType == MotionAssetType.ANIMATED_GIF ||
            motionType == MotionAssetType.ANIMATED_WEBP ||
            motionType == MotionAssetType.ANIMATED_APNG ||
            motionType == MotionAssetType.ANIMATED_HEIF ||
            motionType == MotionAssetType.SINGLE_FILE_MOTION_PHOTO ||
            isAnimatedGif
    val isMotionAsset: Boolean
        get() = motionType != MotionAssetType.STATIC_IMAGE && motionType != MotionAssetType.MOTION_UNAVAILABLE
    val isMotionUnavailable: Boolean
        get() = motionType == MotionAssetType.MOTION_UNAVAILABLE
}

@Serializable
data class AudioAsset(
    val id: String,
    val title: String = "",
    val author: String = "",
    val url: String,
    val backupUrls: List<String> = emptyList(),
    val coverUrl: String? = null,
    val durationMs: Long? = null,
    val audioCodec: AudioCodec = AudioCodec.UNKNOWN,
    val container: String? = null,
    val mimeType: String? = null,
    val bitrateBps: Long? = null,
    val sampleRateHz: Int? = null,
    val channels: Int? = null,
    val fileSizeBytes: Long? = null,
    val httpHeaders: Map<String, String> = emptyMap(),
    val sourceNote: String? = null
) {
    val isDirectUrlSafeToCopy: Boolean
        get() = SafeDirectUrlPolicy.evaluate(url, httpHeaders).isSafe
}

@Serializable
data class MediaItem(
    val id: String,
    val platform: Platform,
    val mediaType: MediaType = MediaType.VIDEO,
    val authContext: AuthContext = AuthContext.ANONYMOUS,
    val sourceUrl: String,
    val canonicalUrl: String,
    val title: String,
    val description: String = "",
    val authorName: String = "",
    val authorId: String = "",
    val coverUrl: String? = null,
    val durationMs: Long? = null,
    val createdAtEpochSec: Long? = null,
    val originTotalBitrateBps: Long? = null,
    val formats: List<MediaFormat> = emptyList(),
    val photos: List<PhotoAsset> = emptyList(),
    val audioTrack: AudioAsset? = null,
    val hasPlatformVideo: Boolean = formats.isNotEmpty(),
    val notices: List<ExtractionNotice> = emptyList(),
    val extractedAtEpochMs: Long = System.currentTimeMillis()
) {
    val isPhotoPost: Boolean
        get() = mediaType == MediaType.PHOTO_NOTE || (photos.isNotEmpty() && formats.isEmpty())

    val isMixedPost: Boolean
        get() = mediaType == MediaType.MIXED || (photos.isNotEmpty() && formats.isNotEmpty())

    val photoCount: Int
        get() = photos.size

    val motionPhotoCount: Int
        get() = photos.count { it.isMotionAsset }

    val motionUnavailableCount: Int
        get() = photos.count { it.isMotionUnavailable }
}

@Serializable
enum class SelectionStrategy {
    HIGHEST_OVERALL,
    HIGHEST_VIDEO_BITRATE,
    HIGHEST_COMPATIBILITY
}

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
    RESOLVING,
    PROBING,
    DOWNLOADING,
    RECOVERING,
    WAITING_FOR_NETWORK,
    WAITING_FOR_SYSTEM,
    PAUSED,
    MUXING,
    PACKAGING,
    COMPOSING,
    VERIFYING,
    SAVING,
    COMPLETED,
    FAILED,
    CANCELLED
}

@Serializable
data class TransferStageTiming(
    val stage: String,
    val durationMs: Long,
    val bytes: Long = 0L,
    val detail: String? = null
)

@Serializable
data class TransferTelemetrySummary(
    val totalWallMs: Long = 0L,
    val networkTransferMs: Long = 0L,
    val dnsMs: Long = 0L,
    val connectMs: Long = 0L,
    val tlsMs: Long = 0L,
    val ttfbMs: Long = 0L,
    val retryWaitMs: Long = 0L,
    val verifyMs: Long = 0L,
    val packageOrComposeMs: Long = 0L,
    val saveExportMs: Long = 0L,
    val bytesTransferred: Long = 0L,
    val effectiveThroughputBytesPerSec: Long = 0L,
    val requestCount: Int = 0,
    val retryCount: Int = 0,
    val cacheHitCount: Int = 0,
    val segmentCount: Int = 1,
    val protocol: String = "",
    val httpStatuses: Map<Int, Int> = emptyMap(),
    val errorCategory: String? = null,
    val stages: List<TransferStageTiming> = emptyList()
) {
    fun toSanitizedDiagnosticBlock(): String = DiagnosticsSanitizer.sanitize(
        buildString {
            appendLine("--- Transfer Telemetry (Monotonic Clock) ---")
            appendLine("totalWallMs=$totalWallMs bytes=$bytesTransferred throughputBps=$effectiveThroughputBytesPerSec reqs=$requestCount retries=$retryCount cacheHits=$cacheHitCount segments=$segmentCount proto=$protocol")
            appendLine("phaseMs: dns=$dnsMs connect=$connectMs tls=$tlsMs ttfb=$ttfbMs netTransfer=$networkTransferMs retryWait=$retryWaitMs verify=$verifyMs packageCompose=$packageOrComposeMs saveExport=$saveExportMs")
            if (httpStatuses.isNotEmpty()) {
                appendLine("httpStatuses=${httpStatuses.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }}")
            }
            if (!errorCategory.isNullOrBlank()) {
                appendLine("errorCategory=$errorCategory")
            }
            if (stages.isNotEmpty()) {
                appendLine("stages=${stages.joinToString("; ") { "${it.stage}:${it.durationMs}ms" + (if (it.bytes > 0) "(${it.bytes}B)" else "") }}")
            }
        }
    )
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
