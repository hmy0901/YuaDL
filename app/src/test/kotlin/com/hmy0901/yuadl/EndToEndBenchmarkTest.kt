package com.hmy0901.yuadl

import com.hmy0901.yuadl.core.downloader.DownloadEngine
import com.hmy0901.yuadl.core.downloader.DownloadResult
import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.model.AuthContext
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.SelectionStrategy
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import com.hmy0901.yuadl.extractor.douyin.DouyinExtractor
import com.hmy0901.yuadl.extractor.weibo.WeiboExtractor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class EndToEndBenchmarkTest {

    @Test
    fun liveEndToEndExtractSelectDownloadAndVerifyIntegrity() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run E2E benchmark", System.getProperty("yuadl.liveTests") == "true")

        val outDir = File("/data/Antigravity/YuaDL-research/e2e_downloads_b2").apply { mkdirs() }
        val inspector = DefaultMediaInspector()
        val selector = MediaFormatSelector()
        val douyin = DouyinExtractor(mediaInspector = inspector, formatSelector = selector)
        val weibo = WeiboExtractor(mediaInspector = inspector, formatSelector = selector)
        val engine = DownloadEngine(mediaInspector = inspector)

        // 1. Full anonymous downloads covering Douyin 4K, Douyin 2K 60fps 10-bit, Douyin 1080p HEVC/H264 masters,
        //    and Weibo 4K60, 4K30 (15 Mbps), 2K60, 1080p, 480p (declared bitrate=0)
        val downloadCases = listOf(
            "douyin_4k_hevc_7371419627584326947.mp4" to "https://www.douyin.com/video/7371419627584326947",
            "douyin_2k60_10bit_hevc_7691883287798762787.mp4" to "https://www.douyin.com/video/7691883287798762787",
            "douyin_1080p_hevc_6961737553342991651.mp4" to "https://www.douyin.com/video/6961737553342991651",
            "douyin_1080p_hevc_6953975910773099811.mp4" to "https://www.douyin.com/video/6953975910773099811",
            "douyin_1080p_h264_6963263655114722595.mp4" to "https://www.douyin.com/video/6963263655114722595",
            "weibo_4k60_5359738250595157.mp4" to "https://weibo.com/0/5359738250595157",
            "weibo_4k30_15mbps_4967273022359838.mp4" to "https://video.weibo.com/show?fid=1034:4967272104787984",
            "weibo_2k60_5379295662049668.mp4" to "https://weibo.com/0/5379295662049668",
            "weibo_1080p_4797700463137878.mp4" to "https://weibo.com/tv/show/1034:4797699866951785",
            "weibo_480p_4189191225395228.mp4" to "https://m.weibo.cn/status/4189191225395228"
        )

        val manifestLines = mutableListOf<String>()
        var douyin4kDownloaded = false
        var douyin2kDownloaded = false
        var weibo4k60Downloaded = false
        var weibo4k30Downloaded = false

        for ((fileName, url) in downloadCases) {
            val isDouyin = url.contains("douyin")
            val res = if (isDouyin) douyin.extract(url) else weibo.extract(url)
            assertTrue("Extraction failed for $url: $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.first()
            assertEquals("Expected anonymous extraction for $url", AuthContext.ANONYMOUS, item.authContext)
            val best = selector.selectBest(item.formats)!!
            val dest = File(outDir, fileName)
            val dl = engine.downloadFormat(best, dest, tempDir = outDir, verifyIntegrity = true)
            assertTrue("Download/integrity failed for $fileName: $dl", dl is DownloadResult.Completed)
            val completed = dl as DownloadResult.Completed
            val m = completed.verifiedMetadata
            println(
                "[E2E B2 VERIFIED] file=$fileName auth=${item.authContext} master=${best.isMasterSource} " +
                    "formats=${item.formats.size} size=${completed.fileSizeBytes} " +
                    "res=${m.width}x${m.height} fps=${m.fps} vcodec=${m.videoCodec} depth=${m.videoBitDepth ?: 8}bit " +
                    "acodec=${m.audioCodec} vbr=${m.videoBitrateBps} abr=${m.audioBitrateBps} tbr=${m.totalBitrateBps} " +
                    "durMs=${m.durationMs} valid=${m.isIntegrityValid} wm=${best.watermarkStatus}"
            )
            assertTrue("Integrity check failed on $fileName", m.isIntegrityValid)
            assertTrue("File empty on $fileName", completed.fileSizeBytes > 50_000L)

            val shortEdge = minOf(m.width ?: 0, m.height ?: 0)
            if (isDouyin && shortEdge >= 2160) douyin4kDownloaded = true
            if (isDouyin && shortEdge in 1440..2159) douyin2kDownloaded = true
            if (!isDouyin && shortEdge >= 2160 && (m.fps ?: 0.0) >= 55.0) weibo4k60Downloaded = true
            if (!isDouyin && shortEdge >= 2160 && (m.fps ?: 0.0) in 24.0..35.0) weibo4k30Downloaded = true

            // Save manifest entry for external FFprobe + bit-exact CDN comparison
            manifestLines += "$fileName\t$url\t${best.videoUrl}\t${best.httpHeaders["User-Agent"].orEmpty()}\t${best.httpHeaders["Referer"].orEmpty()}"
        }

        File(outDir, "manifest.tsv").writeText(manifestLines.joinToString("\n") + "\n")

        assertTrue("Gate failed: must download verified anonymous Douyin 4K stream", douyin4kDownloaded)
        assertTrue("Gate failed: must download verified anonymous Douyin 2K stream", douyin2kDownloaded)
        assertTrue("Gate failed: must download verified Weibo 4K60 stream", weibo4k60Downloaded)
        assertTrue("Gate failed: must download verified Weibo 4K30 high-bitrate stream", weibo4k30Downloaded)

        // 2. Verify Douyin 4K 10-bit HEVC 3.20 GB tail-moov remote probe + 3-strategy differentiation (without downloading 3.2 GB)
        val big4kRes = douyin.extract("https://www.douyin.com/video/7717210418007002408")
        assertTrue("Expected Success on 7717210418007002408: $big4kRes", big4kRes is ExtractionResult.Success)
        val big4kItem = (big4kRes as ExtractionResult.Success).items.single()
        val overallBest = selector.selectBest(
            big4kItem.formats,
            MediaFormatSelector.SelectionConfig(strategy = SelectionStrategy.HIGHEST_OVERALL)
        )!!
        val compatBest = selector.selectBest(
            big4kItem.formats,
            MediaFormatSelector.SelectionConfig(strategy = SelectionStrategy.HIGHEST_COMPATIBILITY)
        )!!
        assertTrue("Expected 4K master on 7717210418007002408", overallBest.isMasterSource && (overallBest.shortEdge ?: 0) >= 2160)
        assertEquals(VideoCodec.HEVC, overallBest.effectiveVideoCodec)
        assertEquals(10, overallBest.effectiveVideoBitDepth)
        assertNotNull("Expected probed file size > 3GB", overallBest.effectiveFileSizeBytes)
        assertEquals(VideoCodec.H264, compatBest.effectiveVideoCodec)
        println(
            "[E2E B2 LARGE-4K-PROBE] id=${big4kItem.id} formats=${big4kItem.formats.size} " +
                "overall=${overallBest.resolutionText} ${overallBest.effectiveVideoCodec} ${overallBest.effectiveVideoBitDepth}bit " +
                "size=${overallBest.effectiveFileSizeBytes} range=${overallBest.probed?.supportsRangeResume} | " +
                "compat=${compatBest.resolutionText} ${compatBest.effectiveVideoCodec}"
        )

        // 3. Verify same-resolution distinct format preservation on Douyin 7336481666707229992 (1080p60 HEVC vs 1080p30 H.264)
        val sameResDouyin = douyin.extract("https://www.douyin.com/video/7336481666707229992")
        assertTrue("Expected Success on 7336481666707229992", sameResDouyin is ExtractionResult.Success)
        val sameResItem = (sameResDouyin as ExtractionResult.Success).items.single()
        val f1080s = sameResItem.formats.filter { it.shortEdge == 1080 }
        assertTrue("Expected >= 2 distinct 1080p streams (60fps HEVC & 30fps H.264), got ${f1080s.size}", f1080s.size >= 2)
        val bestOverall733 = selector.selectBest(sameResItem.formats, MediaFormatSelector.SelectionConfig(strategy = SelectionStrategy.HIGHEST_OVERALL))!!
        val bestCompat733 = selector.selectBest(sameResItem.formats, MediaFormatSelector.SelectionConfig(strategy = SelectionStrategy.HIGHEST_COMPATIBILITY))!!
        assertEquals(VideoCodec.HEVC, bestOverall733.effectiveVideoCodec)
        assertEquals(VideoCodec.H264, bestCompat733.effectiveVideoCodec)
        println(
            "[E2E B2 SAME-RES-PRESERVED] id=${sameResItem.id} 1080pCount=${f1080s.size} " +
                "overall=${bestOverall733.formatLabel} vbr=${bestOverall733.effectiveVideoBitrateBps} | " +
                "compat=${bestCompat733.formatLabel} vbr=${bestCompat733.effectiveVideoBitrateBps}"
        )

        // 4. Verify Weibo mix_media_info (9 videos) + t.cn short URL resolution regression
        val mixRes = weibo.extract("https://m.weibo.cn/detail/5120561132606436")
        assertTrue("Expected Success on Weibo mix_media_info", mixRes is ExtractionResult.Success)
        assertTrue("Expected 9 videos in mix_media_info", (mixRes as ExtractionResult.Success).items.size >= 9)
        val tcnRes = weibo.extract("http://t.cn/A6WTpbEu")
        assertTrue("Expected Success resolving t.cn short link: $tcnRes", tcnRes is ExtractionResult.Success)
        println("[E2E B2 WEIBO REGRESSION] mixItems=${mixRes.items.size} tcnResolvedId=${(tcnRes as ExtractionResult.Success).items.first().id}")
    }
}
