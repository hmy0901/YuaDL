package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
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
        // Minimal valid PNG with IHDR (1920x1080) + IEND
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

            // Truncated PNG (missing IEND) must fail integrity
            val truncPng = File(tmpDir, "trunc.png").apply { writeBytes(png.copyOf(32)) }
            assertFalse(ImageHeaderParser.parseImageFile(truncPng).isIntegrityValid)

            // Minimal valid GIF89a (540x960)
            val gif = byteArrayOf(
                'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
                '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
                0x1C, 0x02, // 540 LE
                0xC0.toByte(), 0x03, // 960 LE
                0x00, 0x00, 0x00, 0x3B
            )
            val parsedGif = ImageHeaderParser.parseImageBytes(gif)
            assertTrue(parsedGif.isIntegrityValid)
            assertTrue(parsedGif.isAnimated)
            assertEquals(540, parsedGif.width)
            assertEquals(960, parsedGif.height)

            // Minimal WebP VP8X (3238x2160)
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

            // Minimal JPEG SOF0 (2158x1440) + EOI
            val jpeg = buildMinimalJpeg(2158, 1440)
            val jpgFile = File(tmpDir, "ok.jpg").apply { writeBytes(jpeg) }
            val parsedJpg = ImageHeaderParser.parseImageFile(jpgFile)
            assertTrue(parsedJpg.isIntegrityValid)
            assertEquals("jpeg", parsedJpg.format)
            assertEquals(2158, parsedJpg.width)
            assertEquals(1440, parsedJpg.height)

            // HTML error response must be rejected
            val htmlFile = File(tmpDir, "err.jpg").apply { writeText("<!DOCTYPE html><html><body>403 Forbidden</body></html>") }
            assertFalse(ImageHeaderParser.parseImageFile(htmlFile).isIntegrityValid)
            assertFalse(ImageHeaderParser.inspectAudioFile(htmlFile).isIntegrityValid)

            // Minimal MP3 with ID3 header must pass audio inspection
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
    fun slideshowPlannerPreservesAspectRatioAligns16AndHandlesMusicPolicies() {
        val mixedDims = listOf(
            PhotoDimension(3238, 2160), // 3:2 landscape
            PhotoDimension(1440, 2160), // 2:3 portrait
            PhotoDimension(1080, 1080), // 1:1 square
            PhotoDimension(2564, 1440)  // 16:9 wide
        )

        // Policy 1: Match photos total (4 * 3s = 12s), music is shorter (5s -> loop 3 times, trim at 12s)
        val planLoop = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(secondsPerPhoto = 3.0, musicPolicy = MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP),
            audioDurationMs = 5_000L
        )
        assertEquals(0, planLoop.canvasWidth % 16)
        assertEquals(0, planLoop.canvasHeight % 16)
        assertTrue(minOf(planLoop.canvasWidth, planLoop.canvasHeight) <= 1088)
        assertTrue(maxOf(planLoop.canvasWidth, planLoop.canvasHeight) <= 1920)
        assertEquals(12_000L, planLoop.totalDurationMs)
        assertTrue(planLoop.includeAudio)
        assertEquals(12_000L, planLoop.audioTrimMs)
        assertEquals(3, planLoop.audioLoopCount)
        assertEquals(4, planLoop.segments.size)

        // Every photo must fit inside canvas WITHOUT cropping and preserving original aspect ratio!
        planLoop.segments.forEachIndexed { i, seg ->
            val src = mixedDims[i]
            assertTrue("Rect left >= 0", seg.destRect.left >= 0)
            assertTrue("Rect top >= 0", seg.destRect.top >= 0)
            assertTrue("Rect right <= canvasW", seg.destRect.right <= planLoop.canvasWidth)
            assertTrue("Rect bottom <= canvasH", seg.destRect.bottom <= planLoop.canvasHeight)
            assertTrue(
                "Aspect ratio preserved for ${src.width}x${src.height} -> ${seg.destRect}",
                SlideshowPlanCalculator.aspectRatioPreserved(src.width, src.height, seg.destRect)
            )
        }

        // Policy 2: Match music duration (20s / 4 photos = 5s each)
        val planFitMusic = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.MATCH_MUSIC_DURATION),
            audioDurationMs = 20_000L
        )
        assertEquals(20_000L, planFitMusic.totalDurationMs)
        assertEquals(5.0, planFitMusic.effectiveSecondsPerPhoto, 0.01)

        // Policy 3: Silent
        val planSilent = SlideshowPlanCalculator.buildPlan(
            photoDimensions = mixedDims,
            options = SlideshowComposeOptions(secondsPerPhoto = 2.0, musicPolicy = MusicLengthPolicy.NO_AUDIO),
            audioDurationMs = 57_000L
        )
        assertFalse(planSilent.includeAudio)
        assertEquals(8_000L, planSilent.totalDurationMs)

        // OOM downsampling guard for 30MP Weibo photo (4805x6407 -> 1080x1440 canvas)
        val sampleSize = SlideshowPlanCalculator.computeInSampleSize(4805, 6407, 1080, 1440)
        assertEquals(4, sampleSize)

        // BT.601 RGBA -> I420 sanity (pure black -> Y=16, U=128, V=128; pure white -> Y=235, U=128, V=128)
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

    private fun buildMinimalPng(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteBuffer.allocate(25).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(13)
            put("IHDR".toByteArray())
            putInt(width)
            putInt(height)
            put(8); put(2); put(0); put(0); put(0)
            putInt(0) // dummy CRC
        }.array()
        out.write(ihdr)
        out.write(byteArrayOf(0, 0, 0, 0, 'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), 0, 0, 0, 0))
        return out.toByteArray()
    }

    private fun buildMinimalJpeg(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08)) // SOF0, len=11, 8-bit
        out.write(byteArrayOf(((height shr 8) and 0xFF).toByte(), (height and 0xFF).toByte()))
        out.write(byteArrayOf(((width shr 8) and 0xFF).toByte(), (width and 0xFF).toByte()))
        out.write(byteArrayOf(0x03, 0x01, 0x11, 0x00))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
        return out.toByteArray()
    }
}
