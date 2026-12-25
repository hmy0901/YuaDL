package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

class Mp4HeaderParserTest {

    @Test
    fun detectsMissingOrTruncatedFileAsInvalid() {
        val temp = File.createTempFile("yuadl_invalid_", ".mp4")
        try {
            temp.writeBytes(byteArrayOf(0, 0, 0, 20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()))
            val meta = Mp4HeaderParser.parseLocalFile(temp)
            assertFalse(meta.isIntegrityValid)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun parsesSyntheticHevcHdr10Mp4BoxAccurately() {
        // Construct minimal valid ftyp + moov (mvhd + video trak with hvc1 + colr PQ/BT2020 + stts 60fps + stsz) + mdat
        val colrPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeBytes("nclx")
                writeShort(9)  // BT.2020 primaries
                writeShort(16) // SMPTE ST 2084 (PQ / HDR10)
                writeShort(9)  // BT.2020 NCL matrix
                writeByte(0)
            }
        }.toByteArray()
        val colrBox = box("colr", colrPayload)

        val hvc1Payload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                write(ByteArray(24)) // reserved + data_ref + pre_defined
                writeShort(3840)     // width
                writeShort(2160)     // height
                write(ByteArray(50)) // remaining VisualSampleEntry fields -> 78 bytes before sub-boxes
                write(colrBox)
            }
        }.toByteArray()
        val hvc1Box = box("hvc1", hvc1Payload)

        val stsdPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0) // version + flags
                writeInt(1) // entry_count
                write(hvc1Box)
            }
        }.toByteArray()
        val stsdBox = box("stsd", stsdPayload)

        val sttsPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0)     // version + flags
                writeInt(1)     // entry_count
                writeInt(600)   // 600 samples (10 sec @ 60fps)
                writeInt(1000)  // delta 1000 @ timescale 60000 => 60.0 fps
            }
        }.toByteArray()
        val sttsBox = box("stts", sttsPayload)

        val stszPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0)     // version + flags
                writeInt(25000) // uniform 25,000 bytes/frame => 15,000,000 bytes / 10s = 12 Mbps
                writeInt(600)   // 600 samples
            }
        }.toByteArray()
        val stszBox = box("stsz", stszPayload)

        val stblBox = box("stbl", stsdBox + sttsBox + stszBox)
        val minfBox = box("minf", stblBox)

        val mdhdPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0)      // v0
                writeInt(0)      // creation
                writeInt(0)      // mod
                writeInt(60000)  // timescale
                writeInt(600000) // duration = 10s
                writeInt(0)      // lang + predef
            }
        }.toByteArray()
        val mdhdBox = box("mdhd", mdhdPayload)

        val hdlrPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0)
                writeInt(0)
                writeBytes("vide")
                write(ByteArray(12))
            }
        }.toByteArray()
        val hdlrBox = box("hdlr", hdlrPayload)

        val mdiaBox = box("mdia", mdhdBox + hdlrBox + minfBox)
        val trakBox = box("trak", mdiaBox)

        val mvhdPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0)     // v0
                writeInt(0)
                writeInt(0)
                writeInt(1000)  // timescale
                writeInt(10000) // 10,000 ms
                write(ByteArray(80))
            }
        }.toByteArray()
        val mvhdBox = box("mvhd", mvhdPayload)

        val ftypBox = box("ftyp", "mp42\u0000\u0000\u0000\u0000mp42isom".toByteArray(Charsets.ISO_8859_1))
        val moovBox = box("moov", mvhdBox + trakBox)
        val mdatBox = box("mdat", ByteArray(1024))

        val file = File.createTempFile("yuadl_hevc_hdr10_", ".mp4")
        try {
            file.writeBytes(ftypBox + moovBox + mdatBox)
            val probed = Mp4HeaderParser.parseLocalFile(file)
            assertTrue(probed.isIntegrityValid)
            assertEquals(3840, probed.width)
            assertEquals(2160, probed.height)
            assertEquals(60.0, probed.fps ?: 0.0, 0.01)
            assertEquals(VideoCodec.HEVC, probed.videoCodec)
            assertEquals(DynamicRange.HDR10, probed.dynamicRange)
            assertEquals(10_000L, probed.durationMs)
            assertEquals(12_000_000L, probed.videoBitrateBps)
            assertEquals("mp4", probed.container)
        } finally {
            file.delete()
        }
    }

    @Test
    fun parsesRealResearchSampleMatchesFfprobeIfPresent() {
        val sample = File("/data/Antigravity/YuaDL-research/samples/wb_4797700463137878_1080p_sample.mp4")
        if (!sample.exists()) return
        val probed = Mp4HeaderParser.parseLocalFile(sample)
        assertTrue(probed.isIntegrityValid)
        assertEquals(1920, probed.width)
        assertEquals(1080, probed.height)
        assertEquals(30.0, probed.fps ?: 0.0, 0.1)
        assertEquals(VideoCodec.H264, probed.videoCodec)
        assertEquals(AudioCodec.AAC, probed.audioCodec)
        // Weibo H.264 puts BT.709 in SPS VUI rather than MP4 colr box; pure box parser honestly reports UNKNOWN or SDR
        assertTrue(probed.dynamicRange == DynamicRange.SDR || probed.dynamicRange == DynamicRange.UNKNOWN)
        assertEquals(44100, probed.audioSampleRateHz)
        // ffprobe measured vbr=1,143,297 bps, abr=128,001 bps
        assertTrue("Expected video bitrate ~1.14 Mbps, got ${probed.videoBitrateBps}",
            (probed.videoBitrateBps ?: 0L) in 1_050_000L..1_250_000L)
        assertTrue("Expected audio bitrate ~128 kbps, got ${probed.audioBitrateBps}",
            (probed.audioBitrateBps ?: 0L) in 120_000L..136_000L)
    }

    @Test
    fun detects10BitHevcFromHvcCAndParsesTruncatedMoovGracefully() {
        // Construct hvcC (23 bytes, ISO/IEC 14496-15):
        // byte 16 = chromaFormat, byte 17 = bitDepthLumaMinus8 = 2 (10-bit), byte 18 = bitDepthChromaMinus8 = 2
        val hvccPayload = ByteArray(23)
        hvccPayload[0] = 1 // configurationVersion
        hvccPayload[16] = (0xFC or 1).toByte() // chromaFormat = 1 (4:2:0)
        hvccPayload[17] = (0xF8 or 2).toByte() // bitDepthLumaMinus8 = 2 => 10-bit
        hvccPayload[18] = (0xF8 or 2).toByte() // bitDepthChromaMinus8 = 2 => 10-bit
        val hvccBox = box("hvcC", hvccPayload)

        val hvc1Payload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                write(ByteArray(24))
                writeShort(1440)
                writeShort(2560)
                write(ByteArray(50))
                write(hvccBox)
            }
        }.toByteArray()
        val stsdBox = box("stsd", ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0); writeInt(1); write(box("hvc1", hvc1Payload))
            }
        }.toByteArray())
        val sttsBox = box("stts", ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0); writeInt(1); writeInt(600); writeInt(1000)
            }
        }.toByteArray())
        // Simulate huge stsz truncated at end of bounded buffer
        val fakeLargeStszHeader = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(500_000) // declares 500 KB box
                writeBytes("stsz")
                writeInt(0); writeInt(0); writeInt(100_000)
                write(ByteArray(128)) // truncated!
            }
        }.toByteArray()
        val stblBox = box("stbl", stsdBox + sttsBox + fakeLargeStszHeader)
        val mdhdBox = box("mdhd", ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0); writeInt(0); writeInt(0); writeInt(60000); writeInt(600000); writeInt(0)
            }
        }.toByteArray())
        val hdlrBox = box("hdlr", ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0); writeInt(0); writeBytes("vide"); write(ByteArray(12))
            }
        }.toByteArray())
        val trakBox = box("trak", box("mdia", mdhdBox + hdlrBox + box("minf", stblBox)))
        val mvhdBox = box("mvhd", ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0); writeInt(0); writeInt(0); writeInt(1000); writeInt(10000); write(ByteArray(80))
            }
        }.toByteArray())
        val moovPayload = mvhdBox + trakBox
        // Truncate moov payload before end of fakeLargeStszHeader
        val truncatedMoov = box("moov", moovPayload).copyOf(moovPayload.size - 10)

        val probed = Mp4HeaderParser.parseMoovBox(
            moovBoxBytes = truncatedMoov,
            moovPayloadOffset = 8,
            moovEnd = truncatedMoov.size,
            containerBrand = "isom",
            totalFileSizeBytes = 100_000_000L,
            isPartialBuffer = true
        )
        assertEquals(1440, probed.width)
        assertEquals(2560, probed.height)
        assertEquals(VideoCodec.HEVC, probed.videoCodec)
        assertEquals(10, probed.videoBitDepth)
        assertEquals(60.0, probed.fps ?: 0.0, 0.01)
        assertTrue(probed.isPartialHeaderProbe)
        assertTrue(probed.totalBitrateIsEstimated)
        assertEquals(null, probed.videoBitrateBps)
    }

    @Test
    fun safeDirectUrlPolicyBlocksSensitiveParamsAndAuthHeaders() {
        val safeCdn = com.hmy0901.yuadl.core.model.SafeDirectUrlPolicy.evaluate(
            "https://v26-web.douyinvod.com/abc/video/tos/cn/tos-cn-v-0015/obj/?a=1128&x-expires=1798300000",
            mapOf("User-Agent" to "Mozilla/5.0")
        )
        assertTrue(safeCdn.isSafe)
        assertTrue(safeCdn.isShortLived)

        val withCookieHeader = com.hmy0901.yuadl.core.model.SafeDirectUrlPolicy.evaluate(
            "https://f.video.weibocdn.com/o0/test.mp4",
            mapOf("Cookie" to "SUB=secret")
        )
        assertFalse(withCookieHeader.isSafe)

        val withTokenParam = com.hmy0901.yuadl.core.model.SafeDirectUrlPolicy.evaluate(
            "https://cdn.example/video.mp4?access_token=secret123"
        )
        assertFalse(withTokenParam.isSafe)

        val withUserInfo = com.hmy0901.yuadl.core.model.SafeDirectUrlPolicy.evaluate(
            "https://user:pass@cdn.example/video.mp4"
        )
        assertFalse(withUserInfo.isSafe)
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        DataOutputStream(out).apply {
            writeInt(8 + payload.size)
            writeBytes(type)
            write(payload)
        }
        return out.toByteArray()
    }
}
