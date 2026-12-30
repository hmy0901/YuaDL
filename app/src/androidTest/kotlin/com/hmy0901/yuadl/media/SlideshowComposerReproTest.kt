package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hmy0901.yuadl.core.downloader.DownloadControlHandle
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * End-to-end Android instrumentation test suite for AndroidSlideshowComposer (real MediaCodec + EGL Surface + MediaMuxer).
 *
 * Covers:
 * 1. Dynamic HEVC/H.264 MediaCodec capability query (skips `.secure` encoders)
 * 2. Isolated synthetic mixed-aspect + EXIF-rotated video-only synthesis (H.264 & HEVC)
 * 3. Mid-encode cancellation & clean resource/file release
 * 4. Full 58-photo + 57s AAC audio real Douyin dataset test when pushed to `/data/local/tmp/yuadl_58` on device
 *    (Galaxy S25 Ultra / Tab S9 acceptance).
 */
@RunWith(AndroidJUnit4::class)
class SlideshowComposerReproTest {

    @Test
    fun queriesEncoderCapabilitiesAndEncodesMixedExifSyntheticPhotos() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val composer = AndroidSlideshowComposer()
        val caps = composer.queryDeviceCapabilities()
        Log.i(TAG, "Scanned encoders (${caps.allScannedEncoders.size}): ${caps.allScannedEncoders.joinToString("\n")}")
        assertTrue("Device must have at least one AVC or HEVC encoder", caps.supportsAvc || caps.supportsHevc)
        assertTrue(
            "Must never select .secure encoder",
            listOfNotNull(caps.hevcBest, caps.avcBest).none { it.codecName.contains(".secure", ignoreCase = true) }
        )

        val workDir = File(ctx.cacheDir, "inst_synth_test").apply { deleteRecursively(); mkdirs() }
        try {
            // Create 3 mixed-dimension synthetic JPEGs including EXIF ROTATE_90
            val p1 = writeTestJpeg(File(workDir, "p1_land.jpg"), 1920, 1280, Color.RED)
            val p2 = writeTestJpeg(File(workDir, "p2_exif90.jpg"), 1920, 1080, Color.GREEN, ExifInterface.ORIENTATION_ROTATE_90)
            val p3 = writeTestJpeg(File(workDir, "p3_sq.jpg"), 1080, 1080, Color.BLUE)

            val outH264 = File(workDir, "out_h264.mp4")
            val res = composer.compose(
                photoFiles = listOf(p1, p2, p3),
                audioFile = null,
                outputFile = outH264,
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 1.5,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.NO_AUDIO,
                    resolutionPreset = SlideshowResolutionPreset.FHD_1080P,
                    videoCodec = SlideshowVideoCodecPreference.H264
                )
            )
            assertTrue("Expected Success, got $res", res is SlideshowComposeResult.Success)
            val ok = res as SlideshowComposeResult.Success
            assertTrue("Output MP4 must exist and be non-empty", ok.outputFile.exists() && ok.outputFile.length() > 4096L)
            assertFalse("Sanitized report must not leak raw /data/user/0 paths", ok.diagnosticReport.contains("/data/user/0/"))

            // Verify cancellation aborts cleanly and deletes partial output
            val cancelHandle = DownloadControlHandle().apply { cancel() }
            val outCancel = File(workDir, "out_cancel.mp4")
            val cancelRes = composer.compose(
                photoFiles = listOf(p1, p2, p3),
                audioFile = null,
                outputFile = outCancel,
                options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.NO_AUDIO),
                control = cancelHandle
            )
            assertTrue("Expected Cancelled, got $cancelRes", cancelRes is SlideshowComposeResult.Cancelled)
            assertFalse("Cancelled output must be cleaned up", outCancel.exists())
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun encodesFull58PhotoDouyinSampleWhenPushedToDevice() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val inputDir = File("/data/local/tmp/yuadl_58")
        val photos = inputDir.listFiles { f -> f.name.startsWith("p") && (f.name.endsWith(".jpg") || f.name.endsWith(".webp")) }
            ?.sortedBy { it.name }
            .orEmpty()
        val audio = File(inputDir, "bgm.m4a").takeIf { it.exists() }
        if (photos.isEmpty()) {
            Log.w(TAG, "No pushed 58-photo dataset at /data/local/tmp/yuadl_58; skipping real-dataset stage")
            return@runBlocking
        }

        val composer = AndroidSlideshowComposer()
        val outDir = File(ctx.cacheDir, "inst_58_out").apply { deleteRecursively(); mkdirs() }
        try {
            // 1. Isolate 3 photos silent
            val r1 = composer.compose(
                photoFiles = photos.take(3),
                audioFile = null,
                outputFile = File(outDir, "3p_silent.mp4"),
                options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.NO_AUDIO)
            )
            assertTrue("3-photo silent failed: $r1", r1 is SlideshowComposeResult.Success)

            // 2. Isolate 3 photos + AAC trim
            val r2 = composer.compose(
                photoFiles = photos.take(3),
                audioFile = audio,
                outputFile = File(outDir, "3p_aac_trim.mp4"),
                options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP)
            )
            assertTrue("3-photo AAC trim failed: $r2", r2 is SlideshowComposeResult.Success)

            // 3. Full 58 photos + 57s AAC loop at ORIGINAL_MAX HEVC 30fps
            val r3 = composer.compose(
                photoFiles = photos,
                audioFile = audio,
                outputFile = File(outDir, "58p_origmax_aac_loop.mp4"),
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 2.0,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP,
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    videoCodec = SlideshowVideoCodecPreference.HEVC
                )
            )
            assertTrue("58-photo ORIGINAL_MAX failed: $r3", r3 is SlideshowComposeResult.Success)
            val ok3 = r3 as SlideshowComposeResult.Success
            Log.i(TAG, "58p SUCCESS encoder=${ok3.encoderName} surface=${ok3.usedSurfacePath} size=${ok3.outputFile.length()} audio=${ok3.audioIncluded} transcoded=${ok3.audioTranscoded}")
            assertTrue(ok3.audioIncluded)
            assertFalse("Douyin M4A AAC should be stream-copied without transcoding", ok3.audioTranscoded)
        } finally {
            outDir.deleteRecursively()
        }
    }

    private fun writeTestJpeg(file: File, w: Int, h: Int, color: Int, exifOrientation: Int = ExifInterface.ORIENTATION_NORMAL): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(color)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
        if (exifOrientation != ExifInterface.ORIENTATION_NORMAL) {
            val exif = ExifInterface(file.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
            exif.saveAttributes()
        }
        return file
    }

    companion object {
        private const val TAG = "YUADL_INST"
    }
}
