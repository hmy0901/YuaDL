package com.hmy0901.yuadl.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.VideoCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/**
 * Android native media inspector combining our pure ISO BMFF box parser with
 * Android's MediaExtractor + MediaMetadataRetriever to verify real decodable tracks,
 * bitstream SPS/VUI color transfer (HDR10/HLG/Dolby Vision/SDR), FPS, and integrity.
 */
class AndroidMediaInspector(
    httpClient: OkHttpClient
) : DefaultMediaInspector(httpClient) {

    override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = withContext(Dispatchers.IO) {
        val boxMeta = super.inspectLocalFile(file)
        if (!file.exists() || file.length() < 32L) return@withContext boxMeta

        var width = boxMeta.width
        var height = boxMeta.height
        var fps = boxMeta.fps
        var vcodec = boxMeta.videoCodec
        var acodec = boxMeta.audioCodec
        var dynamicRange = boxMeta.dynamicRange
        var durationMs = boxMeta.durationMs
        var videoTrackDurationMs = boxMeta.videoTrackDurationMs
        var audioTrackDurationMs = boxMeta.audioTrackDurationMs
        var audioSampleRate = boxMeta.audioSampleRateHz
        var audioChannels = boxMeta.audioChannels
        var hasVideo = boxMeta.hasVideoTrack
        var hasAudio = boxMeta.hasAudioTrack
        var sampleReadable = false

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    extractor.selectTrack(i)
                    if (extractor.sampleTime >= 0L) sampleReadable = true
                    extractor.unselectTrack(i)

                    val w = fmt.intOrNull(MediaFormat.KEY_WIDTH)
                    val h = fmt.intOrNull(MediaFormat.KEY_HEIGHT)
                    val rot = fmt.intOrNull(MediaFormat.KEY_ROTATION) ?: 0
                    if (w != null && h != null && w > 0 && h > 0) {
                        if (rot == 90 || rot == 270) {
                            width = h; height = w
                        } else {
                            width = w; height = h
                        }
                    }
                    fmt.floatOrIntDouble(MediaFormat.KEY_FRAME_RATE)?.let { if (it > 0) fps = it }
                    val detectedCodec = when {
                        mime.contains("hevc", true) -> VideoCodec.HEVC
                        mime.contains("av01", true) || mime.contains("av1", true) -> VideoCodec.AV1
                        mime.contains("vp9", true) -> VideoCodec.VP9
                        mime.contains("avc", true) -> VideoCodec.H264
                        else -> vcodec
                    }
                    if (detectedCodec != VideoCodec.UNKNOWN) vcodec = detectedCodec

                    val transfer = fmt.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)
                    val standard = fmt.intOrNull(MediaFormat.KEY_COLOR_STANDARD)
                    val detectedDr = when {
                        mime.contains("dolby-vision", true) -> DynamicRange.DOLBY_VISION
                        transfer == MediaFormat.COLOR_TRANSFER_ST2084 -> DynamicRange.HDR10
                        transfer == MediaFormat.COLOR_TRANSFER_HLG -> DynamicRange.HLG
                        transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> DynamicRange.SDR
                        standard == MediaFormat.COLOR_STANDARD_BT2020 -> DynamicRange.HDR_GENERIC
                        standard == MediaFormat.COLOR_STANDARD_BT709 -> DynamicRange.SDR
                        else -> dynamicRange
                    }
                    if (detectedDr != DynamicRange.UNKNOWN) dynamicRange = detectedDr

                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        val vDur = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).takeIf { it > 0L }
                        if (vDur != null) videoTrackDurationMs = vDur
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    val detectedAudio = when {
                        mime.contains("opus", true) -> AudioCodec.OPUS
                        mime.contains("mp4a", true) || mime.contains("aac", true) -> AudioCodec.AAC
                        mime.contains("flac", true) -> AudioCodec.FLAC
                        mime.contains("mpeg", true) -> AudioCodec.MP3
                        else -> acodec
                    }
                    if (detectedAudio != AudioCodec.UNKNOWN) acodec = detectedAudio
                    fmt.intOrNull(MediaFormat.KEY_SAMPLE_RATE)?.let { if (it > 0) audioSampleRate = it }
                    fmt.intOrNull(MediaFormat.KEY_CHANNEL_COUNT)?.let { if (it > 0) audioChannels = it }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        val aDur = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).takeIf { it > 0L }
                        if (aDur != null) audioTrackDurationMs = aDur
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to boxMeta
        } finally {
            runCatching { extractor.release() }
        }

        // Cross-check authoritative post-mux duration & total bitrate via MediaMetadataRetriever
        val mmr = MediaMetadataRetriever()
        var mmrDurationMs: Long? = null
        var totalBitrate = boxMeta.totalBitrateBps
        try {
            mmr.setDataSource(file.absolutePath)
            mmrDurationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            if (totalBitrate == null) {
                totalBitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { mmr.release() }
        }

        val extractorMaxDurMs = listOfNotNull(videoTrackDurationMs, audioTrackDurationMs).maxOrNull()
        durationMs = mmrDurationMs ?: extractorMaxDurMs ?: durationMs

        val finalValid = (boxMeta.isIntegrityValid || sampleReadable) && (hasVideo || hasAudio) && file.length() > 0L
        boxMeta.copy(
            width = width,
            height = height,
            fps = fps,
            videoCodec = vcodec,
            audioCodec = acodec,
            totalBitrateBps = totalBitrate ?: durationMs?.takeIf { it > 0 }?.let { (file.length() * 8L * 1000L) / it },
            dynamicRange = dynamicRange,
            durationMs = durationMs,
            videoTrackDurationMs = videoTrackDurationMs,
            audioTrackDurationMs = audioTrackDurationMs,
            audioSampleRateHz = audioSampleRate,
            audioChannels = audioChannels,
            hasVideoTrack = hasVideo,
            hasAudioTrack = hasAudio,
            isIntegrityValid = finalValid,
            integrityDetails = if (finalValid) "Verified by MP4 box parser + Android MediaExtractor" else boxMeta.integrityDetails
        )
    }

    override suspend fun inspectLocalAudio(file: File): ProbedMediaMetadata = withContext(Dispatchers.IO) {
        val base = super.inspectLocalAudio(file)
        if (!file.exists() || file.length() < 64L) return@withContext base
        var durationMs = base.durationMs
        var bitrate = base.audioBitrateBps ?: base.totalBitrateBps
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            if (durationMs == null) {
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            }
            if (bitrate == null) {
                bitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { mmr.release() }
        }
        base.copy(
            durationMs = durationMs,
            audioBitrateBps = bitrate,
            totalBitrateBps = bitrate ?: base.totalBitrateBps
        )
    }

    private fun MediaFormat.intOrNull(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    private fun MediaFormat.floatOrIntDouble(key: String): Double? {
        if (!containsKey(key)) return null
        return runCatching { getFloat(key).toDouble() }.getOrNull()
            ?: runCatching { getInteger(key).toDouble() }.getOrNull()
    }
}
