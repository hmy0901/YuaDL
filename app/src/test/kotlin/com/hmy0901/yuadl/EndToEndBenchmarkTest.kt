package com.hmy0901.yuadl

import com.hmy0901.yuadl.core.downloader.DownloadEngine
import com.hmy0901.yuadl.core.downloader.DownloadResult
import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import com.hmy0901.yuadl.extractor.douyin.DouyinExtractor
import com.hmy0901.yuadl.extractor.weibo.WeiboExtractor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class EndToEndBenchmarkTest {

    @Test
    fun liveEndToEndExtractSelectDownloadAndVerifyIntegrity() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run E2E benchmark", System.getProperty("yuadl.liveTests") == "true")

        val outDir = File("/data/Antigravity/YuaDL-research/e2e_downloads").apply { mkdirs() }
        val inspector = DefaultMediaInspector()
        val selector = MediaFormatSelector()
        val douyin = DouyinExtractor(mediaInspector = inspector, formatSelector = selector)
        val weibo = WeiboExtractor(mediaInspector = inspector, formatSelector = selector)
        val engine = DownloadEngine(mediaInspector = inspector)

        val cases = listOf(
            "douyin_1080p_6961737553342991651.mp4" to "https://www.douyin.com/video/6961737553342991651",
            "douyin_antidowngrade_6963263655114722595.mp4" to "https://www.douyin.com/video/6963263655114722595",
            "douyin_antidowngrade_6982497745948921092.mp4" to "https://www.douyin.com/video/6982497745948921092",
            "weibo_4k60_5359738250595157.mp4" to "https://weibo.com/0/5359738250595157",
            "weibo_1080p_4797700463137878.mp4" to "https://weibo.com/tv/show/1034:4797699866951785",
            "weibo_480p_4189191225395228.mp4" to "https://m.weibo.cn/status/4189191225395228"
        )

        for ((fileName, url) in cases) {
            val res = if (url.contains("douyin")) douyin.extract(url) else weibo.extract(url)
            assertTrue("Extraction failed for $url: $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.first()
            val best = selector.selectBest(item.formats)!!
            val dest = File(outDir, fileName)
            val dl = engine.downloadFormat(best, dest, tempDir = outDir, verifyIntegrity = true)
            assertTrue("Download/integrity failed for $fileName: $dl", dl is DownloadResult.Completed)
            val completed = dl as DownloadResult.Completed
            val m = completed.verifiedMetadata
            println(
                "[E2E VERIFIED] file=$fileName size=${completed.fileSizeBytes} " +
                    "res=${m.width}x${m.height} fps=${m.fps} vcodec=${m.videoCodec} acodec=${m.audioCodec} " +
                    "vbr=${m.videoBitrateBps} abr=${m.audioBitrateBps} tbr=${m.totalBitrateBps} " +
                    "durMs=${m.durationMs} valid=${m.isIntegrityValid} wm=${best.watermarkStatus}"
            )
            assertTrue("Integrity check failed on $fileName", m.isIntegrityValid)
            assertTrue("File empty on $fileName", completed.fileSizeBytes > 50_000L)
        }
    }
}
