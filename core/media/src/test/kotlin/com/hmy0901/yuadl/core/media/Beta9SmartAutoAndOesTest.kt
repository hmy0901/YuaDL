package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy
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
import kotlin.math.abs

/**
 * Beta.9 P0-A verification suite:
 * - Reproduces Beta.8 `3240x3840` unnatural Auto min-enclosing canvas on mixed portrait + landscape albums
 * - Verifies Smart Dominant Ratio clustering (1 slot = 1 vote, deterministic tie-break, natural full-bleed)
 * - Verifies zero silent downscale / zero silent crop / zero distortion + Long-safe preserve-quality scaling
 * - Verifies hardware-block priority: quality-preserving ratio alternatives BEFORE user-consented downscale
 * - Verifies video track crop/SAR/rotation geometry and bit-for-bit unified static/GIF/OES render geometry
 * - Verifies strict 1:1 original mode zero-regression
 */
class Beta9SmartAutoAndOesTest {

    private val flagship8kHevc = EncoderConstraint(
        codecName = "c2.qti.hevc.encoder",
        mimeType = "video/hevc",
        isHardwareAccelerated = true,
        supportsSurfaceInput = true,
        supportsYuv420Flexible = true,
        minWidth = 64,
        maxWidth = 8192,
        minHeight = 64,
        maxHeight = 8192,
        widthAlignment = 2,
        heightAlignment = 2,
        maxBitrateBps = 160_000_000,
        maxSupportedFps = 60.0,
        maxPixelsPerFrame = 8192L * 4320L,
        glLimits = GlSurfaceLimits(maxTextureSize = 16384, maxViewportWidth = 16384, maxViewportHeight = 16384, probed = true)
    )

    private val uhd4kCappedHevc = EncoderConstraint(
        codecName = "c2.android.hevc.encoder",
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
        maxBitrateBps = 80_000_000,
        maxSupportedFps = 60.0,
        maxPixelsPerFrame = 4096L * 4096L,
        glLimits = GlSurfaceLimits(maxTextureSize = 8192, maxViewportWidth = 8192, maxViewportHeight = 8192, probed = true)
    )

    @Test
    fun reproducesBeta83240x3840AndProvesBeta9SmartAutoFixesMixedPortraitLandscapeAlbum() {
        // Exact mixed distribution observed on live 100-item Douyin Live Photo post 7725308479224946662:
        // 76 x 3:4 portraits + 8 x 2:3 + 6 x 9:16 (2160x3840 -> Hmax=3840) + 1 x 3:2 (3240x2160 -> Wmax=3240)
        val dims = buildList {
            repeat(50) { add(PhotoDimension(1080, 1440, sourceKind = SlideSourceKind.LIVE_PHOTO_VIDEO)) }
            repeat(26) { add(PhotoDimension(1440, 1920, sourceKind = SlideSourceKind.STATIC_IMAGE)) }
            repeat(8) { add(PhotoDimension(1440, 2160, sourceKind = SlideSourceKind.STATIC_IMAGE)) }
            repeat(6) { add(PhotoDimension(2160, 3840, sourceKind = SlideSourceKind.LIVE_PHOTO_VIDEO)) }
            add(PhotoDimension(3240, 2160, sourceKind = SlideSourceKind.STATIC_IMAGE))
        }

        // 1. Legacy Beta.8 min-enclosing reproduces 3240x3840 (ratio 0.84375 -> left/right black bars on ALL 90 portrait items!)
        val legacyPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 60,
                musicPolicy = MusicLengthPolicy.NO_AUDIO
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertEquals(3240, legacyPlan.canvasWidth)
        assertEquals(3840, legacyPlan.canvasHeight)
        val legacyPortraitFullBleed = legacyPlan.segments.take(76).count {
            it.destRect.left == 0 && it.destRect.right == legacyPlan.canvasWidth &&
                it.destRect.top == 0 && it.destRect.bottom == legacyPlan.canvasHeight
        }
        assertEquals("Legacy 3240x3840 leaves side black bars on ALL 3:4 portrait Live Photos", 0, legacyPortraitFullBleed)

        // 2. Beta.9 Smart Dominant Ratio chooses 3:4 -> 3240x4320 (k=1080): 100% original resolution retained, 76/91 full-bleed!
        val smartPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 60,
                musicPolicy = MusicLengthPolicy.NO_AUDIO
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertFalse("Smart 3240x4320 must not be blocked on 8K-capable encoder", smartPlan.isBlockedByHardware)
        assertEquals(3240, smartPlan.canvasWidth)
        assertEquals(4320, smartPlan.canvasHeight)
        assertTrue("100% original resolution must be retained without downscaling", smartPlan.allOriginalResolutionPreserved)
        assertFalse("Never silently crop", smartPlan.anyCropped)
        assertNotNull(smartPlan.autoAspectAnalysis)
        assertEquals("3:4", smartPlan.autoAspectAnalysis!!.selectedLabel)
        assertEquals(76, smartPlan.autoAspectAnalysis!!.fullBleedSlotCount)
        assertEquals(15, smartPlan.autoAspectAnalysis!!.letterboxedSlotCount)
        assertTrue(
            "Smart auto avgVisibleAreaRatio (${smartPlan.autoAspectAnalysis!!.avgVisibleAreaRatio}) must beat legacy (${legacyPlan.autoAspectAnalysis!!.avgVisibleAreaRatio})",
            smartPlan.autoAspectAnalysis!!.avgVisibleAreaRatio > legacyPlan.autoAspectAnalysis!!.avgVisibleAreaRatio
        )
        // Verify EVERY 3:4 slot fills 0..3240 x 0..4320 edge-to-edge with ZERO black bars!
        for (i in 0 until 76) {
            val seg = smartPlan.segments[i]
            assertEquals("Slot $i left", 0, seg.destRect.left)
            assertEquals("Slot $i top", 0, seg.destRect.top)
            assertEquals("Slot $i right", 3240, seg.destRect.right)
            assertEquals("Slot $i bottom", 4320, seg.destRect.bottom)
            assertFalse("Slot $i never downscaled", seg.isScaledDown)
        }
        // Verify the single 3240x2160 landscape slot retains 100% width (3240x2160, centered vertically with necessary top/bottom bars)
        val landscapeSeg = smartPlan.segments.last()
        assertEquals(3240, landscapeSeg.destRect.width)
        assertEquals(2160, landscapeSeg.destRect.height)
        assertFalse(landscapeSeg.isScaledDown)
    }

    @Test
    fun majority9x16LivePhotosWithoutWiderPhotoProduceNatural2160x3840FullBleed() {
        val dims = buildList {
            repeat(6) { add(PhotoDimension(1080, 1920, sourceKind = SlideSourceKind.LIVE_PHOTO_VIDEO)) }
            repeat(3) { add(PhotoDimension(2160, 3840, sourceKind = SlideSourceKind.LIVE_PHOTO_VIDEO)) }
            add(PhotoDimension(1440, 1920, sourceKind = SlideSourceKind.STATIC_IMAGE)) // 3:4 minority
        }
        val plan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 60,
                musicPolicy = MusicLengthPolicy.NO_AUDIO
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertEquals(2160, plan.canvasWidth)
        assertEquals(3840, plan.canvasHeight)
        assertEquals("9:16", plan.autoAspectAnalysis?.selectedLabel)
        assertEquals(9, plan.autoAspectAnalysis?.fullBleedSlotCount)
        assertTrue(plan.allOriginalResolutionPreserved)
        // All 9 9:16 Live Photos fill 2160x3840 edge-to-edge with ZERO side bars!
        for (i in 0 until 9) {
            assertEquals(DestRect(0, 0, 2160, 3840), plan.segments[i].destRect)
        }
    }

    @Test
    fun majority9x16Plus3240WidePhotoNeverSilentlyShrinksAndOffersQualityPreservingRatioAlternativesFirstWhenBlocked() {
        val dims = buildList {
            repeat(8) { add(PhotoDimension(2160, 3840, sourceKind = SlideSourceKind.LIVE_PHOTO_VIDEO)) }
            add(PhotoDimension(3240, 2160, sourceKind = SlideSourceKind.STATIC_IMAGE))
        }
        // On 8K-capable encoder: 9:16 with Wmax=3240 -> k = max(ceil(3240/9)=360, ceil(3840/16)=240) = 360 -> 3240x5760!
        val plan8k = SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 30,
                musicPolicy = MusicLengthPolicy.NO_AUDIO
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertFalse(plan8k.isBlockedByHardware)
        assertEquals(3240, plan8k.canvasWidth)
        assertEquals(5760, plan8k.canvasHeight)
        assertTrue(plan8k.allOriginalResolutionPreserved)
        assertEquals(3240, plan8k.segments.last().destRect.width)

        // On 4096x4096 capped encoder: 3240x5760 MUST block (NO silent downscale!) AND propose quality-preserving alternatives FIRST!
        val plan4kBlocked = SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 30,
                musicPolicy = MusicLengthPolicy.NO_AUDIO,
                allowDownscaleFallback = false
            ),
            audioDurationMs = null,
            encoderConstraint = uhd4kCappedHevc
        )
        assertTrue("Must block rather than silently downscale", plan4kBlocked.isBlockedByHardware)
        val block = plan4kBlocked.blockInfo
        assertNotNull(block)
        assertEquals(3240L, block!!.requestedCanvasWidth)
        assertEquals(5760L, block.requestedCanvasHeight)
        assertTrue(
            "Expected at least one hardware-supported quality-preserving ratio/legacy alternative (e.g. legacy 3240x3840)",
            block.qualityPreservingRatioAlternatives.any { it.hardwareSupported && it.canvasWidth >= 3240L && it.canvasHeight >= 3840L }
        )
        assertTrue("Downscale candidates must still be provided as explicit-consent option", block.candidates.isNotEmpty())
    }

    @Test
    fun same3To2MultiResolutionAlbumMatchesLegacy3240x2160WithUnifiedFullBleed() {
        val dims = buildList {
            repeat(30) { add(PhotoDimension(3240, 2160)) }
            repeat(18) { add(PhotoDimension(2160, 1440)) }
            repeat(10) { add(PhotoDimension(1440, 960)) }
        }
        val plan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 30,
                musicPolicy = MusicLengthPolicy.NO_AUDIO
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertEquals(3240, plan.canvasWidth)
        assertEquals(2160, plan.canvasHeight)
        assertEquals("3:2", plan.autoAspectAnalysis?.selectedLabel)
        assertEquals(58, plan.autoAspectAnalysis?.fullBleedSlotCount)
        assertEquals(0, plan.autoAspectAnalysis?.letterboxedSlotCount)
        assertTrue(plan.allOriginalResolutionPreserved)
        assertTrue(plan.segments.all { it.destRect == DestRect(0, 0, 3240, 2160) })
    }

    @Test
    fun tieBreakIsDeterministicAndFlagsAmbiguityForUserSelection() {
        // Exact 2 vs 2 tie: 2x 9:16 + 2x 3:4
        val dims = listOf(
            PhotoDimension(1080, 1920),
            PhotoDimension(1080, 1440),
            PhotoDimension(1080, 1920),
            PhotoDimension(1080, 1440)
        )
        val a1 = SlideshowPlanCalculator.analyzeAutoAspect(
            photoDimensions = dims,
            strategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
            alignW = 2L,
            alignH = 2L
        )
        val a2 = SlideshowPlanCalculator.analyzeAutoAspect(
            photoDimensions = dims,
            strategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
            alignW = 2L,
            alignH = 2L
        )
        assertEquals("Tie-break must be 100% deterministic", a1.selectedLabel, a2.selectedLabel)
        assertTrue("Tie must be surfaced explicitly", a1.isTie)
        assertTrue("No clear majority must be flagged", a1.hasNoClearMajority)
        assertTrue("At least 2 candidates must be recommended for 1-tap override", a1.recommendedCandidates.size >= 2)
    }

    @Test
    fun videoTrackCropSarRotationAndUnifiedStaticGifOesGeometryAreBitIdentical() {
        // 1. Macroblock-padded 1088x1920 with active crop (0,0,1079,1919) -> display 1080x1920
        val cropped = PhotoDimension.fromVideoTrack(
            codedWidth = 1088, codedHeight = 1920,
            cropLeft = 0, cropTop = 0, cropRight = 1079, cropBottom = 1919,
            rotationDegrees = 0, sarNum = 1, sarDen = 1
        )
        assertEquals(1080, cropped.width)
        assertEquals(1920, cropped.height)

        // 2. Landscape coded 1920x1080 with 90-degree rotation -> upright portrait display 1080x1920
        val rotated = PhotoDimension.fromVideoTrack(
            codedWidth = 1920, codedHeight = 1080,
            rotationDegrees = 90
        )
        assertEquals(1080, rotated.width)
        assertEquals(1920, rotated.height)

        // 3. Anamorphic 1440x1080 with SAR 4:3 -> display 1920x1080
        val sarAdjusted = PhotoDimension.fromVideoTrack(
            codedWidth = 1440, codedHeight = 1080,
            sarNum = 4, sarDen = 3
        )
        assertEquals(1920, sarAdjusted.width)
        assertEquals(1080, sarAdjusted.height)

        // 4. Unified rendering geometry parity across Static PNG, Animated GIF, and Live Photo MP4!
        val staticDim = PhotoDimension(1080, 1920, sourceKind = SlideSourceKind.STATIC_IMAGE)
        val gifDim = PhotoDimension(1080, 1920, sourceKind = SlideSourceKind.ANIMATED_GIF)
        val liveDim = rotated // 1080x1920 LIVE_PHOTO_VIDEO

        val canvasW = 3240
        val canvasH = 4320
        val destStatic = SlideshowPlanCalculator.computeFitRect(staticDim.width, staticDim.height, canvasW, canvasH)
        val destGif = SlideshowPlanCalculator.computeFitRect(gifDim.width, gifDim.height, canvasW, canvasH)
        val destLive = SlideshowPlanCalculator.computeFitRect(liveDim.width, liveDim.height, canvasW, canvasH)

        val geoStatic = SlideshowPlanCalculator.computeUnifiedRenderGeometry(
            staticDim.width, staticDim.height, SourceRect(0, 0, staticDim.width, staticDim.height), destStatic, canvasW, canvasH
        )
        val geoGif = SlideshowPlanCalculator.computeUnifiedRenderGeometry(
            gifDim.width, gifDim.height, SourceRect(0, 0, gifDim.width, gifDim.height), destGif, canvasW, canvasH
        )
        val geoLive = SlideshowPlanCalculator.computeUnifiedRenderGeometry(
            liveDim.width, liveDim.height, SourceRect(0, 0, liveDim.width, liveDim.height), destLive, canvasW, canvasH
        )

        assertEquals(geoStatic, geoGif)
        assertEquals(geoStatic, geoLive)
        // Verify aspect ratio preserved with zero distortion (2430x4320 on 3240x4320 -> exact 9:16!)
        assertEquals(2430, geoLive.destRect.width)
        assertEquals(4320, geoLive.destRect.height)
        assertTrue(abs((geoLive.destRect.width.toDouble() / geoLive.destRect.height.toDouble()) - (9.0 / 16.0)) < 0.002)
    }

    @Test
    fun strict1To1RemainsUntouchedAndExtremeTallPhotoIsOverflowSafe() {
        val strictDims = listOf(
            PhotoDimension(1080, 1440),
            PhotoDimension(640, 480)
        )
        val strictPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = strictDims,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 30,
                musicPolicy = MusicLengthPolicy.NO_AUDIO
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertEquals("Strict 1:1 preserves legacy Wmax x Hmax", 1080, strictPlan.canvasWidth)
        assertEquals(1440, strictPlan.canvasHeight)
        assertTrue(strictPlan.allExact1To1)
        assertEquals("Small photo in strict 1:1 must NOT upscale", 640, strictPlan.segments[1].destRect.width)
        assertEquals(480, strictPlan.segments[1].destRect.height)

        // Extreme tall 1909x16378 photo must never overflow and must cleanly block on 8K encoder
        val extremePlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = listOf(PhotoDimension(1909, 16378), PhotoDimension(1080, 1920)),
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                videoCodec = SlideshowVideoCodecPreference.HEVC,
                fps = 30,
                musicPolicy = MusicLengthPolicy.NO_AUDIO,
                allowDownscaleFallback = false
            ),
            audioDurationMs = null,
            encoderConstraint = flagship8kHevc
        )
        assertTrue("16378px height must block cleanly without crashing or silently shrinking", extremePlan.isBlockedByHardware)
        assertNotNull(extremePlan.blockInfo)
        assertTrue(extremePlan.blockInfo!!.requestedCanvasHeight >= 16378L)
        assertTrue(extremePlan.blockInfo!!.candidates.isNotEmpty())
    }
}
