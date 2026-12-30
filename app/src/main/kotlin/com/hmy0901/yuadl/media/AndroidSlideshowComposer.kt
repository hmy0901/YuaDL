package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.hmy0901.yuadl.core.downloader.DownloadControlHandle
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.core.media.SlideshowPlanCalculator
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToLong

sealed class SlideshowComposeResult {
    data class Success(
        val outputFile: File,
        val plan: SlideshowPlan,
        val audioIncluded: Boolean
    ) : SlideshowComposeResult()

    data object Cancelled : SlideshowComposeResult()
    data class EncoderUnsupported(val reason: String) : SlideshowComposeResult()
    data class Failed(val reason: String, val cause: Throwable? = null) : SlideshowComposeResult()
}

/**
 * Lightweight native Android slideshow composer built exclusively on Android framework
 * MediaCodec + MediaMuxer + MediaExtractor + BitmapFactory (zero FFmpeg APK bloat).
 *
 * Key properties:
 * - Explicitly local re-encoded H.264/AAC MP4 (NOT a platform original stream)
 * - Preserves photo aspect ratio via letterbox/pillarbox (never crops original photos)
 * - Handles EXIF orientation and power-of-2 BitmapFactory downsampling to prevent OOM
 * - Uses MediaCodec.getInputImage() with COLOR_FormatYUV420Flexible for universal vendor stride support
 * - Losslessly copies AAC audio when source is M4A/AAC, or transcodes MP3/other audio via MediaCodec
 */
class AndroidSlideshowComposer {

    fun findCompatibleAvcEncoderName(): String? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            if (info.supportedTypes.none { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) continue
            val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
            if (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) {
                return info.name
            }
        }
        return null
    }

    suspend fun compose(
        photoFiles: List<File>,
        audioFile: File?,
        outputFile: File,
        options: SlideshowComposeOptions,
        control: DownloadControlHandle = DownloadControlHandle(),
        onProgress: (Int) -> Unit = {}
    ): SlideshowComposeResult = withContext(Dispatchers.IO) {
        if (photoFiles.isEmpty()) {
            return@withContext SlideshowComposeResult.Failed("No photos provided for slideshow synthesis")
        }
        val encoderName = findCompatibleAvcEncoderName()
            ?: return@withContext SlideshowComposeResult.EncoderUnsupported(
                "Device does not expose an H.264 MediaCodec encoder supporting COLOR_FormatYUV420Flexible"
            )

        // Step 1: Read photo dimensions (bounds only — zero pixel memory!) + EXIF orientation
        val photoDims = photoFiles.map { file ->
            readDisplayDimensions(file)
        }
        val audioDurationMs = audioFile?.takeIf { it.exists() && it.length() > 64L }?.let { probeAudioDurationMs(it) }
        val plan = SlideshowPlanCalculator.buildPlan(photoDims, options, audioDurationMs)

        val videoOnlyFile = File(outputFile.parentFile, "${outputFile.name}.vidonly.tmp")
        val aacAudioFile = File(outputFile.parentFile, "${outputFile.name}.audio.tmp")
        try {
            if (videoOnlyFile.exists()) videoOnlyFile.delete()
            if (outputFile.exists()) outputFile.delete()

            // Step 2: Encode photo sequence to H.264 elementary MP4 via MediaCodec + MediaMuxer
            encodePhotosToMp4(
                encoderName = encoderName,
                photoFiles = photoFiles,
                plan = plan,
                outputMp4 = videoOnlyFile,
                control = control,
                onProgress = { videoPct ->
                    onProgress((videoPct * if (plan.includeAudio) 0.85 else 0.98).toInt().coerceIn(0, 99))
                }
            )
            if (control.isCancelled) {
                videoOnlyFile.delete()
                return@withContext SlideshowComposeResult.Cancelled
            }

            // Step 3: Mux audio (direct AAC copy if M4A/AAC, or MediaCodec decode->AAC encode if MP3)
            var audioIncluded = false
            if (plan.includeAudio && audioFile != null && audioFile.exists()) {
                val preparedAudio = prepareAacAudioSource(audioFile, aacAudioFile, plan.totalDurationMs, control)
                if (control.isCancelled) {
                    videoOnlyFile.delete()
                    aacAudioFile.delete()
                    return@withContext SlideshowComposeResult.Cancelled
                }
                if (preparedAudio != null) {
                    muxVideoAndLoopedAudio(
                        videoMp4 = videoOnlyFile,
                        audioFile = preparedAudio,
                        outputMp4 = outputFile,
                        targetDurationUs = plan.totalDurationMs * 1000L
                    )
                    audioIncluded = true
                } else {
                    // Graceful fallback: deliver silent video rather than failing completely if audio codec unsupported
                    videoOnlyFile.copyTo(outputFile, overwrite = true)
                }
            } else {
                if (!videoOnlyFile.renameTo(outputFile)) {
                    videoOnlyFile.copyTo(outputFile, overwrite = true)
                    videoOnlyFile.delete()
                }
            }

            onProgress(100)
            SlideshowComposeResult.Success(
                outputFile = outputFile,
                plan = plan,
                audioIncluded = audioIncluded
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            outputFile.delete()
            SlideshowComposeResult.Cancelled
        } catch (e: Exception) {
            outputFile.delete()
            SlideshowComposeResult.Failed("Local slideshow encoding failed: ${e.message ?: e::class.simpleName}", e)
        } finally {
            videoOnlyFile.delete()
            aacAudioFile.delete()
        }
    }

    private suspend fun encodePhotosToMp4(
        encoderName: String,
        photoFiles: List<File>,
        plan: SlideshowPlan,
        outputMp4: File,
        control: DownloadControlHandle,
        onProgress: (Int) -> Unit
    ) {
        val width = plan.canvasWidth
        val height = plan.canvasHeight
        val fps = plan.fps
        val bitrate = max(3_000_000, ((width.toLong() * height.toLong() * 3L)).toInt().coerceAtMost(8_000_000))

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createByCodecName(encoderName)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrackIndex = -1

        val canvasBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val argbPixels = IntArray(width * height)

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val bufferInfo = MediaCodec.BufferInfo()
            val frameDurationUs = 1_000_000L / fps
            val totalFrames = max(1L, ((plan.totalDurationMs * fps) / 1000.0).roundToLong())
            var emittedFrames = 0L

            fun drainEncoder(endOfStream: Boolean) {
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                videoTrackIndex = muxer!!.addTrack(codec.outputFormat)
                                muxer!!.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer!!.writeSampleData(videoTrackIndex, outBuf, bufferInfo)
                            }
                            val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outIdx, false)
                            if (isEos) return
                        }
                    }
                }
            }

            for (segment in plan.segments) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return

                val photoFile = photoFiles[segment.photoIndex]
                val decoded = decodeOrientedBitmapSampled(photoFile, width, height)
                canvas.drawColor(Color.BLACK)
                if (decoded != null) {
                    val dst = Rect(segment.destRect.left, segment.destRect.top, segment.destRect.right, segment.destRect.bottom)
                    canvas.drawBitmap(decoded, null, dst, drawPaint)
                    decoded.recycle()
                }
                canvasBitmap.getPixels(argbPixels, 0, width, 0, 0, width, height)
                val (yPlane, uPlane, vPlane) = SlideshowPlanCalculator.argbToI420(argbPixels, width, height)

                val segmentFrames = max(1, ((segment.durationMs * fps) / 1000.0).roundToLong().toInt())
                for (f in 0 until segmentFrames) {
                    currentCoroutineContext().ensureActive()
                    if (control.isCancelled) return

                    var inputIdx = -1
                    while (inputIdx < 0) {
                        drainEncoder(false)
                        inputIdx = codec.dequeueInputBuffer(10_000L)
                    }
                    val inputImage = codec.getInputImage(inputIdx)
                    if (inputImage != null) {
                        writeI420ToMediaImage(inputImage, yPlane, uPlane, vPlane, width, height)
                    } else {
                        val buf = codec.getInputBuffer(inputIdx)
                        if (buf != null) {
                            buf.clear()
                            buf.put(yPlane)
                            buf.put(uPlane)
                            buf.put(vPlane)
                        }
                    }
                    val ptsUs = emittedFrames * frameDurationUs
                    val yuvSize = (width * height * 3) / 2
                    codec.queueInputBuffer(inputIdx, 0, yuvSize, ptsUs, 0)
                    emittedFrames++
                    drainEncoder(false)
                    onProgress(((emittedFrames * 100L) / totalFrames).toInt().coerceIn(0, 99))
                }
            }

            // Signal End-Of-Stream
            var eosIdx = -1
            while (eosIdx < 0) {
                drainEncoder(false)
                eosIdx = codec.dequeueInputBuffer(10_000L)
            }
            codec.queueInputBuffer(eosIdx, 0, 0, emittedFrames * frameDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drainEncoder(true)
        } finally {
            canvasBitmap.recycle()
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private fun writeI420ToMediaImage(
        image: Image,
        yPlane: ByteArray,
        uPlane: ByteArray,
        vPlane: ByteArray,
        width: Int,
        height: Int
    ) {
        val planes = image.planes
        writePlane(planes[0], yPlane, width, height)
        writePlane(planes[1], uPlane, width / 2, height / 2)
        writePlane(planes[2], vPlane, width / 2, height / 2)
    }

    private fun writePlane(plane: Image.Plane, src: ByteArray, planeWidth: Int, planeHeight: Int) {
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (pixelStride == 1 && rowStride == planeWidth) {
            buf.position(0)
            buf.put(src, 0, planeWidth * planeHeight)
            return
        }
        val rowBuf = ByteArray(planeWidth)
        for (row in 0 until planeHeight) {
            val srcOff = row * planeWidth
            val dstRowOff = row * rowStride
            if (pixelStride == 1) {
                buf.position(dstRowOff)
                System.arraycopy(src, srcOff, rowBuf, 0, planeWidth)
                buf.put(rowBuf)
            } else {
                for (col in 0 until planeWidth) {
                    buf.put(dstRowOff + col * pixelStride, src[srcOff + col])
                }
            }
        }
    }

    /**
     * Returns [audioFile] directly if it is already MP4-muxable AAC (`audio/mp4a-latm`),
     * or transcodes MP3/other decodable audio into an AAC M4A temp file via native MediaCodec.
     */
    private suspend fun prepareAacAudioSource(
        audioFile: File,
        tempAacOut: File,
        maxDurationMs: Long,
        control: DownloadControlHandle
    ): File? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var audioTrackIdx = -1
            var audioFmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    audioFmt = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || audioFmt == null) return null
            val mime = audioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)) {
                return audioFile
            }
            // Transcode MP3/OGG/etc. to AAC M4A using native MediaCodec
            return transcodeAudioToAacM4a(audioFile, audioTrackIdx, audioFmt, tempAacOut, maxDurationMs, control)
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun transcodeAudioToAacM4a(
        inputFile: File,
        trackIndex: Int,
        inputFormat: MediaFormat,
        outputM4a: File,
        maxDurationMs: Long,
        control: DownloadControlHandle
    ): File? {
        val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
        val sampleRate = runCatching { inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44100)
        val channels = runCatching { inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2)

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            extractor.setDataSource(inputFile.absolutePath)
            extractor.selectTrack(trackIndex)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            if (outputM4a.exists()) outputM4a.delete()
            muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var outAudioTrack = -1

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            val maxUs = (maxDurationMs + 1000L) * 1000L

            while (!encoderDone) {
                currentCoroutineContext().ensureActive()
                if (control.isCancelled) return null

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        val pts = extractor.sampleTime
                        if (sampleSize < 0 || pts > maxUs) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000L)
                    if (outIdx >= 0) {
                        val decBuf = decoder.getOutputBuffer(outIdx)
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (decBuf != null && decInfo.size > 0) {
                            decBuf.position(decInfo.offset)
                            decBuf.limit(decInfo.offset + decInfo.size)
                            val pcm = ByteArray(decInfo.size)
                            decBuf.get(pcm)
                            var written = 0
                            while (written < pcm.size) {
                                val encInIdx = encoder.dequeueInputBuffer(10_000L)
                                if (encInIdx >= 0) {
                                    val encBuf = encoder.getInputBuffer(encInIdx)!!
                                    encBuf.clear()
                                    val chunk = minOf(encBuf.remaining(), pcm.size - written)
                                    encBuf.put(pcm, written, chunk)
                                    encoder.queueInputBuffer(encInIdx, 0, chunk, decInfo.presentationTimeUs, 0)
                                    written += chunk
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos) {
                            decoderDone = true
                            val encInIdx = encoder.dequeueInputBuffer(10_000L)
                            if (encInIdx >= 0) {
                                encoder.queueInputBuffer(encInIdx, 0, 0, decInfo.presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                        }
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 5_000L)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            outAudioTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(encOutIdx)
                        if (outBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted) {
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(outAudioTrack, outBuf, encInfo)
                        }
                        val isEos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if (isEos) encoderDone = true
                    }
                }
            }
            return if (outputM4a.exists() && outputM4a.length() > 64L) outputM4a else null
        } catch (_: Exception) {
            outputM4a.delete()
            return null
        } finally {
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun muxVideoAndLoopedAudio(
        videoMp4: File,
        audioFile: File,
        outputMp4: File,
        targetDurationUs: Long
    ) {
        val videoExt = MediaExtractor()
        val audioExt = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            videoExt.setDataSource(videoMp4.absolutePath)
            audioExt.setDataSource(audioFile.absolutePath)

            val vTrackSrc = findTrackByPrefix(videoExt, "video/")
            val aTrackSrc = findTrackByPrefix(audioExt, "audio/")
            require(vTrackSrc >= 0) { "Encoded slideshow video track missing" }
            require(aTrackSrc >= 0) { "Prepared AAC audio track missing" }

            videoExt.selectTrack(vTrackSrc)
            audioExt.selectTrack(aTrackSrc)

            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vTrackDst = muxer.addTrack(videoExt.getTrackFormat(vTrackSrc))
            val aTrackDst = muxer.addTrack(audioExt.getTrackFormat(aTrackSrc))
            muxer.start()
            started = true

            val buffer = ByteBuffer.allocateDirect(512 * 1024)
            val info = MediaCodec.BufferInfo()

            // Copy all encoded video samples verbatim
            while (true) {
                buffer.clear()
                val n = videoExt.readSampleData(buffer, 0)
                if (n < 0) break
                info.offset = 0
                info.size = n
                info.presentationTimeUs = videoExt.sampleTime.coerceAtLeast(0L)
                info.flags = mapExtractorFlags(videoExt.sampleFlags)
                muxer.writeSampleData(vTrackDst, buffer, info)
                videoExt.advance()
            }

            // Copy AAC audio samples, looping cleanly if shorter than targetDurationUs and trimming at targetDurationUs
            var loopOffsetUs = 0L
            var lastAudioPtsUs = -1L
            var loops = 0
            while (loopOffsetUs < targetDurationUs && loops < 100) {
                audioExt.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                var passMaxPts = 0L
                var wroteAny = false
                while (true) {
                    buffer.clear()
                    val n = audioExt.readSampleData(buffer, 0)
                    if (n < 0) break
                    val rawPts = audioExt.sampleTime.coerceAtLeast(0L)
                    val outPts = loopOffsetUs + rawPts
                    if (outPts >= targetDurationUs) {
                        loopOffsetUs = targetDurationUs
                        break
                    }
                    if (outPts <= lastAudioPtsUs) {
                        audioExt.advance()
                        continue
                    }
                    info.offset = 0
                    info.size = n
                    info.presentationTimeUs = outPts
                    info.flags = mapExtractorFlags(audioExt.sampleFlags)
                    muxer.writeSampleData(aTrackDst, buffer, info)
                    lastAudioPtsUs = outPts
                    passMaxPts = max(passMaxPts, rawPts)
                    wroteAny = true
                    audioExt.advance()
                }
                if (!wroteAny) break
                loopOffsetUs += passMaxPts + 23_220L // ~1 AAC frame (1024 samples @ 44.1kHz)
                loops++
            }
        } finally {
            if (started) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { videoExt.release() }
            runCatching { audioExt.release() }
        }
    }

    private fun readDisplayDimensions(file: File): PhotoDimension {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val rawW = opts.outWidth.coerceAtLeast(1)
        val rawH = opts.outHeight.coerceAtLeast(1)
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return if (orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        ) {
            PhotoDimension(rawH, rawW)
        } else {
            PhotoDimension(rawW, rawH)
        }
    }

    private fun decodeOrientedBitmapSampled(file: File, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = SlideshowPlanCalculator.computeInSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.preScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.preScale(-1f, 1f) }
            else -> return raw
        }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun probeAudioDurationMs(file: File): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val idx = findTrackByPrefix(extractor, "audio/")
            if (idx < 0) return null
            val fmt = extractor.getTrackFormat(idx)
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).takeIf { it > 0L }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun findTrackByPrefix(extractor: MediaExtractor, prefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }
}
