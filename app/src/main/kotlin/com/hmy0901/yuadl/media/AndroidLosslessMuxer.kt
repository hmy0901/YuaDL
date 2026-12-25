package com.hmy0901.yuadl.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.hmy0901.yuadl.core.media.LosslessStreamMuxer
import com.hmy0901.yuadl.core.media.MuxResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * Pure native Android lossless stream-copy remuxer using MediaExtractor + MediaMuxer.
 * Copies compressed video and audio packets verbatim without decoding or re-encoding.
 */
class AndroidLosslessMuxer : LosslessStreamMuxer {

    override suspend fun remuxLossless(
        videoInput: File,
        audioInput: File,
        outputFile: File
    ): MuxResult = withContext(Dispatchers.IO) {
        if (!videoInput.exists() || !audioInput.exists()) {
            return@withContext MuxResult.Failure("Source temp files missing for muxing")
        }

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(videoInput.absolutePath)
            audioExtractor.setDataSource(audioInput.absolutePath)

            val videoTrackSrc = findTrackIndex(videoExtractor, "video/")
                ?: return@withContext MuxResult.Failure("No video track found in temporary video file")
            val audioTrackSrc = findTrackIndex(audioExtractor, "audio/")
                ?: return@withContext MuxResult.Failure("No audio track found in temporary audio file")

            val videoFormat = videoExtractor.getTrackFormat(videoTrackSrc)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackSrc)

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }

            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            videoExtractor.selectTrack(videoTrackSrc)
            audioExtractor.selectTrack(audioTrackSrc)

            val maxBuf = maxOf(
                videoFormat.safeMaxInputSize(2 * 1024 * 1024),
                audioFormat.safeMaxInputSize(512 * 1024)
            )
            val buffer = ByteBuffer.allocateDirect(maxBuf)
            val bufferInfo = MediaCodec.BufferInfo()

            val videoSamples = copyTrackSamples(videoExtractor, muxer, muxVideoTrack, buffer, bufferInfo)
            val audioSamples = copyTrackSamples(audioExtractor, muxer, muxAudioTrack, buffer, bufferInfo)

            muxer.stop()
            muxer.release()
            muxer = null

            if (videoSamples <= 0L) {
                outputFile.delete()
                return@withContext MuxResult.Failure("Lossless mux produced 0 video samples")
            }

            MuxResult.Success(outputFile, videoSamples, audioSamples)
        } catch (e: Exception) {
            runCatching { muxer?.release() }
            if (outputFile.exists()) outputFile.delete()
            MuxResult.Failure("Lossless stream-copy mux failed: ${e.message}", e)
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun copyTrackSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        dstTrack: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo
    ): Long {
        var count = 0L
        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = extractor.sampleTime
            info.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)
            muxer.writeSampleData(dstTrack, buffer, info)
            extractor.advance()
            count++
        }
        return count
    }

    private fun mapExtractorFlagsToCodecFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return null
    }

    private fun MediaFormat.safeMaxInputSize(defaultBytes: Int): Int =
        if (containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            runCatching { getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(defaultBytes)
                .coerceAtLeast(defaultBytes)
        } else defaultBytes
}
