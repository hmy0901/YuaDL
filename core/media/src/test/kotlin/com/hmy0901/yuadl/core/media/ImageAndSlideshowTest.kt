package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import com.hmy0901.yuadl.core.model.DurationRounding
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowBitrateMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.floor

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
    fun preserveOriginalPixelsExactCanvasExtensionMathAndAlignment() {
        // 1. 3240x2160 -> 9:16 = 3240x5760 (no extra alignment beyond even YUV420)
        val plan3240 = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(3240, 2160)),
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertFalse(plan3240.isBlockedByHardware)
        assertEquals(3240, plan3240.canvasWidth)
        assertEquals(5760, plan3240.canvasHeight)
        assertEquals(9L * 5760L, 16L * 3240L)
        assertTrue(plan3240.allExact1To1)
        assertEquals(DestRect(0, 1800, 3240, 3960), plan3240.segments.first().destRect)
        assertEquals(1.0, plan3240.minPixelRetentionRatio, 1e-6)

        // 2. 1920x1080 -> 9:16 = 1926x3424 (even and exact 9:16 ratio!)
        val plan1920 = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(1920, 1080)),
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertEquals(1926, plan1920.canvasWidth)
        assertEquals(3424, plan1920.canvasHeight)
        assertEquals(0, plan1920.canvasWidth % 2)
        assertEquals(0, plan1920.canvasHeight % 2)
        assertEquals(1926L * 16L, 3424L * 9L)
        assertEquals(DestRect(3, 1172, 1923, 2252), plan1920.segments.first().destRect)
        assertTrue(plan1920.allExact1To1)

        // 3. Stricter 16x16 hardware alignment adjusts upward to preserve 1:1 AND exact 9:16:
        //    kStep = lcm(16/gcd(9,16), 16/gcd(16,16)) = 16; ceil(360/16)*16 = 368 -> 3312x5888
        val align16Encoder = EncoderConstraint(
            codecName = "c2.test.hevc",
            mimeType = "video/hevc",
            isHardwareAccelerated = true,
            supportsSurfaceInput = true,
            supportsYuv420Flexible = true,
            maxWidth = 8192,
            maxHeight = 8192,
            widthAlignment = 16,
            heightAlignment = 16
        )
        val planAlign16 = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(3240, 2160)),
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null,
            encoderConstraint = align16Encoder
        )
        assertEquals(3312, planAlign16.canvasWidth)
        assertEquals(5888, planAlign16.canvasHeight)
        assertEquals(0, planAlign16.canvasWidth % 16)
        assertEquals(0, planAlign16.canvasHeight % 16)
        assertEquals(3312L * 16L, 5888L * 9L)
        assertTrue(planAlign16.allExact1To1)
        assertEquals(3240, planAlign16.segments.first().destRect.width)
        assertEquals(2160, planAlign16.segments.first().destRect.height)
    }

    @Test
    fun mixedOrientationsExifRotationOddDimensionsAndSmallPhotosStayExact1To1() {
        val mixed = listOf(
            PhotoDimension(3240, 2160), // 3:2 landscape
            PhotoDimension(3238, 2160), // 3:2 slight odd-delta
            PhotoDimension.fromRawWithExif(2560, 1440, PhotoDimension.EXIF_ORIENTATION_ROTATE_90), // becomes 1440x2560 portrait!
            PhotoDimension(1919, 1079), // odd width AND odd height!
            PhotoDimension(320, 240)    // small photo -> MUST NOT upscale!
        )

        // AUTO aspect in PRESERVE_ORIGINAL_PIXELS uses minimum enclosing aligned canvas (Wmax=3240, Hmax=2560)
        val planAuto = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixed,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS
            ),
            audioDurationMs = null
        )
        assertEquals(3240, planAuto.canvasWidth)
        assertEquals(2560, planAuto.canvasHeight)
        assertTrue(planAuto.allExact1To1)
        assertFalse(planAuto.anyScaledDown)
        assertFalse(planAuto.anyScaledUp)
        assertFalse(planAuto.anyCropped)
        planAuto.segments.forEachIndexed { idx, seg ->
            assertEquals("Photo #$idx width must remain exact 1:1", mixed[idx].width, seg.destRect.width)
            assertEquals("Photo #$idx height must remain exact 1:1", mixed[idx].height, seg.destRect.height)
            assertEquals(1.0, seg.pixelRetentionRatio, 1e-6)
        }
        // Small photo stays 320x240 centered on 3240x2560
        assertEquals(DestRect(1460, 1160, 1780, 1400), planAuto.segments[4].destRect)
        // Odd photo 1919x1079 stays exact 1919x1079 centered
        assertEquals(DestRect(660, 740, 2579, 1819), planAuto.segments[3].destRect)

        // 9:16 on same mixed set: Wmax=3240, Hmax=2560 -> k = max(3240/9=360, ceil(2560/16)=160) = 360 -> 3240x5760
        val plan916 = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixed,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertEquals(3240, plan916.canvasWidth)
        assertEquals(5760, plan916.canvasHeight)
        assertTrue(plan916.allExact1To1)
        // EXIF-rotated 1440x2560 photo stays 1440x2560 centered inside 3240x5760
        assertEquals(DestRect(900, 1600, 2340, 4160), plan916.segments[2].destRect)
    }

    @Test
    fun extremeDimensionsAndOverflowAreHandledSafelyWithoutWraparound() {
        // Real Weibo ultra-tall screenshot (1909x16378) -> 1:1 auto = 1910x16378, 9:16 = 9216x16384
        val weiboTall = listOf(PhotoDimension(1909, 16378))
        val tall916 = SlideshowPlanCalculator.computeOriginalPreserveCanvasSize(
            photoDimensions = weiboTall,
            orientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
            alignW = 2L,
            alignH = 2L
        )
        assertFalse(tall916.overflowed)
        assertEquals(9216L, tall916.width) // ceil(16378/16)=1024 -> 9*1024=9216, 16*1024=16384
        assertEquals(16384L, tall916.height)

        // Overflow guard with Long math
        val overflowed = SlideshowPlanCalculator.computeRatioCanvasLong(
            wMax = Long.MAX_VALUE / 4L,
            hMax = 1080L,
            rawA = 9L,
            rawB = 16L,
            alignW = 16L,
            alignH = 16L
        )
        assertTrue("Extreme dimensions must be flagged as overflowed instead of wrapping", overflowed.overflowed)

        val extremePlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)),
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertTrue(extremePlan.isBlockedByHardware)
        assertEquals(SizeUnsupportedReason.DIMENSION_OVERFLOW, extremePlan.blockInfo?.reason)
    }

    @Test
    fun hardwareUnsupportedBlocksWithoutSilentDowngradeAndRespectsExplicitConsent() {
        val photos = listOf(
            PhotoDimension(3240, 2160),
            PhotoDimension(3238, 2160),
            PhotoDimension(1598, 1002)
        )
        // Simulate an encoder supporting up to 4096x4096 (so 3240x2160 AUTO works, 3240x5760 9:16 is rejected!)
        val cap4kEncoder = EncoderConstraint(
            codecName = "c2.qti.hevc.encoder.4k",
            mimeType = "video/hevc",
            isHardwareAccelerated = true,
            supportsSurfaceInput = true,
            supportsYuv420Flexible = true,
            minWidth = 64,
            maxWidth = 4096,
            minHeight = 64,
            maxHeight = 4096,
            widthAlignment = 2,
            heightAlignment = 2,
            maxSupportedFps = 60.0
        )

        // Step 1: Without explicit consent -> MUST BLOCK, NEVER silently downgrade!
        val blockedPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
                allowDownscaleFallback = false
            ),
            audioDurationMs = 57_000L,
            encoderConstraint = cap4kEncoder
        )
        assertTrue("3240x5760 must be blocked when encoder maxHeight=4096", blockedPlan.isBlockedByHardware)
        val block = blockedPlan.blockInfo
        assertNotNull(block)
        assertEquals(SizeUnsupportedReason.EXCEEDS_HEIGHT_RANGE, block!!.reason)
        assertEquals(3240L, block.requestedCanvasWidth)
        assertEquals(5760L, block.requestedCanvasHeight)
        // Suggests AUTO aspect (3240x2160) to keep 100% 1:1!
        assertEquals(3240 to 2160, block.autoAspectCanvasIfSupported)
        // Every fallback candidate MUST pass capability check and report accurate scale & retention
        assertTrue("Should provide capability-verified candidates", block.candidates.isNotEmpty())
        val checker = SlideshowPlanCalculator.defaultConstraintChecker(cap4kEncoder)
        block.candidates.forEach { cand ->
            assertTrue("Candidate ${cand.canvasWidth}x${cand.canvasHeight} must pass checker", checker.check(cand.canvasWidth, cand.canvasHeight, 30).supported)
            assertEquals("Candidate must preserve 9:16 ratio", cand.canvasWidth.toLong() * 16L, cand.canvasHeight.toLong() * 9L)
            assertTrue(cand.minEffectiveScale in 0.1..0.99)
            assertTrue(cand.minPixelRetentionRatio in 0.01..0.99)
        }
        // Highest 9:16 candidate <= 4096 height is 2304x4096 (k=256)
        val topCand = block.candidates.first()
        assertEquals(2304, topCand.canvasWidth)
        assertEquals(4096, topCand.canvasHeight)
        assertEquals(2304.0 / 3240.0, topCand.minEffectiveScale, 0.005)
        assertEquals((2304.0 / 3240.0) * (2304.0 / 3240.0), topCand.minPixelRetentionRatio, 0.01)

        // Step 2: With explicit user approval of topCand -> succeeds, downscales 3240x2160, keeps 1598x1002 at 1:1!
        val approvedPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16,
                allowDownscaleFallback = true,
                approvedFallbackCanvasWidth = topCand.canvasWidth,
                approvedFallbackCanvasHeight = topCand.canvasHeight
            ),
            audioDurationMs = 57_000L,
            encoderConstraint = cap4kEncoder
        )
        assertFalse(approvedPlan.isBlockedByHardware)
        assertTrue(approvedPlan.usedApprovedDownscaleFallback)
        assertEquals(2304, approvedPlan.canvasWidth)
        assertEquals(4096, approvedPlan.canvasHeight)
        assertEquals(2304, approvedPlan.segments[0].destRect.width)
        assertEquals(1536, approvedPlan.segments[0].destRect.height)
        // Small photo 1598x1002 fits inside 2304x4096 so it stays 1:1 without upscaling!
        assertTrue(approvedPlan.segments[2].isExact1To1)
        assertEquals(1598, approvedPlan.segments[2].destRect.width)
        assertEquals(1002, approvedPlan.segments[2].destRect.height)
        assertTrue(approvedPlan.adjustments.any { it.code == PlanAdjustmentCode.USER_APPROVED_DOWNSCALE_FALLBACK })
    }

    @Test
    fun fixedPresetsInteractionFitAndFillCropAndHardwareClamping() {
        val mixedDims = listOf(
            PhotoDimension(3240, 2160),
            PhotoDimension(1440, 2160),
            PhotoDimension(1080, 1080)
        )

        // Fixed 1080p + PRESERVE_ORIGINAL_PIXELS MUST normalize to FIT_CANVAS with explicit notice (never mutually contradictory!)
        val conflictPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.FHD_1080P,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.LANDSCAPE_16_9
            ),
            audioDurationMs = 10_000L
        )
        assertEquals(SlideshowCanvasFitMode.FIT_CANVAS, conflictPlan.effectiveFitMode)
        assertEquals(1920, conflictPlan.canvasWidth)
        assertEquals(1080, conflictPlan.canvasHeight)
        assertTrue(conflictPlan.adjustments.any { it.code == PlanAdjustmentCode.FIXED_PRESET_DISABLES_ORIGINAL_1TO1 })
        assertFalse(conflictPlan.anyCropped)

        // Explicit FILL_CANVAS_CROP on 1080p 9:16 fills entire 1080x1920 and center-crops 3240x2160
        val fillCropPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(3240, 2160)),
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.FHD_1080P,
                canvasFitMode = SlideshowCanvasFitMode.FILL_CANVAS_CROP,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertEquals(1080, fillCropPlan.canvasWidth)
        assertEquals(1920, fillCropPlan.canvasHeight)
        val seg = fillCropPlan.segments.first()
        assertTrue(seg.isCropped)
        assertEquals(DestRect(0, 0, 1080, 1920), seg.destRect)
        assertEquals(1215, seg.srcRect.width)
        assertEquals(2160, seg.srcRect.height)
        assertTrue(seg.pixelRetentionRatio < 0.35)

        // Explicit 4K preset on small 1080p photos MUST NOT upscale beyond source
        val smallPhotos = listOf(PhotoDimension(1080, 1920), PhotoDimension(1080, 1440))
        val planNoUpscale = SlideshowPlanCalculator.buildPlan(
            photoDimensions = smallPhotos,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.UHD_4K,
                canvasFitMode = SlideshowCanvasFitMode.FIT_CANVAS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertTrue(planNoUpscale.canvasWidth <= 1080 && planNoUpscale.canvasHeight <= 1920)
        assertTrue(planNoUpscale.adjustments.any { it.code == PlanAdjustmentCode.NO_UPSCALE_APPLIED_TO_ORIGINAL })

        // Constrained H.264-only encoder clamps fixed 4K preset with explicit adjustment notices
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
        val clampedPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(3840, 2160), PhotoDimension(3240, 2160)),
            options = SlideshowComposeOptions(
                fps = 60,
                resolutionPreset = SlideshowResolutionPreset.UHD_4K,
                canvasFitMode = SlideshowCanvasFitMode.FIT_CANVAS,
                canvasOrientation = SlideshowCanvasOrientation.LANDSCAPE_16_9,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                bitrateMode = SlideshowBitrateMode.MANUAL,
                manualBitrateMbps = 80
            ),
            audioDurationMs = 10_000L,
            encoderConstraint = constrainedAvc
        )
        assertEquals(SlideshowVideoCodecPreference.H264, clampedPlan.videoCodec)
        assertTrue(clampedPlan.canvasWidth <= 1920 && clampedPlan.canvasHeight <= 1088)
        assertEquals(30, clampedPlan.fps)
        assertEquals(20_000_000, clampedPlan.videoBitrateBps)
        val codes = clampedPlan.adjustments.map { it.code }.toSet()
        assertTrue(PlanAdjustmentCode.CODEC_FALLBACK_TO_H264 in codes)
        assertTrue(PlanAdjustmentCode.CANVAS_CLAMPED_TO_ENCODER_MAX in codes)
        assertTrue(PlanAdjustmentCode.FPS_CLAMPED_TO_ENCODER in codes)
        assertTrue(PlanAdjustmentCode.BITRATE_CLAMPED_TO_ENCODER in codes)
    }

    @Test
    fun frameExactDurationSchedulingFixes58Photo57SecondMusicAndAllMusicPolicies() {
        // Real 58-photo Douyin scenario: 57.000s BGM + MATCH_MUSIC_DURATION @ 30fps
        val photos58 = List(58) { i -> if (i < 5) PhotoDimension(3240, 2160) else PhotoDimension(2160, 1440) }
        val planMusic = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos58,
            options = SlideshowComposeOptions(
                secondsPerPhoto = 3.0, // ignored when MATCH_MUSIC_DURATION!
                fps = 30,
                musicPolicy = MusicLengthPolicy.MATCH_MUSIC_DURATION
            ),
            audioDurationMs = 57_000L
        )
        assertEquals(58, planMusic.segments.size)
        assertEquals(1710L, planMusic.totalVideoFrames)
        assertEquals(57_000L, planMusic.totalDurationMs)
        assertEquals(57L, DurationRounding.msToDisplaySeconds(planMusic.totalDurationMs))
        assertEquals(1710, planMusic.segments.sumOf { it.frameCount })
        assertTrue("Every one of 58 photos must appear with >= 29 frames", planMusic.segments.all { it.frameCount in 29..30 })
        // Verify exact index order & contiguous frames with zero gaps
        var expectedStart = 0L
        planMusic.segments.forEachIndexed { idx, seg ->
            assertEquals(idx, seg.photoIndex)
            assertEquals(expectedStart, seg.startFrame)
            expectedStart += seg.frameCount
        }
        assertEquals(1710L, expectedStart)
        // Rational PTS has zero cumulative truncation drift
        assertEquals(0L, SlideshowPlanCalculator.framePtsUs(0L, 30))
        assertEquals(100_000L, SlideshowPlanCalculator.framePtsUs(3L, 30))
        assertEquals(56_966_666L, SlideshowPlanCalculator.framePtsUs(1709L, 30))
        assertEquals(57_000_000L, SlideshowPlanCalculator.framePtsUs(1710L, 30))
        assertEquals(1, planMusic.audioLoopCount)
        assertEquals(57_000L, planMusic.audioTrimMs)

        // MATCH_PHOTOS_TRIM_OR_LOOP — loop case (58 photos x 3s = 174s with 57s music -> 4 loops)
        val planLoop = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos58,
            options = SlideshowComposeOptions(secondsPerPhoto = 3.0, fps = 30, musicPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP),
            audioDurationMs = 57_000L
        )
        assertEquals(174_000L, planLoop.totalDurationMs)
        assertEquals(5220L, planLoop.totalVideoFrames)
        assertEquals(4, planLoop.audioLoopCount)
        assertEquals(174_000L, planLoop.audioTrimMs)

        // MATCH_PHOTOS_TRIM_OR_LOOP — trim case (3 photos x 2s = 6s with 57s music -> 1 pass trimmed to 6s)
        val planTrim = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos58.take(3),
            options = SlideshowComposeOptions(secondsPerPhoto = 2.0, fps = 30, musicPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP),
            audioDurationMs = 57_000L
        )
        assertEquals(6_000L, planTrim.totalDurationMs)
        assertEquals(180L, planTrim.totalVideoFrames)
        assertEquals(1, planTrim.audioLoopCount)
        assertEquals(6_000L, planTrim.audioTrimMs)

        // NO_AUDIO — silent
        val planSilent = SlideshowPlanCalculator.buildPlan(
            photoDimensions = photos58.take(4),
            options = SlideshowComposeOptions(secondsPerPhoto = 2.0, fps = 24, musicPolicy = MusicLengthPolicy.NO_AUDIO),
            audioDurationMs = 57_000L
        )
        assertFalse(planSilent.includeAudio)
        assertEquals(0, planSilent.audioLoopCount)
        assertEquals(8_000L, planSilent.totalDurationMs)
        assertEquals(192L, planSilent.totalVideoFrames)
    }

    @Test
    fun tiledNdcRasterizationPreservesExact1To1CheckerboardAndBlackBordersIncludingOddSizes() {
        // Test both single-tile odd image (123x77) AND multi-tile image (317x205 with maxTileSize=64 -> 5x4 = 20 tiles!)
        data class Case(val srcW: Int, val srcH: Int, val orient: SlideshowCanvasOrientation, val maxTileSize: Int)
        val cases = listOf(
            Case(123, 77, SlideshowCanvasOrientation.PORTRAIT_9_16, 4096),
            Case(317, 205, SlideshowCanvasOrientation.PORTRAIT_9_16, 64),
            Case(80, 60, SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS, 64)
        )

        for (c in cases) {
            val plan = SlideshowPlanCalculator.buildPlan(
                photoDimensions = listOf(PhotoDimension(c.srcW, c.srcH)),
                options = SlideshowComposeOptions(
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                    canvasOrientation = c.orient
                ),
                audioDurationMs = null
            )
            val seg = plan.segments.first()
            assertTrue(seg.isExact1To1)
            val canvasW = plan.canvasWidth
            val canvasH = plan.canvasHeight

            // Create synthetic checkerboard + unique pixel marker pattern (encodes exact (x,y) parity & coords)
            val srcPixels = IntArray(c.srcW * c.srcH) { idx ->
                val x = idx % c.srcW
                val y = idx / c.srcW
                val checker = ((x + y) and 1) * 255
                val r = if (x == 0 || y == 0 || x == c.srcW - 1 || y == c.srcH - 1) 250 else checker
                val g = (x * 7) and 0xFF
                val b = (y * 11) and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            val tiles = SlideshowPlanCalculator.partitionRenderTiles(
                srcRect = seg.srcRect,
                destRect = seg.destRect,
                canvasW = canvasW,
                canvasH = canvasH,
                maxTileSize = c.maxTileSize
            )
            if (c.srcW > c.maxTileSize || c.srcH > c.maxTileSize) {
                assertTrue("Expected multiple tiles for ${c.srcW}x${c.srcH} at tileMax=${c.maxTileSize}", tiles.size > 1)
            }

            // Software GLES2 NDC rasterizer matching EglSurfaceRenderer vertex/fragment math exactly
            val rendered = IntArray(canvasW * canvasH) { 0xFF000000.toInt() }
            val hitCount = IntArray(canvasW * canvasH)
            for (tile in tiles) {
                val xStart = floor(((tile.ndcLeft + 1.0) * 0.5) * canvasW).toInt().coerceIn(0, canvasW)
                val xEnd = floor(((tile.ndcRight + 1.0) * 0.5) * canvasW + 0.5).toInt().coerceIn(0, canvasW)
                val yStart = floor(((1.0 - tile.ndcTop) * 0.5) * canvasH).toInt().coerceIn(0, canvasH)
                val yEnd = floor(((1.0 - tile.ndcBottom) * 0.5) * canvasH + 0.5).toInt().coerceIn(0, canvasH)

                for (py in yStart until yEnd) {
                    val ndcY = 1.0 - (2.0 * (py + 0.5) / canvasH.toDouble())
                    val v = (tile.ndcTop - ndcY) / (tile.ndcTop - tile.ndcBottom)
                    if (v < 0.0 || v >= 1.0) continue
                    val ty = floor(v * tile.srcHeight).toInt().coerceIn(0, tile.srcHeight - 1)
                    for (px in xStart until xEnd) {
                        val ndcX = (2.0 * (px + 0.5) / canvasW.toDouble()) - 1.0
                        val u = (ndcX - tile.ndcLeft) / (tile.ndcRight - tile.ndcLeft)
                        if (u < 0.0 || u >= 1.0) continue
                        val tx = floor(u * tile.srcWidth).toInt().coerceIn(0, tile.srcWidth - 1)
                        val sx = tile.srcLeft + tx
                        val sy = tile.srcTop + ty
                        rendered[py * canvasW + px] = srcPixels[sy * c.srcW + sx]
                        hitCount[py * canvasW + px]++
                    }
                }
            }

            // Verify EVERY single pixel on the entire canvas: 1:1 exact inside destRect, pure black outside, 0 seam overlaps/gaps!
            val d = seg.destRect
            for (py in 0 until canvasH) {
                for (px in 0 until canvasW) {
                    val inside = px in d.left until d.right && py in d.top until d.bottom
                    val actual = rendered[py * canvasW + px]
                    if (inside) {
                        assertEquals("Tile coverage must be exactly 1 at ($px,$py)", 1, hitCount[py * canvasW + px])
                        val expected = srcPixels[(py - d.top) * c.srcW + (px - d.left)]
                        assertEquals("Pixel mismatch at ($px,$py) for ${c.srcW}x${c.srcH}", expected, actual)
                    } else {
                        assertEquals("Black border must not be drawn at ($px,$py)", 0, hitCount[py * canvasW + px])
                        assertEquals("Border pixel must be pure black at ($px,$py)", 0xFF000000.toInt(), actual)
                    }
                }
            }
        }
    }

    @Test
    fun computeInSampleSizeRespects1To1ForceAndNeverDegradesBelowTarget() {
        // forceOriginal1To1 ALWAYS returns 1 even if photo is huge!
        assertEquals(1, SlideshowPlanCalculator.computeInSampleSize(4805, 6407, 1080, 1440, forceOriginal1To1 = true))
        // Non-1:1 modes keep non-degrading power-of-2 subsampling
        assertEquals(4, SlideshowPlanCalculator.computeInSampleSize(4805, 6407, 1080, 1440))
        assertEquals(1, SlideshowPlanCalculator.computeInSampleSize(3240, 2160, 3232, 2160))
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
