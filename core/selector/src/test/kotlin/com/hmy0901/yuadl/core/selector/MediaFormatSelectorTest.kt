package com.hmy0901.yuadl.core.selector

import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFormatSelectorTest {
    private val selector = MediaFormatSelector()

    @Test
    fun prefersWatermarkFreeOverHigherBitrateWatermarked() {
        val wm = MediaFormat(
            id = "wm",
            formatLabel = "1080p WM",
            videoUrl = "https://cdn/wm.mp4",
            watermarkStatus = WatermarkStatus.HAS_WATERMARK,
            declared = DeclaredMediaMetadata(1920, 1080, 30.0, VideoCodec.H264, totalBitrateBps = 5_000_000)
        )
        val clean = MediaFormat(
            id = "clean",
            formatLabel = "1080p Clean",
            videoUrl = "https://cdn/clean.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(1920, 1080, 30.0, VideoCodec.H264, totalBitrateBps = 2_500_000)
        )
        val best = selector.selectBest(listOf(wm, clean))
        assertEquals("clean", best?.id)
        assertTrue(best?.isRecommended == true)
    }

    @Test
    fun comparesHevcAgainstH264ByCodecEfficiencyNotRawBitrateOnly() {
        // 1080p HEVC at 3.2 Mbps has higher effective quality than 1080p H.264 at 3.6 Mbps
        val h264 = MediaFormat(
            id = "h264",
            formatLabel = "1080p H264",
            videoUrl = "https://cdn/h264.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(1920, 1080, 30.0, VideoCodec.H264, totalBitrateBps = 3_600_000)
        )
        val hevc = MediaFormat(
            id = "hevc",
            formatLabel = "1080p HEVC",
            videoUrl = "https://cdn/hevc.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(1920, 1080, 30.0, VideoCodec.HEVC, totalBitrateBps = 3_200_000)
        )
        val bestAuto = selector.selectBest(listOf(h264, hevc))
        assertEquals("hevc", bestAuto?.id)

        // When user explicitly prefers H.264 compatibility, H.264 wins
        val bestCompat = selector.selectBest(
            listOf(h264, hevc),
            MediaFormatSelector.SelectionConfig(codecPreference = CodecPreference.PREFER_H264_COMPATIBLE)
        )
        assertEquals("h264", bestCompat?.id)
    }

    @Test
    fun prefers4k60HdrOver4k30SdrAnd1080p() {
        val f1080 = MediaFormat(
            id = "1080p",
            formatLabel = "1080p",
            videoUrl = "https://cdn/1080.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(1920, 1080, 30.0, VideoCodec.H264, totalBitrateBps = 4_000_000, dynamicRange = DynamicRange.SDR)
        )
        val f4k30 = MediaFormat(
            id = "4k30",
            formatLabel = "4K30",
            videoUrl = "https://cdn/4k30.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(3840, 2160, 30.0, VideoCodec.HEVC, totalBitrateBps = 12_000_000, dynamicRange = DynamicRange.SDR)
        )
        val f4k60Hdr = MediaFormat(
            id = "4k60hdr",
            formatLabel = "4K60 HDR10",
            videoUrl = "https://cdn/4k60hdr.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(3840, 2160, 60.0, VideoCodec.HEVC, totalBitrateBps = 14_000_000, dynamicRange = DynamicRange.HDR10)
        )
        val ranked = selector.rankFormats(listOf(f1080, f4k30, f4k60Hdr))
        assertEquals(listOf("4k60hdr", "4k30", "1080p"), ranked.map { it.id })
    }

    @Test
    fun detectsDouyinSilent576pDowngradeUsingProbedMetadata() {
        val fake1080DowngradedTo576 = MediaFormat(
            id = "dy_play_1080p",
            formatLabel = "Douyin play_1080p",
            videoUrl = "https://cdn/576.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            probed = ProbedMediaMetadata(width = 576, height = 1024, fps = 30.0, videoCodec = VideoCodec.H264, totalBitrateBps = 1_666_336, audioBitrateBps = 128_000)
        )
        val real720 = MediaFormat(
            id = "dy_play_720p",
            formatLabel = "Douyin play_720p",
            videoUrl = "https://cdn/720.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            probed = ProbedMediaMetadata(width = 720, height = 1280, fps = 30.0, videoCodec = VideoCodec.H264, totalBitrateBps = 1_852_595, audioBitrateBps = 128_000)
        )
        val best = selector.selectBest(listOf(fake1080DowngradedTo576, real720))
        assertEquals("dy_play_720p", best?.id)
    }

    @Test
    fun respectsManualOverrideAndQualityCap() {
        val f4k = MediaFormat(
            id = "4k",
            formatLabel = "4K",
            videoUrl = "https://cdn/4k.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(3840, 2160, 30.0, VideoCodec.H264, totalBitrateBps = 15_000_000)
        )
        val f1080 = MediaFormat(
            id = "1080p",
            formatLabel = "1080p",
            videoUrl = "https://cdn/1080.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            declared = DeclaredMediaMetadata(1920, 1080, 30.0, VideoCodec.H264, totalBitrateBps = 4_000_000)
        )
        val capped = selector.selectBest(
            listOf(f4k, f1080),
            MediaFormatSelector.SelectionConfig(qualityPreference = QualityPreference.FHD_1080P)
        )
        assertEquals("1080p", capped?.id)

        val manual = selector.selectBest(listOf(f4k, f1080), manualFormatId = "1080p")
        assertEquals("1080p", manual?.id)
    }

    @Test
    fun supportsThreeSelectionStrategiesOnSameFormatPool() {
        val hevc10Bit2k60 = MediaFormat(
            id = "2k60_hevc10",
            formatLabel = "2K 60fps HEVC 10-bit",
            videoUrl = "https://cdn/2k60_hevc.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            probed = ProbedMediaMetadata(
                width = 1440,
                height = 2560,
                fps = 60.0,
                videoCodec = VideoCodec.HEVC,
                videoBitDepth = 10,
                videoBitrateBps = 22_000_000L,
                audioBitrateBps = 192_000L,
                container = "mp4"
            )
        )
        val highBitrate1080H264 = MediaFormat(
            id = "1080_h264_highbr",
            formatLabel = "1080p 60fps H.264 High Bitrate",
            videoUrl = "https://cdn/1080_h264.mp4",
            watermarkStatus = WatermarkStatus.NO_WATERMARK,
            probed = ProbedMediaMetadata(
                width = 1080,
                height = 1920,
                fps = 60.0,
                videoCodec = VideoCodec.H264,
                videoBitDepth = 8,
                videoBitrateBps = 35_000_000L,
                audioBitrateBps = 192_000L,
                container = "mp4"
            )
        )
        val formats = listOf(hevc10Bit2k60, highBitrate1080H264)

        val overall = selector.selectBest(
            formats,
            MediaFormatSelector.SelectionConfig(strategy = com.hmy0901.yuadl.core.model.SelectionStrategy.HIGHEST_OVERALL)
        )
        assertEquals("2k60_hevc10", overall?.id)

        val highestVideoBr = selector.selectBest(
            formats,
            MediaFormatSelector.SelectionConfig(strategy = com.hmy0901.yuadl.core.model.SelectionStrategy.HIGHEST_VIDEO_BITRATE)
        )
        assertEquals("1080_h264_highbr", highestVideoBr?.id)

        val compatibility = selector.selectBest(
            formats,
            MediaFormatSelector.SelectionConfig(strategy = com.hmy0901.yuadl.core.model.SelectionStrategy.HIGHEST_COMPATIBILITY)
        )
        assertEquals("1080_h264_highbr", compatibility?.id)
    }
}
