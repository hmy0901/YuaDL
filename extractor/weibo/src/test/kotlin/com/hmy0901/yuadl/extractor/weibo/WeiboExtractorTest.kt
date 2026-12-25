package com.hmy0901.yuadl.extractor.weibo

import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class WeiboExtractorTest {

    @Test
    fun parsesAllSupportedWeiboUrlPatterns() {
        assertEquals("N4xlMvjhI", WeiboExtractor.extractStatusId("https://weibo.com/7827771738/N4xlMvjhI"))
        assertEquals("4189191225395228", WeiboExtractor.extractStatusId("https://m.weibo.cn/status/4189191225395228"))
        assertEquals("5120561132606436", WeiboExtractor.extractStatusId("https://m.weibo.cn/detail/5120561132606436"))
        assertEquals("4967273022359838", WeiboExtractor.extractStatusId("https://weibo.com/u/7610808848?tabtype=newVideo&layerid=4967273022359838"))
        assertEquals("1034:4797699866951785", WeiboExtractor.extractVideoOid("https://weibo.com/tv/show/1034:4797699866951785?from=old_pc"))
        assertEquals("1034:4967272104787984", WeiboExtractor.extractVideoOid("https://video.weibo.com/show?fid=1034:4967272104787984"))
    }

    @Test
    fun parses4k60PlaybackListFiltersScrubberAndSubtitlesAndPreservesBps() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/ajax/statuses/show") == true) {
                    val body = """
                        {
                          "ok": 1,
                          "idstr": "5359738250595157",
                          "mblogid": "Test4K60",
                          "text_raw": "4K60 test video",
                          "user": {"idstr": "7610808848", "screen_name": "StudioTest"},
                          "page_info": {
                            "page_pic": "https://wx1.sinaimg.cn/test.jpg",
                            "media_info": {
                              "video_title": "4K 60fps Showcase",
                              "duration": 21.0,
                              "playback_list": [
                                {
                                  "play_info": {
                                    "type": 1,
                                    "mime": "video/mp4",
                                    "label": "mp4_2160p60",
                                    "url": "https://f.video.weibocdn.com/4k60.mp4",
                                    "width": 3840,
                                    "height": 2160,
                                    "fps": 60,
                                    "video_codecs": "avc1.640034",
                                    "audio_codecs": "mp4a.40.5",
                                    "bitrate": 10603694,
                                    "size": 27976532,
                                    "watermark": "none",
                                    "color_transfer": "bt709"
                                  }
                                },
                                {
                                  "play_info": {
                                    "type": 1,
                                    "mime": "video/mp4",
                                    "label": "mp4_1080p",
                                    "url": "https://f.video.weibocdn.com/1080p.mp4",
                                    "width": 1920,
                                    "height": 1080,
                                    "fps": 30,
                                    "video_codecs": "avc1.640032",
                                    "audio_codecs": "mp4a.40.5",
                                    "bitrate": 2100000,
                                    "size": 5479223,
                                    "watermark": "none",
                                    "color_transfer": "bt709"
                                  }
                                },
                                {
                                  "play_info": {
                                    "type": 3,
                                    "mime": "image/jpeg",
                                    "label": "scrubber_hd",
                                    "url": "https://f.video.weibocdn.com/scrubber.jpg",
                                    "width": 320,
                                    "height": 180
                                  }
                                },
                                {
                                  "play_info": {
                                    "type": 4,
                                    "mime": "application/x-subrip",
                                    "label": "zh_media_subtitle",
                                    "url": "https://f.video.weibocdn.com/sub.srt"
                                  }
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
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(
                enableRemoteHeaderProbe = false,
                weiboBaseUrl = base,
                passportBaseUrl = base
            )
            val res = extractor.extract("https://weibo.com/7610808848/Test4K60")
            assertTrue(res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals("4K 60fps Showcase", item.title)
            // Scrubber and subtitle entries must be excluded
            assertEquals(2, item.formats.size)
            val top = item.formats.first()
            assertEquals(3840, top.effectiveWidth)
            assertEquals(2160, top.effectiveHeight)
            assertEquals(60.0, top.effectiveFps ?: 0.0, 0.01)
            assertEquals(10_603_694L, top.effectiveTotalBitrateBps)
            assertEquals(VideoCodec.H264, top.effectiveVideoCodec)
            assertEquals(WatermarkStatus.NO_WATERMARK, top.watermarkStatus)
            assertEquals(DynamicRange.SDR, top.effectiveDynamicRange)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun reportsLoginRequiredClearlyOnAuthError() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setResponseCode(200).setBody("""{"ok": 0, "msg": "请登录后查看该内容"}""")
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(enableRemoteHeaderProbe = false, weiboBaseUrl = base, passportBaseUrl = base)
            val res = extractor.extract("https://weibo.com/123456/PrivatePost")
            assertTrue(res is ExtractionResult.Failure)
            assertTrue((res as ExtractionResult.Failure).error is ExtractorError.LoginRequired)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun liveWeiboExtractionFivePlusVideosIncluding4k60AndMixMedia() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = WeiboExtractor()
        val cases = listOf(
            "https://weibo.com/0/5359738250595157",                           // 4K 60fps
            "https://video.weibo.com/show?fid=1034:4967272104787984",         // 4K 30fps via OID
            "https://weibo.com/0/5379295662049668",                           // 2K 60fps
            "https://weibo.com/tv/show/1034:4797699866951785",                // 1080p 30fps via TV OID
            "https://m.weibo.cn/status/4189191225395228",                     // 480p with declared bitrate=0 -> probed!
            "https://m.weibo.cn/detail/5120561132606436"                      // 9-video mix_media post
        )
        for (url in cases) {
            val res = extractor.extract(url)
            assertTrue("Expected Success for $url, got $res", res is ExtractionResult.Success)
            val items = (res as ExtractionResult.Success).items
            assertTrue("No items for $url", items.isNotEmpty())
            val first = items.first()
            val best = first.formats.first()
            println("[LIVE WEIBO] url=$url items=${items.size} id=${first.id} best=${best.resolutionText} ${best.effectiveFps}fps ${best.effectiveVideoCodec} br=${best.effectiveTotalBitrateBps} (src=${best.bitrateSource}) wm=${best.watermarkStatus} probed=${best.probed != null}")
        }
    }
}
