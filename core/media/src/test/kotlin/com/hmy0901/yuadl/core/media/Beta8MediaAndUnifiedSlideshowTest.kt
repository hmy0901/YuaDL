package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.MotionAssetType
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest

class Beta8MediaAndUnifiedSlideshowTest {

    // ======================== P0-A: Motion Container Detection, GIF Decoding & Lossless Motion Photo Packaging ========================

    @Test
    fun detectsTrueAnimatedGifVsSingleFrameGifAndApngWebpHeifContainers() {
        // 1. Multi-frame animated GIF89a (3 frames, 100ms each, infinite loop)
        val animGif = buildSyntheticAnimatedGif(width = 4, height = 4, frameCount = 3, delayCs = 10)
        val parsedAnim = ImageHeaderParser.parseImageBytes(animGif)
        assertTrue(parsedAnim.isIntegrityValid)
        assertEquals("gif", parsedAnim.format)
        assertTrue("Multi-frame GIF must be detected as animated", parsedAnim.isAnimated)
        assertEquals(3, parsedAnim.frameCount)
        assertEquals(300L, parsedAnim.durationMs)
        assertEquals(MotionAssetType.ANIMATED_GIF, parsedAnim.inferMotionAssetType())

        // 2. Single-frame static GIF89a (1 frame only -> must NOT be falsely classified as multi-frame animation!)
        val staticGif = buildSyntheticAnimatedGif(width = 4, height = 4, frameCount = 1, delayCs = 0)
        val parsedStatic = ImageHeaderParser.parseImageBytes(staticGif)
        assertTrue(parsedStatic.isIntegrityValid)
        assertEquals(1, parsedStatic.frameCount)
        assertFalse("1-frame GIF should not be flagged animated", parsedStatic.isAnimated)
        assertEquals(MotionAssetType.STATIC_IMAGE, parsedStatic.inferMotionAssetType())

        // 3. APNG with acTL (num_frames = 4)
        val apng = buildSyntheticApng(16, 16, numFrames = 4)
        val parsedApng = ImageHeaderParser.parseImageBytes(apng)
        assertTrue(parsedApng.isIntegrityValid)
        assertTrue(parsedApng.isAnimated)
        assertEquals(4, parsedApng.frameCount)
        assertEquals(MotionAssetType.ANIMATED_APNG, parsedApng.inferMotionAssetType())

        // 4. Animated WebP (VP8X anim bit + ANIM + 2 ANMF chunks)
        val animWebp = buildSyntheticAnimatedWebp(32, 32, numFrames = 2, frameDurMs = 80)
        val parsedWebp = ImageHeaderParser.parseImageBytes(animWebp)
        assertTrue(parsedWebp.isIntegrityValid)
        assertEquals("webp", parsedWebp.format)
        assertTrue(parsedWebp.isAnimated)
        assertEquals(2, parsedWebp.frameCount)
        assertEquals(160L, parsedWebp.durationMs)
        assertEquals(MotionAssetType.ANIMATED_WEBP, parsedWebp.inferMotionAssetType())

        // 5. Animated HEIF (`msf1` brand)
        val animHeif = ByteArray(32)
        ByteBuffer.wrap(animHeif).order(ByteOrder.BIG_ENDIAN).putInt(0, 24)
        "ftypmsf1".toByteArray().copyInto(animHeif, 4)
        "hevcmsf1".toByteArray().copyInto(animHeif, 16)
        val parsedHeif = ImageHeaderParser.parseImageBytes(animHeif)
        assertTrue(parsedHeif.isIntegrityValid)
        assertTrue(parsedHeif.isAnimated)
        assertEquals(MotionAssetType.ANIMATED_HEIF, parsedHeif.inferMotionAssetType())
    }

    @Test
    fun decodesMultiFrameGifWithDistinctFrameColorsAndLoopTiming() {
        val animGif = buildSyntheticAnimatedGif(width = 4, height = 4, frameCount = 3, delayCs = 10)
        val seq = GifFrameDecoder.decodeBytes(animGif)
        assertNotNull("Expected valid decoded GIF sequence", seq)
        assertEquals(4, seq!!.width)
        assertEquals(4, seq.height)
        assertEquals(3, seq.frames.size)
        assertEquals(300L, seq.totalDurationMs)

        // Frame 0 = Red, Frame 1 = Green, Frame 2 = Blue
        assertEquals(0xFFFF0000.toInt(), seq.frames[0].argbPixels[0])
        assertEquals(0xFF00FF00.toInt(), seq.frames[1].argbPixels[0])
        assertEquals(0xFF0000FF.toInt(), seq.frames[2].argbPixels[0])

        // Check timestamp lookup including wrap-around looping
        assertEquals(0xFFFF0000.toInt(), seq.frameAtTimeMs(0L).argbPixels[0])
        assertEquals(0xFF00FF00.toInt(), seq.frameAtTimeMs(120L).argbPixels[0])
        assertEquals(0xFF0000FF.toInt(), seq.frameAtTimeMs(250L).argbPixels[0])
        assertEquals(0xFF00FF00.toInt(), seq.frameAtTimeMs(420L).argbPixels[0]) // loops at 300ms -> 120ms -> Green!
    }

    @Test
    fun motionPhotoPackagerPreservesExifAndExtractsBitExactMp4() {
        val dir = Files.createTempDirectory("yuadl_mp_pkg").toFile()
        try {
            val exifMarkerPayload = "Exif\u0000\u0000MM\u0000*\u0000\u0000\u0000\u0008TEST_EXIF_PRESERVED".toByteArray(Charsets.ISO_8859_1)
            val jpegBytes = buildSyntheticJpegWithExif(1920, 1080, exifMarkerPayload)
            val mp4Bytes = buildSyntheticMp4(4096)
            val stillFile = File(dir, "still.jpg").apply { writeBytes(jpegBytes) }
            val mp4File = File(dir, "motion.mp4").apply { writeBytes(mp4Bytes) }
            val packedFile = File(dir, "packed_motion.jpg")

            val result = MotionPhotoPackager.packageLosslessJpegMotionPhoto(stillFile, mp4File, packedFile)
            assertTrue("Expected MotionPhotoPackageResult.Success, got $result", result is MotionPhotoPackageResult.Success)
            val okPkg = result as MotionPhotoPackageResult.Success
            assertTrue("Packed file must exist and exceed source JPEG+MP4", packedFile.exists() && packedFile.length() > jpegBytes.size + mp4Bytes.size)

            // Verify EXIF marker payload survived verbatim!
            val packedBytes = packedFile.readBytes()
            val packedStr = String(packedBytes, Charsets.ISO_8859_1)
            assertTrue("EXIF segment must be preserved verbatim", packedStr.contains("TEST_EXIF_PRESERVED"))
            assertTrue("XMP GCamera:MotionPhoto must be injected", packedStr.contains("GCamera:MotionPhoto=\"1\""))
            assertTrue("Container:Directory Item:Length must match exact MP4 length", packedStr.contains("Item:Length=\"${mp4Bytes.size}\""))

            // Verify ImageHeaderParser recognizes single-file Motion Photo
            val headerMeta = ImageHeaderParser.parseImageFile(packedFile)
            assertTrue(headerMeta.isIntegrityValid)
            assertEquals("jpeg", headerMeta.format)
            assertEquals(1920, headerMeta.width)
            assertEquals(1080, headerMeta.height)
            assertTrue("ImageHeaderParser must detect embedded Motion Photo", headerMeta.isMotionPhoto)
            assertEquals(mp4Bytes.size.toLong(), headerMeta.embeddedVideoLength)
            assertEquals(MotionAssetType.SINGLE_FILE_MOTION_PHOTO, headerMeta.inferMotionAssetType())

            // Verify inspector + bit-exact MP4 extraction (SHA-256 == source MP4!)
            val inspected = MotionPhotoPackager.inspectMotionPhoto(packedFile)
            assertTrue("Expected valid MotionPhotoInspection, got $inspected", inspected.isValidMotionPhoto)
            assertEquals(mp4Bytes.size.toLong(), inspected.videoLength)
            val extractedMp4 = File(dir, "extracted.mp4")
            assertTrue(MotionPhotoPackager.extractEmbeddedMp4(packedFile, extractedMp4))
            assertArrayEquals("Extracted MP4 bytes must be bit-exact to source MP4", mp4Bytes, extractedMp4.readBytes())
            assertEquals(sha256(mp4Bytes), okPkg.embeddedVideoSha256)

            // Verify non-JPEG is strictly rejected as Incompatible (never corrupts or lies!)
            val fakePng = File(dir, "not_jpg.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)) }
            val nonJpegRes = MotionPhotoPackager.packageLosslessJpegMotionPhoto(fakePng, mp4File, File(dir, "fail.jpg"))
            assertTrue("Non-JPEG must return Incompatible, got $nonJpegRes", nonJpegRes is MotionPhotoPackageResult.Incompatible)
            assertFalse(MotionPhotoPackager.inspectMotionPhoto(stillFile).isValidMotionPhoto)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================== P0-B: Unified Display Size (Strictly Independent of 7725308479224946662!) ========================

    @Test
    fun unifiedDisplayModeUnifiesSameAspectPhotosWithoutDownscalingOrCroppingWhileKeepingStrict1To1() {
        val multiRes32 = listOf(
            PhotoDimension(3240, 2160), // 3:2 large (1.0x)
            PhotoDimension(2160, 1440), // 3:2 medium (1.5x upscale)
            PhotoDimension(1620, 1080)  // 3:2 small (2.0x upscale)
        )

        // 1. New default mode: PRESERVE_QUALITY_UNIFIED_DISPLAY on 9:16
        val unifiedPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = multiRes32,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertFalse(unifiedPlan.isBlockedByHardware)
        assertEquals(3240, unifiedPlan.canvasWidth)
        assertEquals(5760, unifiedPlan.canvasHeight)
        assertTrue("Original resolution must be 100% retained (zero downscaling, zero cropping)", unifiedPlan.allOriginalResolutionPreserved)
        assertFalse("Must NEVER downscale any photo", unifiedPlan.anyScaledDown)
        assertFalse("Must NEVER crop any photo", unifiedPlan.anyCropped)
        assertTrue("Smaller photos must be upscaled to match display size", unifiedPlan.anyScaledUp)
        assertFalse("Not all 1:1 when smaller photos are upscaled", unifiedPlan.allExact1To1)

        // ALL THREE 3:2 photos must render at IDENTICAL 3240x2160 rect on 3240x5760 canvas!
        val expectedUnifiedRect = DestRect(0, 1800, 3240, 3960)
        for ((idx, seg) in unifiedPlan.segments.withIndex()) {
            assertEquals("Photo #$idx must display at identical unified rect", expectedUnifiedRect, seg.destRect)
            assertEquals("Pixel retention must NEVER claim > 100%", 1.0, seg.pixelRetentionRatio, 1e-6)
        }
        assertEquals(1.0, unifiedPlan.segments[0].effectiveScaleX, 1e-3)
        assertEquals(1.5, unifiedPlan.segments[1].effectiveScaleX, 1e-3)
        assertEquals(2.0, unifiedPlan.segments[2].effectiveScaleX, 1e-3)

        // 2. Beta.7 Strict 1:1 mode (PRESERVE_ORIGINAL_PIXELS) remains 100% intact and unchanged!
        val strictPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = multiRes32,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertEquals(3240, strictPlan.canvasWidth)
        assertEquals(5760, strictPlan.canvasHeight)
        assertTrue(strictPlan.allExact1To1)
        assertFalse(strictPlan.anyScaledUp)
        assertEquals(3240, strictPlan.segments[0].destRect.width)
        assertEquals(2160, strictPlan.segments[1].destRect.width)
        assertEquals(1620, strictPlan.segments[2].destRect.width)
    }

    @Test
    fun unifiedDisplayHandlesMixedAspectsExifOddDimsAndFixedPresetMutualConsistency() {
        val mixed = listOf(
            PhotoDimension(3240, 2160), // 3:2 landscape
            PhotoDimension(1620, 1080), // 3:2 smaller landscape -> upscales 2.0x to 3240x2160
            PhotoDimension.fromRawWithExif(1920, 1080, PhotoDimension.EXIF_ORIENTATION_ROTATE_90), // 1080x1920 portrait -> 9:16 -> upscales 3.0x to 3240x5760!
            PhotoDimension(1001, 1001)  // odd 1:1 square -> fits inside 3240x5760 at 3240x3240 (no distortion, no crop!)
        )
        val plan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixed,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertEquals(3240, plan.canvasWidth)
        assertEquals(5760, plan.canvasHeight)
        assertTrue(plan.allOriginalResolutionPreserved)
        assertEquals(3240, plan.segments[0].destRect.width)
        assertEquals(2160, plan.segments[0].destRect.height)
        assertEquals(3240, plan.segments[1].destRect.width)
        assertEquals(2160, plan.segments[1].destRect.height)
        assertEquals(3240, plan.segments[2].destRect.width)
        assertEquals(5760, plan.segments[2].destRect.height)
        assertEquals(3240, plan.segments[3].destRect.width)
        assertEquals(3240, plan.segments[3].destRect.height)

        // Fixed preset (1080p) cannot promise original quality preservation -> adjusts to FIT_CANVAS
        val fixedPlan = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixed,
            options = SlideshowComposeOptions(
                resolutionPreset = SlideshowResolutionPreset.FHD_1080P,
                canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = SlideshowCanvasOrientation.PORTRAIT_9_16
            ),
            audioDurationMs = null
        )
        assertEquals(SlideshowCanvasFitMode.FIT_CANVAS, fixedPlan.effectiveFitMode)
        assertTrue(fixedPlan.adjustments.any { it.code == PlanAdjustmentCode.FIXED_PRESET_DISABLES_ORIGINAL_1TO1 })
    }

    @Test
    fun catmullRomBicubicResamplerPreservesSolidColorsAndProducesSmoothNonArtifactUpscale() {
        // Solid red 4x4 -> 12x12 must stay exact solid red (no overshoot or black border bleeding)
        val solidRed = IntArray(4 * 4) { 0xFFFF0000.toInt() }
        val upSolid = SlideshowPlanCalculator.resampleArgbBicubic(solidRed, 4, 4, 12, 12)
        assertEquals(12 * 12, upSolid.size)
        for (px in upSolid) {
            assertEquals("Solid red bicubic upscale must remain pure opaque red", 0xFFFF0000.toInt(), px)
        }

        // Sharp checkerboard 4x4 -> 8x8 stays valid ARGB with alpha 255
        val checker = IntArray(4 * 4) { i ->
            val x = i % 4
            val y = i / 4
            if (((x + y) and 1) == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        }
        val upCheck = SlideshowPlanCalculator.resampleArgbBicubic(checker, 4, 4, 8, 8)
        assertEquals(8 * 8, upCheck.size)
        assertTrue(upCheck.all { ((it ushr 24) and 0xFF) == 0xFF })
        assertTrue("Checkerboard upscale should contain bright pixels", upCheck.any { ((it ushr 16) and 0xFF) > 200 })
        assertTrue("Checkerboard upscale should contain dark pixels", upCheck.any { ((it ushr 16) and 0xFF) < 55 })
    }

    // ======================== Synthetic Binary Builders ========================

    private fun buildSyntheticAnimatedGif(width: Int, height: Int, frameCount: Int, delayCs: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.ISO_8859_1))
        // Logical Screen Descriptor: width, height, GCT flag=1 (4 colors -> size field = 1), bg=0, aspect=0
        out.write(width and 0xFF); out.write((width shr 8) and 0xFF)
        out.write(height and 0xFF); out.write((height shr 8) and 0xFF)
        out.write(0x81) // GCT=1, 4 entries
        out.write(0x00); out.write(0x00)
        // Global Color Table (4 entries: 0=Red, 1=Green, 2=Blue, 3=White)
        out.write(byteArrayOf(
            0xFF.toByte(), 0x00, 0x00,
            0x00, 0xFF.toByte(), 0x00,
            0x00, 0x00, 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
        ))
        // NETSCAPE2.0 Application Extension (loop count = 0 -> infinite)
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))

        for (f in 0 until frameCount) {
            val colorIndex = f % 3
            // Graphic Control Extension
            out.write(byteArrayOf(
                0x21, 0xF9.toByte(), 0x04, 0x00,
                (delayCs and 0xFF).toByte(), ((delayCs shr 8) and 0xFF).toByte(),
                0x00, 0x00
            ))
            // Image Descriptor (full canvas)
            out.write(0x2C)
            out.write(byteArrayOf(0x00, 0x00, 0x00, 0x00))
            out.write(width and 0xFF); out.write((width shr 8) and 0xFF)
            out.write(height and 0xFF); out.write((height shr 8) and 0xFF)
            out.write(0x00) // no LCT, not interlaced
            // LZW Minimum Code Size = 2 (clear=4, eoi=5, codes 3-bit initially; encode uncompressed-style by emitting Clear before each pixel)
            out.write(0x02)
            val lzw = encodeSimpleLzwMin2(IntArray(width * height) { colorIndex })
            out.write(lzw.size)
            out.write(lzw)
            out.write(0x00) // block terminator
        }
        out.write(0x3B) // Trailer
        return out.toByteArray()
    }

    private fun encodeSimpleLzwMin2(pixels: IntArray): ByteArray {
        val bits = mutableListOf<Int>()
        fun emit(code: Int) {
            for (b in 0 until 3) bits += (code shr b) and 1
        }
        emit(4) // Clear
        for (px in pixels) {
            emit(px and 0x03)
            emit(4) // Clear to keep code width strictly 3 bits!
        }
        emit(5) // EOI
        val bytes = ByteArray((bits.size + 7) / 8)
        for (i in bits.indices) {
            if (bits[i] == 1) bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte()
        }
        return bytes
    }

    private fun buildSyntheticApng(w: Int, h: Int, numFrames: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun writeChunk(type: String, payload: ByteArray) {
            val lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.size).array()
            out.write(lenBuf)
            out.write(type.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            out.write(ByteArray(4)) // dummy CRC (header parser checks structure + IEND)
        }
        val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).putInt(w).putInt(h).array()
        writeChunk("IHDR", ihdr)
        val actl = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(numFrames).putInt(0).array()
        writeChunk("acTL", actl)
        writeChunk("IDAT", ByteArray(4))
        writeChunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun buildSyntheticAnimatedWebp(w: Int, h: Int, numFrames: Int, frameDurMs: Int): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        // VP8X (10 bytes payload: flags=0x02 ANIM, 3 zero bytes, w-1 24-bit LE, h-1 24-bit LE)
        body.write("VP8X".toByteArray(Charsets.ISO_8859_1))
        body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(10).array())
        val vp8x = ByteArray(10)
        vp8x[0] = 0x02 // ANIM flag
        val wm = w - 1; val hm = h - 1
        vp8x[4] = (wm and 0xFF).toByte(); vp8x[5] = ((wm shr 8) and 0xFF).toByte(); vp8x[6] = ((wm shr 16) and 0xFF).toByte()
        vp8x[7] = (hm and 0xFF).toByte(); vp8x[8] = ((hm shr 8) and 0xFF).toByte(); vp8x[9] = ((hm shr 16) and 0xFF).toByte()
        body.write(vp8x)
        // ANIM chunk (6 bytes)
        body.write("ANIM".toByteArray(Charsets.ISO_8859_1))
        body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(6).array())
        body.write(ByteArray(6))
        // ANMF chunks
        repeat(numFrames) {
            body.write("ANMF".toByteArray(Charsets.ISO_8859_1))
            val payload = ByteArray(16)
            payload[12] = (frameDurMs and 0xFF).toByte()
            payload[13] = ((frameDurMs shr 8) and 0xFF).toByte()
            payload[14] = ((frameDurMs shr 16) and 0xFF).toByte()
            body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).array())
            body.write(payload)
        }
        val bodyBytes = body.toByteArray()
        val riff = ByteArrayOutputStream()
        riff.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        riff.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bodyBytes.size).array())
        riff.write(bodyBytes)
        return riff.toByteArray()
    }

    private fun buildSyntheticJpegWithExif(w: Int, h: Int, exifPayload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        // APP1 EXIF
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte()))
        val exifLen = exifPayload.size + 2
        out.write((exifLen shr 8) and 0xFF); out.write(exifLen and 0xFF)
        out.write(exifPayload)
        // SOF0 (17 bytes total -> len=17)
        out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08))
        out.write((h shr 8) and 0xFF); out.write(h and 0xFF)
        out.write((w shr 8) and 0xFF); out.write(w and 0xFF)
        out.write(byteArrayOf(0x01, 0x01, 0x11, 0x00))
        // Minimal SOS + EOI
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00))
        out.write(byteArrayOf(0x00, 0x00))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
        return out.toByteArray()
    }

    private fun buildSyntheticMp4(totalLen: Int): ByteArray {
        fun atom(type: String, payload: ByteArray): ByteArray {
            val out = ByteArray(8 + payload.size)
            ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN).putInt(0, out.size)
            type.toByteArray(Charsets.ISO_8859_1).copyInto(out, 4)
            payload.copyInto(out, 8)
            return out
        }

        val ftyp = atom("ftyp", "isom\u0000\u0000\u0002\u0000isommp42".toByteArray(Charsets.ISO_8859_1))

        // mvhd v0: timescale=1000, duration=2000 (2s)
        val mvhdPayload = ByteArray(100)
        ByteBuffer.wrap(mvhdPayload).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(12, 1000)
            putInt(16, 2000)
        }
        val mvhd = atom("mvhd", mvhdPayload)

        // tkhd v0: width=1920<<16, height=1080<<16
        val tkhdPayload = ByteArray(84)
        ByteBuffer.wrap(tkhdPayload).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(76, 1920 shl 16)
            putInt(80, 1080 shl 16)
        }
        val tkhd = atom("tkhd", tkhdPayload)

        // mdhd v0: timescale=30000, duration=60000 (2s)
        val mdhdPayload = ByteArray(24)
        ByteBuffer.wrap(mdhdPayload).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(12, 30000)
            putInt(16, 60000)
        }
        val mdhd = atom("mdhd", mdhdPayload)

        // hdlr: handler_type = "vide"
        val hdlrPayload = ByteArray(25)
        "vide".toByteArray(Charsets.ISO_8859_1).copyInto(hdlrPayload, 8)
        val hdlr = atom("hdlr", hdlrPayload)

        // stsd with avc1 visual sample entry (width=1920, height=1080)
        val avc1Payload = ByteArray(78)
        ByteBuffer.wrap(avc1Payload).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(24, 1920.toShort())
            putShort(26, 1080.toShort())
        }
        val avc1 = atom("avc1", avc1Payload)
        val stsdPayload = ByteArray(8 + avc1.size)
        ByteBuffer.wrap(stsdPayload).order(ByteOrder.BIG_ENDIAN).putInt(4, 1)
        avc1.copyInto(stsdPayload, 8)
        val stsd = atom("stsd", stsdPayload)

        // stts: 60 samples x 1000 delta (= 30 fps)
        val sttsPayload = ByteArray(16)
        ByteBuffer.wrap(sttsPayload).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 60)
            putInt(12, 1000)
        }
        val stts = atom("stts", sttsPayload)

        val stbl = atom("stbl", stsd + stts)
        val minf = atom("minf", stbl)
        val mdia = atom("mdia", mdhd + hdlr + minf)
        val trak = atom("trak", tkhd + mdia)
        val moov = atom("moov", mvhd + trak)

        val mdatPayloadLen = (totalLen - ftyp.size - moov.size - 8).coerceAtLeast(64)
        val mdatPayload = ByteArray(mdatPayloadLen) { ((it * 31) and 0xFF).toByte() }
        val mdat = atom("mdat", mdatPayload)
        return ftyp + moov + mdat
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
