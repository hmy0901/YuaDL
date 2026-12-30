package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowBitrateMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class ImageAndSlideshowTest {

    @Test
    fun parsesPngWebpGifJpegAndRejectsHtmlOrTruncated() {
        val png = buildMinimalPng(1920, 1080)
        val tmpDir = Files.createTempDirectory("yuadl_img_test").toFile()
        try {
            val pngFile = File(tmpDir, "ok.png").apply { writeBytes(png) }
            val parsedPng = ImageHeaderParser.parseImageFile(pngFile)
            assertTrue(parsedPng.isIntegrityValid)
            assertEquals("png", parsedPng.format)
            assertEquals("image/png", parsedPng.mimeType)
            assertEquals(1920, parsedPng.width)
            assertEquals(1080, parsedPng.height)

            val truncPng = File(tmpDir, "trunc.png").apply { writeBytes(png.copyOf(32)) }
            assertFalse(ImageHeaderParser.parseImageFile(truncPng).isIntegrityValid)

            val gif = byteArrayOf(
                'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
                '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
                0x1C, 0x02,
                0xC0.toByte(), 0x03,
                0x00, 0x00, 0x00, 0x3B
            )
            val parsedGif = ImageHeaderParser.parseImageBytes(gif)
            assertTrue(parsedGif.isIntegrityValid)
            assertTrue(parsedGif.isAnimated)
            assertEquals(540, parsedGif.width)
            assertEquals(960, parsedGif.height)

            val webp = ByteArray(32)
            "RIFF".toByteArray().copyInto(webp, 0)
            "WEBP".toByteArray().copyInto(webp, 8)
            "VP8X".toByteArray().copyInto(webp, 12)
            val wMinus1 = 3238 - 1
            val hMinus1 = 2160 - 1
            webp[24] = (wMinus1 and 0xFF).toByte()
            webp[25] = ((wMinus1 shr 8) and 0xFF).toByte()
            webp[26] = ((wMinus1 shr 16) and 0xFF).toByte()
            webp[27] = (hMinus1 and 0xFF).toByte()
            webp[28] = ((hMinus1 shr 8) and 0xFF).toByte()
            webp[29] = ((hMinus1 shr 16) and 0xFF).toByte()
            val parsedWebp = ImageHeaderParser.parseImageBytes(webp)
            assertTrue(parsedWebp.isIntegrityValid)
            assertEquals("webp", parsedWebp.format)
            assertEquals(3238, parsedWebp.width)
            assertEquals(2160, parsedWebp.height)

            val jpeg = buildMinimalJpeg(2158, 1440)
            val jpgFile = File(tmpDir, "ok.jpg").apply { writeBytes(jpeg) }
            val parsedJpg = ImageHeaderParser.parseImageFile(jpgFile)
            assertTrue(parsedJpg.isIntegrityValid)
            assertEquals("jpeg", parsedJpg.format)
            assertEquals(2158, parsedJpg.width)
            assertEquals(1440, parsedJpg.height)

            val htmlFile = File(tmpDir, "err.jpg").apply { writeText("<!DOCTYPE html><html><body>403 Forbidden</body></html>") }
            assertFalse(ImageHeaderParser.parseImageFile(htmlFile).isIntegrityValid)
            assertFalse(ImageHeaderParser.inspectAudioFile(htmlFile).isIntegrityValid)

            val mp3File = File(tmpDir, "bgm.mp3").apply {
                val b = ByteArray(256)
                "ID3".toByteArray().copyInto(b, 0)
                writeBytes(b)
            }
            val parsedMp3 = ImageHeaderParser.inspectAudioFile(mp3File)
            assertTrue(parsedMp3.isIntegrityValid)
            assertEquals(AudioCodec.MP3, parsedMp3.audioCodec)
            assertEquals("mp3", parsedMp3.container)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun slideshowPlannerPreservesOriginalMaxAspectRatioAndMusicPolicies() {
        val mixedDims = listOf(
            PhotoDimension(3238, 2160), // 3:2 landscape
            PhotoDimension(1440, 2160), // 2:3 portrait
            PhotoDimension(1080, 1080), // 1:1 square
            PhotoDimension(2564, 1440)  // 16:9 wide
        )

        // Default ORIGINAL_MAX preserves 3K photo detail (no downscale to 1080p, no meaningless upscale to 4K!)
        val planOrigMax = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(
                secondsPerPhoto = 3.0,
                fps = 30,
                musicPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP,
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                videoCodec = SlideshowVideoCodecPreference.HEVC
            ),
            audioDurationMs = 5_000L
        )
        assertEquals(0, planOrigMax.canvasWidth % 16)
        assertEquals(0, planOrigMax.canvasHeight % 16)
        assertTrue("ORIGINAL_MAX should exceed 1080p on 3238x2160 photos", maxOf(planOrigMax.canvasWidth, planOrigMax.canvasHeight) >= 3000)
        assertTrue("ORIGINAL_MAX should never upscale past largest photo", maxOf(planOrigMax.canvasWidth, planOrigMax.canvasHeight) <= 3248)
        assertEquals(12_000L, planOrigMax.totalDurationMs)
        assertTrue(planOrigMax.includeAudio)
        assertEquals(12_000L, planOrigMax.audioTrimMs)
        assertEquals(3, planOrigMax.audioLoopCount)
        assertEquals(4, planOrigMax.segments.size)
        assertTrue(planOrigMax.estimatedFileSizeBytes > 0L)

        // Every photo fits inside canvas WITHOUT cropping and preserves original aspect ratio
        planOrigMax.segments.forEachIndexed { i, seg ->
            val src = mixedDims[i]
            assertTrue("Rect left >= 0", seg.destRect.left >= 0)
            assertTrue("Rect top >= 0", seg.destRect.top >= 0)
            assertTrue("Rect right <= canvasW", seg.destRect.right <= planOrigMax.canvasWidth)
            assertTrue("Rect bottom <= canvasH", seg.destRect.bottom <= planOrigMax.canvasHeight)
            assertTrue(
                "Aspect ratio preserved for ${src.width}x${src.height} -> ${seg.destRect}",
                SlideshowPlanCalculator.aspectRatioPreserved(src.width, src.height, seg.destRect)
            )
        }

        // Explicit 1080p preset respects 1920x1080 bounds
        val plan1080 = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.FHD_1080P,
                canvasOrientation = SlideshowCanvasOrientation.LANDSCAPE_16_9
            ),
            audioDurationMs = 10_000L
        )
        assertEquals(1920, plan1080.canvasWidth)
        assertEquals(1072, plan1080.canvasHeight) // 1080 aligned down to 16 = 1072 (never exceeds 1080)

        // Explicit 4K preset on small 1080p photos MUST NOT upscale beyond source!
        val smallPhotos = listOf(PhotoDimension(1080, 1920), PhotoDimension(1080, 1440))
        val planNoUpscale = SlideshowPlanCalculator.buildPlan(
            photoDimensions = smallPhotos,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.UHD_4K,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertTrue("4K preset must not upscale 1080x1920 photos", planNoUpscale.canvasWidth <= 1088 && planNoUpscale.canvasHeight <= 1920)
        assertTrue("Must record NO_UPSCALE_APPLIED_TO_ORIGINAL notice", planNoUpscale.adjustments.any { it.code == PlanAdjustmentCode.NO_UPSCALE_APPLIED_TO_ORIGINAL })

        // Match music duration (20s / 4 photos = 5s each)
        val planFitMusic = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.MATCH_MUSIC_DURATION),
            audioDurationMs = 20_000L
        )
        assertEquals(20_000L, planFitMusic.totalDurationMs)
        assertEquals(5.0, planFitMusic.effectiveSecondsPerPhoto, 0.01)

        // Silent
        val planSilent = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.NO_AUDIO),
            audioDurationMs = 57_000L
        )
        assertFalse(planSilent.includeAudio)
        assertEquals(8_000L, planSilent.totalDurationMs)
    }

    @Test
    fun slideshowPlannerReportsHardwareClampingAndCodecFallbackExplicitly() {
        val photos = listOf(PhotoDimension(3840, 2160), PhotoDimension(3240, 2160))
        // Simulate a constrained H.264-only encoder (max 1920x1088, max 30fps, max 20 Mbps)
        val constrainedAvc = EncoderConstraint(
            codecName = "c2.android.avc.encoder",
            mimeType = "video/avc",
            isHardwareAccelerated = false,
            supportsSurfaceInput = true,
            supportsYuv420Flexible = true,
            minWidth = 64,
            maxWidth = 1920,
            minHeight = 64,
            maxHeight = 1088,
            widthAlignment = 16,
            heightAlignment = 16,
            minBitrateBps = 500_000,
            maxBitrateBps = 20_000_000,
            maxSupportedFps = 30.0
        )

        val plan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos,
            options = SlideshowComposeOptions(
                fps = 60,
                resolutionPreset = SlideshowResolutionPreset.UHD_4K,
                canvasOrientation = SlideshowCanvasOrientation.LANDSCAPE_16_9,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                bitrateMode = SlideshowBitrateMode.MANUAL,
                manualBitrateMbps = 80
            ),
            audioDurationMs = 10_000L,
            encoderConstraint = constrainedAvc
        )

        // Zero silent downgrades: every hardware cap produces an explicit adjustment!
        assertEquals(SlideshowVideoCodecPreference.H264, plan.videoCodec)
        assertTrue(plan.canvasWidth <= 1920 && plan.canvasHeight <= 1088)
        assertEquals(30, plan.fps)
        assertEquals(20_000_000, plan.videoBitrateBps)
        val codes = plan.adjustments.map { it.code }.toSet()
        assertTrue(PlanAdjustmentCode.CODEC_FALLBACK_TO_H264 in codes)
        assertTrue(PlanAdjustmentCode.CANVAS_CLAMPED_TO_ENCODER_MAX in codes)
        assertTrue(PlanAdjustmentCode.FPS_CLAMPED_TO_ENCODER in codes)
        assertTrue(PlanAdjustmentCode.BITRATE_CLAMPED_TO_ENCODER in codes)
    }

    @Test
    fun computeInSampleSizeNeverDegradesBelowTargetAndColorspaceMathMatches() {
        // 4805x6407 -> 1080x1440: sample=4 gives 1201x1601 (>= target)
        assertEquals(4, SlideshowPlanCalculator.computeInSampleSize(4805, 6407, 1080, 1440))
        // 3240x2160 -> 3232x2160: sample MUST be 1 (sample=2 would drop to 1620x1080 < target!)
        assertEquals(1, SlideshowPlanCalculator.computeInSampleSize(3240, 2160, 3232, 2160))
        // 3240x2160 -> 1500x1000: sample=2 gives 1620x1080 (>= target)
        assertEquals(2, SlideshowPlanCalculator.computeInSampleSize(3240, 2160, 1500, 1000))

        // BT.601 RGBA -> I420 sanity
        val black = IntArray(4 * 4) { 0xFF000000.toInt() }
        val (by, bu, bv) = SlideshowPlanCalculator.argbToI420(black, 4, 4)
        assertEquals(16, by[0].toInt() and 0xFF)
        assertEquals(128, bu[0].toInt() and 0xFF)
        assertEquals(128, bv[0].toInt() and 0xFF)

        val white = IntArray(4 * 4) { 0xFFFFFFFF.toInt() }
        val (wy, wu, wv) = SlideshowPlanCalculator.argbToI420(white, 4, 4)
        assertEquals(235, wy[0].toInt() and 0xFF)
        assertEquals(128, wu[0].toInt() and 0xFF)
        assertEquals(128, wv[0].toInt() and 0xFF)
    }

    @Test
    fun diagnosticsSanitizerRedactsSecretsTokensCookiesSignedParamsAndPrivatePaths() {
        val raw = """
            Authorization: Bearer secret_token_123456
            Cookie: sessionid=abcdef1234567890; ttwid=xyz
            token=github_pat_11ABCDE1234567890_SECRET
            ghp_1234567890abcdefghij1234567890abcd
            url=https://p3-sign.douyinpic.com/tos-cn-i-0813/abc.jpeg?x-expires=179999&x-signature=MYSECRET&lk3s=138a59ce
            file=/data/user/0/com.hmy0901.yuadl/files/download_staging/synth_abc/p_0001.jpg
            home=/home/mikeyuan/.yuadl-signing/yuadl-release.jks
            stage=ENCODER_CONFIGURE
        """.trimIndent()

        val clean = DiagnosticsSanitizer.sanitize(raw)
        assertFalse(clean.contains("secret_token_123456"))
        assertFalse(clean.contains("sessionid="))
        assertFalse(clean.contains("github_pat_"))
        assertFalse(clean.contains("ghp_"))
        assertFalse(clean.contains("MYSECRET"))
        assertFalse(clean.contains("/data/user/0/"))
        assertFalse(clean.contains("/home/mikeyuan/"))
        assertTrue("Must preserve non-sensitive diagnostic info", clean.contains("stage=ENCODER_CONFIGURE"))
        assertTrue("Must keep host/path of sanitized URL", clean.contains("https://p3-sign.douyinpic.com/tos-cn-i-0813/abc.jpeg"))
    }

    private fun buildMinimalPng(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteBuffer.allocate(25).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(13)
            put("IHDR".toByteArray())
            putInt(width)
            putInt(height)
            put(8); put(2); put(0); put(0); put(0)
            putInt(0)
        }.array()
        out.write(ihdr)
        out.write(byteArrayOf(0, 0, 0, 0, 'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), 0, 0, 0, 0))
        return out.toByteArray()
    }

    private fun buildMinimalJpeg(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08))
        out.write(byteArrayOf(((height shr 8) and 0xFF).toByte(), (height and 0xFF).toByte()))
        out.write(byteArrayOf(((width shr 8) and 0xFF).toByte(), (width and 0xFF).toByte()))
        out.write(byteArrayOf(0x03, 0x01, 0x11, 0x00))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }
}
