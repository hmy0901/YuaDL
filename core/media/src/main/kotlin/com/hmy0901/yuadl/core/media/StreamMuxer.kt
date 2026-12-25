package com.hmy0901.yuadl.core.media

import java.io.File

/**
 * Lossless stream-copy remuxer interface.
 * Implementations MUST strictly copy compressed video & audio packets without transcoding,
 * upscaling, frame interpolation, or bitrate inflation.
 */
interface LosslessStreamMuxer {
    /**
     * Remuxes separate [videoInput] and [audioInput] streams into [outputFile] using stream copy.
     * On failure, [videoInput] and [audioInput] MUST remain intact for user recovery/retry.
     */
    suspend fun remuxLossless(
        videoInput: File,
        audioInput: File,
        outputFile: File
    ): MuxResult
}

sealed class MuxResult {
    data class Success(val outputFile: File, val copiedVideoSamples: Long, val copiedAudioSamples: Long) : MuxResult()
    data class Failure(val reason: String, val cause: Throwable? = null) : MuxResult()
}

/**
 * JVM fallback stub when running pure JVM unit tests without Android MediaMuxer.
 */
class UnsupportedJvmMuxer : LosslessStreamMuxer {
    override suspend fun remuxLossless(videoInput: File, audioInput: File, outputFile: File): MuxResult =
        MuxResult.Failure("Lossless stream-copy muxing requires Android MediaMuxer runtime")
}
