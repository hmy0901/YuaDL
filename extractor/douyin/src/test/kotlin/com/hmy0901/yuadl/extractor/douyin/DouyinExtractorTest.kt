package com.hmy0901.yuadl.extractor.douyin

import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.core.network.InMemoryCookieProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DouyinExtractorTest {

    @Test
    fun rejectsTikTokUrlExplicitly() = runBlocking {
        val extractor = DouyinExtractor(enableRemoteHeaderProbe = false)
        val result = extractor.extract("Check out https://www.tiktok.com/@user/video/7170520270497680683")
        assertTrue(result is ExtractionResult.Failure)
        val err = (result as ExtractionResult.Failure).error
        assertTrue(err is ExtractorError.UnsupportedUrl)
    }

    @Test
    fun extractsAwemeIdFromMultipleDouyinUrlFormats() {
        assertEquals("7336481666707229992", DouyinExtractor.extractAwemeId("https://www.douyin.com/video/7336481666707229992"))
        assertEquals("7336481666707229992", DouyinExtractor.extractAwemeId("https://www.iesdouyin.com/share/video/7336481666707229992/"))
        assertEquals("7336481666707229992", DouyinExtractor.extractAwemeId("https://www.douyin.com/discover?modal_id=7336481666707229992"))
    }

    @Test
    fun authenticatedWebDetailParses4kHevcAndFiltersAudioOnlyTracks() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/aweme/v1/web/aweme/detail/") == true) {
                    val body = """
                        {
                          "aweme_detail": {
                            "desc": "4K HEVC Test Video",
                            "create_time": 1730000000,
                            "author": {"nickname": "CreatorA", "uid": "12345"},
                            "video": {
                              "duration": 30000,
                              "width": 2160,
                              "height": 3840,
                              "cover": {"url_list": ["https://cdn.example/cover.jpg"]},
                              "bit_rate": [
                                {
                                  "gear_name": "audio_only_track",
                                  "bit_rate": 128000,
                                  "play_addr": {"width": 0, "height": 0, "url_key": "aud1", "url_list": ["https://cdn.example/audio.m4a"]}
                                },
                                {
                                  "gear_name": "normal_1080_0",
                                  "bit_rate": 4500000,
                                  "FPS": 30,
                                  "is_h265": 0,
                                  "play_addr": {"width": 1080, "height": 1920, "data_size": 16000000, "url_key": "v1080", "url_list": ["https://cdn.example/1080.mp4"]}
                                },
                                {
                                  "gear_name": "hevc_4k_60",
                                  "bit_rate": 14000000,
                                  "FPS": 60,
                                  "is_h265": 1,
                                  "HDR_type": "1",
                                  "play_addr": {"width": 2160, "height": 3840, "data_size": 52000000, "url_key": "v4k", "url_list": ["https://cdn.example/4k_hevc.mp4"]}
                                }
                              ]
                            }
                          }
                        }
                    """.trimIndent()
                    return MockResponse().setResponseCode(200).setBody(body)
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val cookies = InMemoryCookieProvider().apply { saveCookieHeader(Platform.DOUYIN, "sessionid=test_user_cookie") }
            val base = server.url("").toString().trimEnd('/')
            val extractor = DouyinExtractor(
                cookieProvider = cookies,
                enableRemoteHeaderProbe = false,
                webDetailBaseUrl = base,
                sharePageBaseUrl = base,
                playApiBaseUrl = base
            )
            val result = extractor.extract("https://www.douyin.com/video/7336481666707229992")
            assertTrue(result is ExtractionResult.Success)
            val item = (result as ExtractionResult.Success).items.single()
            assertEquals("4K HEVC Test Video", item.title)
            // Audio-only width=0 entry must be filtered out
            assertEquals(2, item.formats.size)
            val top = item.formats.first()
            assertEquals(2160, top.effectiveWidth)
            assertEquals(3840, top.effectiveHeight)
            assertEquals(VideoCodec.HEVC, top.effectiveVideoCodec)
            assertEquals(60.0, top.effectiveFps ?: 0.0, 0.01)
            assertEquals(DynamicRange.HDR10, top.effectiveDynamicRange)
            assertEquals(WatermarkStatus.NO_WATERMARK, top.watermarkStatus)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sharePageProbingCatchesSilent576pDowngrade() = runBlocking {
        val server = MockWebServer()
        val base = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/share/video/6963263655114722595") -> {
                        val html = """
                            <html><script>window._ROUTER_DATA = {"loaderData":{"video_(id)/page":{"videoInfoRes":{"item_list":[{"desc":"Downgrade Guard Test","author":{"nickname":"Tester","uid":"9"},"video":{"width":1080,"height":1920,"duration":15115,"play_addr":{"uri":"vid123","url_list":["$base/aweme/v1/playwm/?video_id=vid123&ratio=720p&line=0"]}}}]}}}}</script></html>
                        """.trimIndent()
                        MockResponse().setResponseCode(200).setBody(html)
                    }
                    path.contains("ratio=1080p") -> MockResponse().setResponseCode(302).addHeader("Location", "$base/video/tos/downgraded_576")
                    path.contains("ratio=720p") -> MockResponse().setResponseCode(302).addHeader("Location", "$base/video/tos/clean_720")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val fakeInspector = object : MediaInspector {
            override suspend fun probeRemoteMp4(url: String, headers: Map<String, String>, maxMoovFetchBytes: Long): ProbedMediaMetadata? {
                return if (url.contains("downgraded_576")) {
                    ProbedMediaMetadata(width = 576, height = 1024, fps = 30.0, videoCodec = VideoCodec.H264, totalBitrateBps = 1_660_000, durationMs = 15_070)
                } else {
                    ProbedMediaMetadata(width = 720, height = 1280, fps = 30.0, videoCodec = VideoCodec.H264, totalBitrateBps = 1_850_000, durationMs = 15_070)
                }
            }
            override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
        }

        try {
            val extractor = DouyinExtractor(
                mediaInspector = fakeInspector,
                enableRemoteHeaderProbe = true,
                webDetailBaseUrl = base,
                sharePageBaseUrl = base,
                playApiBaseUrl = base
            )
            val result = extractor.extract("https://www.douyin.com/video/6963263655114722595")
            assertTrue(result is ExtractionResult.Success)
            val item = (result as ExtractionResult.Success).items.single()
            assertEquals(2, item.formats.size)
            val best = item.formats.first()
            // Must select the probed 720x1280 stream, NOT the silently downgraded 576x1024 play_1080p stream!
            assertEquals(720, best.effectiveWidth)
            assertEquals(1280, best.effectiveHeight)
            assertEquals(WatermarkStatus.NO_WATERMARK, best.watermarkStatus)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun liveDouyinExtractionFiveVideos() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = DouyinExtractor()
        val testUrls = listOf(
            "https://www.douyin.com/video/7336481666707229992",
            "https://www.douyin.com/video/6961737553342991651",
            "https://www.douyin.com/video/6982497745948921092",
            "https://www.douyin.com/video/6953975910773099811",
            "https://www.douyin.com/video/6963263655114722595"
        )
        for (url in testUrls) {
            val res = extractor.extract(url)
            assertTrue("Expected Success for $url, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.first()
            assertTrue("No formats for $url", item.formats.isNotEmpty())
            val best = item.formats.first()
            assertNotNull("Expected probed metadata for $url", best.probed)
            assertTrue("Best format shortEdge should be >= 720 for $url, got ${best.resolutionText}", (best.shortEdge ?: 0) >= 720)
            println("[LIVE DOUYIN] id=${item.id} title=${item.title.take(30)} best=${best.resolutionText} ${best.effectiveFps}fps ${best.effectiveVideoCodec} br=${best.effectiveTotalBitrateBps} wm=${best.watermarkStatus} formats=${item.formats.size}")
        }
    }
}
