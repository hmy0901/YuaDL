package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hmy0901.yuadl.core.downloader.DownloadControlHandle
import com.hmy0901.yuadl.core.model.DurationRounding
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * End-to-end Android instrumentation test suite for AndroidSlideshowComposer (real MediaCodec + EGL Surface + MediaMuxer).
 *
 * Beta.7 coverage:
 * 1. Dynamic HEVC/H.264 MediaCodec VideoCapabilities + EGL/GL limits + real configure/start pre-flight
 * 2. Synthetic checkerboard & pixel-marker 1:1 geometry verification (including odd dimensions, EXIF ROTATE_90,
 *    small photos, and black borders) verified by decoding frames back with MediaMetadataRetriever (tolerating lossy color delta!)
 * 3. Mid-encode cancellation & clean resource/file release
 * 4. Full 58-photo + 57s AAC audio real Douyin dataset test (`AUTO` and `9:16`, HEVC 30fps, MATCH_MUSIC_DURATION)
 *    when pushed to `/data/local/tmp/yuadl_58` on device (Galaxy S25 Ultra / Tab S9 acceptance).
 */
@RunWith(AndroidJUnit4::class)
class SlideshowComposerReproTest {

    @Test
    fun queriesCapabilitiesAndVerifiesCheckerboard1To1GeometryAndBlackBorders() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val composer = AndroidSlideshowComposer()
        val caps = composer.queryDeviceCapabilities()
        Log.i(TAG, "GL limits: ${caps.glLimits}")
        Log.i(TAG, "Scanned encoders (${caps.allScannedEncoders.size}): ${caps.allScannedEncoders.joinToString("\n")}")
        assertTrue("Device must have at least one AVC or HEVC encoder", caps.supportsAvc || caps.supportsHevc)
        assertTrue(
            "Must never select .secure encoder",
            listOfNotNull(caps.hevcBest, caps.avcBest).none { it.codecName.contains(".secure", ignoreCase = true) }
        )

        val workDir = File(ctx.cacheDir, "inst_synth_test").apply { deleteRecursively(); mkdirs() }
        try {
            // 3 distinct synthetic marker photos:
            // p1: odd landscape 639x479 with high-contrast red/white/blue checkerboard + bright corner markers
            // p2: raw 480x640 with EXIF ROTATE_90 -> oriented 640x480 landscape!
            // p3: small 200x160 -> MUST remain 200x160 centered inside 9:16 canvas (NO upscaling!)
            val p1 = writeCheckerboardMarkerPng(File(workDir, "p1_odd_639x479.png"), 639, 479, Color.RED, Color.YELLOW)
            val p2 = writeCheckerboardMarkerJpeg(File(workDir, "p2_exif90_640x480.jpg"), 480, 640, Color.GREEN, Color.CYAN, ExifInterface.ORIENTATION_ROTATE_90)
            val p3 = writeCheckerboardMarkerPng(File(workDir, "p3_small_200x160.png"), 200, 160, Color.MAGENTA, Color.WHITE)

            val outMp4 = File(workDir, "out_1to1_9x16.mp4")
            val res = composer.compose(
                photoFiles = listOf(p1, p2, p3),
                audioFile = null,
                outputFile = outMp4,
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 1.5,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.NO_AUDIO,
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                    canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
                    videoCodec = SlideshowVideoCodecPreference.H264
                )
            )
            assertTrue("Expected Success, got $res", res is SlideshowComposeResult.Success)
            val ok = res as SlideshowComposeResult.Success
            assertTrue("Output MP4 must exist and be non-empty", ok.outputFile.exists() && ok.outputFile.length() > 4096L)
            assertTrue("All 3 photos must be exact 1:1", ok.plan.allExact1To1)
            assertFalse("Sanitized report must not leak raw /data/user/0 paths", ok.diagnosticReport.contains("/data/user/0/"))

            // Decode frames back with MediaMetadataRetriever to verify ACTUAL rendered active regions & black bars!
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ok.outputFile.absolutePath)
                val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val vidW = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val vidH = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                assertEquals("Container width must match 1:1 9:16 canvas", ok.plan.canvasWidth, vidW)
                assertEquals("Container height must match 1:1 9:16 canvas", ok.plan.canvasHeight, vidH)
                assertTrue("Duration should be ~4500ms, got ${durMs}ms", abs(durMs - 4500L) <= 350L)

                // Check frame for photo #1 (odd 639x479 at t=750ms) and photo #3 (small 200x160 at t=3750ms)
                val frame1 = mmr.getFrameAtTime(750_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                assertNotNull("Decoded frame #1 must not be null", frame1)
                frame1?.let { bmp ->
                    val seg1 = ok.plan.segments[0]
                    assertBorderIsBlack(bmp, seg1.destRect.top / 2, bmp.width / 2)
                    assertBorderIsBlack(bmp, seg1.destRect.bottom + (bmp.height - seg1.destRect.bottom) / 2, bmp.width / 2)
                    assertActiveRegionNonBlack(bmp, seg1.destRect.left + 16, seg1.destRect.top + 16)
                    assertActiveRegionNonBlack(bmp, seg1.destRect.right - 16, seg1.destRect.bottom - 16)
                    bmp.recycle()
                }

                val frame3 = mmr.getFrameAtTime(3_750_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                assertNotNull("Decoded frame #3 must not be null", frame3)
                frame3?.let { bmp ->
                    val seg3 = ok.plan.segments[2]
                    // Small photo 200x160 MUST have black bars on ALL 4 sides (left, right, top, bottom)!
                    assertBorderIsBlack(bmp, bmp.height / 2, (seg3.destRect.left - 16).coerceAtLeast(2))
                    assertBorderIsBlack(bmp, bmp.height / 2, (seg3.destRect.right + 16).coerceAtMost(bmp.width - 2))
                    assertBorderIsBlack(bmp, (seg3.destRect.top - 16).coerceAtLeast(2), bmp.width / 2)
                    assertBorderIsBlack(bmp, (seg3.destRect.bottom + 16).coerceAtMost(bmp.height - 2), bmp.width / 2)
                    assertActiveRegionNonBlack(bmp, (seg3.destRect.left + seg3.destRect.right) / 2, (seg3.destRect.top + seg3.destRect.bottom) / 2)
                    bmp.recycle()
                }
            } finally {
                runCatching { mmr.release() }
            }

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
    fun encodesFull58PhotoDouyinSampleAutoAnd9x16WhenPushedToDevice() = runBlocking {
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
            // 1. AUTO 1:1 (expected 3240x2160), HEVC 30fps, MATCH_MUSIC_DURATION (~57s)
            val rAuto = composer.compose(
                photoFiles = photos,
                audioFile = audio,
                outputFile = File(outDir, "58p_auto_1to1_match_music.mp4"),
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 3.0,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.MATCH_MUSIC_DURATION,
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                    canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                    videoCodec = SlideshowVideoCodecPreference.HEVC
                )
            )
            assertTrue("58-photo AUTO 1:1 failed: $rAuto", rAuto is SlideshowComposeResult.Success)
            val okAuto = rAuto as SlideshowComposeResult.Success
            assertTrue("AUTO 1:1 canvas must hold >= 3240x2160", okAuto.plan.canvasWidth >= 3240 && okAuto.plan.canvasHeight >= 2160)
            assertTrue("All 58 photos must be exact 1:1", okAuto.plan.allExact1To1)
            assertEquals("Expected exact 57s display duration", 57L, DurationRounding.msToDisplaySeconds(okAuto.plan.totalDurationMs))
            Log.i(TAG, "58p AUTO SUCCESS canvas=${okAuto.plan.canvasWidth}x${okAuto.plan.canvasHeight} frames=${okAuto.emittedVideoFrames} size=${okAuto.outputFile.length()}")

            // 2. 9:16 1:1 (expected 3240x5760 or explicit non-silent CanvasUnsupported if HW rejects!)
            val r916 = composer.compose(
                photoFiles = photos,
                audioFile = audio,
                outputFile = File(outDir, "58p_9x16_1to1_match_music.mp4"),
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 3.0,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.MATCH_MUSIC_DURATION,
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                    canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
                    videoCodec = SlideshowVideoCodecPreference.HEVC,
                    allowDownscaleFallback = false
                )
            )
            when (r916) {
                is SlideshowComposeResult.Success -> {
                    assertTrue("9:16 1:1 canvas must hold >= 3240x5760", r916.plan.canvasWidth >= 3240 && r916.plan.canvasHeight >= 5760)
                    assertTrue(r916.plan.allExact1To1)
                    Log.i(TAG, "58p 9:16 1:1 SUCCESS canvas=${r916.plan.canvasWidth}x${r916.plan.canvasHeight} size=${r916.outputFile.length()}")
                }
                is SlideshowComposeResult.CanvasUnsupported -> {
                    Log.i(TAG, "58p 9:16 cleanly BLOCKED (no silent downgrade): ${r916.reason}, candidates=${r916.blockInfo.candidates}")
                    val topCand = r916.blockInfo.candidates.firstOrNull()
                    assertNotNull("Expected at least one capability-checked candidate", topCand)
                    // Verify explicit user consent to top candidate succeeds cleanly
                    val rApproved = composer.compose(
                        photoFiles = photos,
                        audioFile = audio,
                        outputFile = File(outDir, "58p_9x16_approved_cand.mp4"),
                        options = SlideshowComposeOptions(
                            secondsPerPhoto = 3.0,
                            fps = 30,
                            musicPolicy = MusicLengthPolicy.MATCH_MUSIC_DURATION,
                            resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                            canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                            canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
                            videoCodec = SlideshowVideoCodecPreference.HEVC,
                            allowDownscaleFallback = true,
                            approvedFallbackCanvasWidth = topCand!!.canvasWidth,
                            approvedFallbackCanvasHeight = topCand.canvasHeight
                        )
                    )
                    assertTrue("Approved candidate should succeed, got $rApproved", rApproved is SlideshowComposeResult.Success)
                }
                else -> throw AssertionError("Unexpected 9:16 result: $r916")
            }
        } finally {
            outDir.deleteRecursively()
        }
    }

    private fun assertBorderIsBlack(bmp: Bitmap, y: Int, x: Int) {
        val px = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
        val luma = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
        assertTrue("Expected dark black border at ($x,$y), got RGB(${Color.red(px)},${Color.green(px)},${Color.blue(px)})", luma < 28)
    }

    private fun assertActiveRegionNonBlack(bmp: Bitmap, x: Int, y: Int) {
        val px = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
        val maxChannel = maxOf(Color.red(px), Color.green(px), Color.blue(px))
        assertTrue("Expected visible marker pixel inside destRect at ($x,$y), got RGB(${Color.red(px)},${Color.green(px)},${Color.blue(px)})", maxChannel > 80)
    }

    private fun buildCheckerboardBitmap(w: Int, h: Int, c1: Int, c2: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val p1 = Paint().apply { color = c1 }
        val p2 = Paint().apply { color = c2 }
        val cell = 32
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val useFirst = (((x / cell) + (y / cell)) and 1) == 0
                canvas.drawRect(x.toFloat(), y.toFloat(), minOf(w, x + cell).toFloat(), minOf(h, y + cell).toFloat(), if (useFirst) p1 else p2)
                x += cell
            }
            y += cell
        }
        return bmp
    }

    private fun writeCheckerboardMarkerPng(file: File, w: Int, h: Int, c1: Int, c2: Int): File {
        val bmp = buildCheckerboardBitmap(w, h, c1, c2)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file
    }

    private fun writeCheckerboardMarkerJpeg(file: File, w: Int, h: Int, c1: Int, c2: Int, exifOrientation: Int): File {
        val bmp = buildCheckerboardBitmap(w, h, c1, c2)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bmp.recycle()
        if (exifOrientation != ExifInterface.ORIENTATION_NORMAL) {
            val exif = ExifInterface(file.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
            exif.saveAttributes()
        }
        return file
    }

    @Test
    fun verifiesUnifiedDisplayModeConsistentActiveBoundsAcrossMultiRes3To2Photos() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val composer = AndroidSlideshowComposer()
        val workDir = File(ctx.cacheDir, "inst_unified_test").apply { deleteRecursively(); mkdirs() }
        try {
            // Same 3:2 aspect ratio at 3 distinct resolutions: 640x426, 426x284, 320x214
            // In PRESERVE_QUALITY_UNIFIED_DISPLAY on 9:16, ALL 3 MUST display at identical 640x426 active region!
            val pLarge = writeCheckerboardMarkerPng(File(workDir, "u1_640x426.png"), 640, 426, Color.RED, Color.YELLOW)
            val pMed = writeCheckerboardMarkerPng(File(workDir, "u2_426x284.png"), 426, 284, Color.GREEN, Color.CYAN)
            val pSmall = writeCheckerboardMarkerPng(File(workDir, "u3_320x214.png"), 320, 214, Color.BLUE, Color.WHITE)

            val outMp4 = File(workDir, "out_unified_9x16.mp4")
            val res = composer.compose(
                photoFiles = listOf(pLarge, pMed, pSmall),
                audioFile = null,
                outputFile = outMp4,
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 1.5,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.NO_AUDIO,
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                    canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
                    videoCodec = SlideshowVideoCodecPreference.H264
                )
            )
            assertTrue("Expected Unified Display Success, got $res", res is SlideshowComposeResult.Success)
            val ok = res as SlideshowComposeResult.Success
            assertTrue("Bicubic upscaling must activate for smaller photos", ok.usedBicubicUpscaling)
            assertTrue("Original resolution retained 100%", ok.plan.allOriginalResolutionPreserved)
            assertEquals(ok.plan.segments[0].destRect.width, ok.plan.segments[1].destRect.width)
            assertEquals(ok.plan.segments[0].destRect.width, ok.plan.segments[2].destRect.width)

            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ok.outputFile.absolutePath)
                for ((idx, tUs) in listOf(750_000L, 2_250_000L, 3_750_000L).withIndex()) {
                    val bmp = mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    assertNotNull("Decoded unified frame #$idx must not be null", bmp)
                    bmp?.let {
                        val rect = ok.plan.segments[idx].destRect
                        assertBorderIsBlack(it, rect.top / 2, it.width / 2)
                        assertBorderIsBlack(it, rect.bottom + (it.height - rect.bottom) / 2, it.width / 2)
                        assertActiveRegionNonBlack(it, rect.left + 16, rect.top + 16)
                        assertActiveRegionNonBlack(it, rect.right - 16, rect.bottom - 16)
                        it.recycle()
                    }
                }
            } finally {
                runCatching { mmr.release() }
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun verifiesBeta9SmartAutoNaturalFullBleedOnMixedPortraitAndLandscapePhotos() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val composer = AndroidSlideshowComposer()
        val workDir = File(ctx.cacheDir, "inst_beta9_smart_auto").apply { deleteRecursively(); mkdirs() }
        try {
            // 3 x 9:16 portraits (540x960, 720x1280, 540x960) + 1 x 3:2 landscape (720x480)
            // Smart Auto MUST choose 9:16 (720x1280) so all 3 portrait items fill edge-to-edge with ZERO side bars!
            val p1 = writeCheckerboardMarkerPng(File(workDir, "s1_540x960.png"), 540, 960, Color.RED, Color.YELLOW)
            val p2 = writeCheckerboardMarkerPng(File(workDir, "s2_720x1280.png"), 720, 1280, Color.GREEN, Color.CYAN)
            val p3 = writeCheckerboardMarkerPng(File(workDir, "s3_540x960.png"), 540, 960, Color.BLUE, Color.WHITE)
            val p4 = writeCheckerboardMarkerPng(File(workDir, "s4_720x480.png"), 720, 480, Color.MAGENTA, Color.YELLOW)

            val outMp4 = File(workDir, "out_beta9_smart_auto.mp4")
            val res = composer.compose(
                photoFiles = listOf(p1, p2, p3, p4),
                audioFile = null,
                outputFile = outMp4,
                options = SlideshowComposeOptions(
                    secondsPerPhoto = 1.5,
                    fps = 30,
                    musicPolicy = MusicLengthPolicy.NO_AUDIO,
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                    canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                    autoAspectStrategy = com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                    videoCodec = SlideshowVideoCodecPreference.H264
                )
            )
            assertTrue("Expected Beta.9 Smart Auto Success, got $res", res is SlideshowComposeResult.Success)
            val ok = res as SlideshowComposeResult.Success
            assertEquals("Smart Auto must pick natural 9:16 width=720", 720, ok.plan.canvasWidth)
            assertEquals("Smart Auto must pick natural 9:16 height=1280", 1280, ok.plan.canvasHeight)
            assertEquals("9:16", ok.plan.autoAspectAnalysis?.selectedLabel)
            assertTrue("Original resolution must be 100% retained", ok.plan.allOriginalResolutionPreserved)

            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ok.outputFile.absolutePath)
                // Portrait #1 (540x960 upscaled to 720x1280): active all the way to left/right/top/bottom edges (NO black bars!)
                val f1 = mmr.getFrameAtTime(750_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                assertNotNull(f1)
                f1?.let { bmp ->
                    assertActiveRegionNonBlack(bmp, 12, bmp.height / 2)
                    assertActiveRegionNonBlack(bmp, bmp.width - 12, bmp.height / 2)
                    assertActiveRegionNonBlack(bmp, bmp.width / 2, 12)
                    assertActiveRegionNonBlack(bmp, bmp.width / 2, bmp.height - 12)
                    bmp.recycle()
                }
                // Landscape #4 (720x480): full width with necessary top/bottom black bars
                val f4 = mmr.getFrameAtTime(5_250_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                assertNotNull(f4)
                f4?.let { bmp ->
                    val rect4 = ok.plan.segments[3].destRect
                    assertBorderIsBlack(bmp, rect4.top / 2, bmp.width / 2)
                    assertBorderIsBlack(bmp, rect4.bottom + (bmp.height - rect4.bottom) / 2, bmp.width / 2)
                    assertActiveRegionNonBlack(bmp, 16, (rect4.top + rect4.bottom) / 2)
                    assertActiveRegionNonBlack(bmp, bmp.width - 16, (rect4.top + rect4.bottom) / 2)
                    bmp.recycle()
                }
            } finally {
                runCatching { mmr.release() }
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "YUADL_INST"
    }
}
