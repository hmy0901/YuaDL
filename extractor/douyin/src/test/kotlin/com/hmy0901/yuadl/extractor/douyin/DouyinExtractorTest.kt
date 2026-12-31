package com.hmy0901.yuadl.extractor.douyin

import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.media.ProbedImageMetadata
import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionNoticeCode
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.MediaType
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.core.network.InMemoryCookieProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            override suspend fun probeRemoteImage(url: String, headers: Map<String, String>): ProbedImageMetadata? = null
            override suspend fun probeRemoteAudio(url: String, headers: Map<String, String>): ProbedMediaMetadata? = null
            override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
            override suspend fun inspectLocalImage(file: File): ProbedImageMetadata = ProbedImageMetadata()
            override suspend fun inspectLocalAudio(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
        }

        try {
            val extractor = DouyinExtractor(
                mediaInspector = fakeInspector,
                enableRemoteHeaderProbe = true,
                webDetailBaseUrl = base,
                sharePageBaseUrl = base,
                fallbackSharePageBaseUrl = base,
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
    fun fallsBackToMDouyinAndDiscoversAnonymous4kMasterViaRatioDefault() = runBlocking {
        val primaryServer = MockWebServer()
        val fallbackServer = MockWebServer()
        primaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Simulate iesdouyin returning 2.4KB empty shell without _ROUTER_DATA
                return MockResponse().setResponseCode(200).setBody("<html><body>empty shell</body></html>")
            }
        }
        primaryServer.start()

        lateinit var fbBase: String
        fallbackServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/share/video/7371419627584326947") -> {
                        val html = """
                            <html><script>window._ROUTER_DATA = {"loaderData":{"video_(id)/page":{"videoInfoRes":{"item_list":[{"desc":"Anonymous 4K Master","author":{"nickname":"Creator4K","uid":"42"},"video":{"width":2160,"height":3840,"duration":6500,"origin_cover":{"url_list":["https://cdn.example/cover.jpeg"]},"play_addr":{"uri":"v_master_id","url_list":["$fbBase/aweme/v1/playwm/?video_id=v_master_id&ratio=720p&line=0"]}}}]}}}}</script></html>
                        """.trimIndent()
                        MockResponse().setResponseCode(200).setBody(html)
                    }
                    path.contains("ratio=default") -> MockResponse().setResponseCode(302).addHeader("Location", "$fbBase/video/tos/cn/tos-cn-v-0015c800/master4k?x-expires=1798300000")
                    path.contains("ratio=1080p") -> MockResponse().setResponseCode(302).addHeader("Location", "$fbBase/video/tos/cn/tos-cn-ve-15/trans1080?x-expires=1798300000")
                    path.contains("ratio=720p") -> MockResponse().setResponseCode(302).addHeader("Location", "$fbBase/video/tos/cn/tos-cn-ve-15/trans720?x-expires=1798300000")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        fallbackServer.start()
        fbBase = fallbackServer.url("").toString().trimEnd('/')

        val fakeInspector = object : MediaInspector {
            override suspend fun probeRemoteMp4(url: String, headers: Map<String, String>, maxMoovFetchBytes: Long): ProbedMediaMetadata? {
                return when {
                    url.contains("master4k") -> ProbedMediaMetadata(
                        width = 2160, height = 3840, fps = 30.0,
                        videoCodec = VideoCodec.HEVC, videoBitDepth = 10,
                        videoBitrateBps = 6_590_000L, totalBitrateBps = 6_720_000L,
                        durationMs = 6500L, fileSizeBytes = 5_600_000L
                    )
                    url.contains("trans1080") -> ProbedMediaMetadata(
                        width = 1080, height = 1920, fps = 30.0,
                        videoCodec = VideoCodec.H264,
                        videoBitrateBps = 540_000L, totalBitrateBps = 600_000L,
                        durationMs = 6500L, fileSizeBytes = 500_000L
                    )
                    else -> ProbedMediaMetadata(
                        width = 720, height = 1280, fps = 30.0,
                        videoCodec = VideoCodec.H264,
                        videoBitrateBps = 450_000L, totalBitrateBps = 510_000L,
                        durationMs = 6500L, fileSizeBytes = 450_000L
                    )
                }
            }
            override suspend fun probeRemoteImage(url: String, headers: Map<String, String>): ProbedImageMetadata? = null
            override suspend fun probeRemoteAudio(url: String, headers: Map<String, String>): ProbedMediaMetadata? = null
            override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
            override suspend fun inspectLocalImage(file: File): ProbedImageMetadata = ProbedImageMetadata()
            override suspend fun inspectLocalAudio(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
        }

        try {
            val extractor = DouyinExtractor(
                mediaInspector = fakeInspector,
                enableRemoteHeaderProbe = true,
                webDetailBaseUrl = fbBase,
                sharePageBaseUrl = primaryServer.url("").toString().trimEnd('/'),
                fallbackSharePageBaseUrl = fbBase,
                playApiBaseUrl = fbBase
            )
            val res = extractor.extract("https://www.douyin.com/video/7371419627584326947")
            assertTrue("Expected Success, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals(com.hmy0901.yuadl.core.model.AuthContext.ANONYMOUS, item.authContext)
            assertEquals(3, item.formats.size)
            val top = item.formats.first()
            assertTrue("Expected master stream discovered", top.isMasterSource)
            assertEquals(2160, top.effectiveWidth)
            assertEquals(3840, top.effectiveHeight)
            assertEquals(VideoCodec.HEVC, top.effectiveVideoCodec)
            assertEquals(10, top.effectiveVideoBitDepth)
            assertEquals(1798300000L, top.urlExpiresAtEpochSec)
            assertTrue(item.notices.any { it.code == com.hmy0901.yuadl.core.model.ExtractionNoticeCode.MASTER_STREAM_DISCOVERED })
        } finally {
            primaryServer.shutdown()
            fallbackServer.shutdown()
        }
    }

    @Test
    fun extractsPhotoNoteWithImgBitrateOriginalUpgradeDuplicateSlotsAndAudioTrackWithoutFakeVideo() = runBlocking {
        val server = MockWebServer()
        server.start()
        val baseUrl = server.url("").toString().trimEnd('/')
        val routerJson = """
            {
              "loaderData": {
                "note_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [
                      {
                        "aweme_id": "7725127792552019593",
                        "aweme_type": 2,
                        "desc": "2026 photo gallery test",
                        "create_time": 1798640000,
                        "author": {"nickname": "TestArtist", "uid": "12345"},
                        "images": [
                          {
                            "uri": "tos-cn-i-0813c000-ce/imgA",
                            "width": 2158,
                            "height": 1440,
                            "url_list": [
                              "$baseUrl/imgA_2158.webp",
                              "$baseUrl/imgA_mirror_2158.webp",
                              "$baseUrl/imgA_2158.jpeg"
                            ],
                            "download_url_list": ["$baseUrl/imgA_water.webp"]
                          },
                          {
                            "uri": "tos-cn-i-0813c000-ce/imgB",
                            "width": 2160,
                            "height": 1440,
                            "url_list": ["$baseUrl/imgB_2160.webp", "$baseUrl/imgB_2160.jpeg"]
                          },
                          {
                            "uri": "tos-cn-i-0813c000-ce/imgA",
                            "width": 2158,
                            "height": 1440,
                            "url_list": ["$baseUrl/imgA_2158.webp", "$baseUrl/imgA_2158.jpeg"]
                          }
                        ],
                        "img_bitrate": [
                          {
                            "name": "gear_480p",
                            "images": [
                              {
                                "uri": "tos-cn-i-0813c000-ce/imgA",
                                "width": 640,
                                "height": 426,
                                "url_list": [
                                  "$baseUrl/imgA~tplv-dy-shrink:640:426.webp",
                                  "$baseUrl/imgA~q80.webp",
                                  "$baseUrl/imgA_mirror~q80.webp",
                                  "$baseUrl/imgA~q80.jpeg"
                                ]
                              }
                            ]
                          }
                        ],
                        "video": {
                          "width": 3238,
                          "height": 2160,
                          "duration": 0,
                          "play_addr": {
                            "uri": "$baseUrl/audio_bgm.m4a",
                            "url_list": ["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=$baseUrl/audio_bgm.m4a"]
                          }
                        },
                        "music": {
                          "mid": "7713049819002603535",
                          "title": "Legend Strings",
                          "author": "Musician",
                          "duration": 57
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val html = "<html><script>window._ROUTER_DATA = $routerJson</script></html>"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path.orEmpty().startsWith("/share/note/") -> MockResponse().setResponseCode(200).setBody(html)
                else -> MockResponse().setResponseCode(404)
            }
        }

        val fakeInspector = object : MediaInspector {
            override suspend fun probeRemoteMp4(url: String, headers: Map<String, String>, maxMoovFetchBytes: Long) = null
            override suspend fun probeRemoteImage(url: String, headers: Map<String, String>): ProbedImageMetadata? =
                if (url.contains("~q80")) {
                    ProbedImageMetadata(width = 3238, height = 2160, format = "jpeg", mimeType = "image/jpeg", fileSizeBytes = 539_928L, isIntegrityValid = true)
                } else null
            override suspend fun probeRemoteAudio(url: String, headers: Map<String, String>): ProbedMediaMetadata? =
                if (url.contains("audio_bgm")) {
                    ProbedMediaMetadata(audioCodec = AudioCodec.AAC, container = "m4a", durationMs = 57_000L, audioBitrateBps = 128_019L, audioSampleRateHz = 44100, audioChannels = 2, fileSizeBytes = 923_517L, hasAudioTrack = true, isIntegrityValid = true)
                } else null
            override suspend fun inspectLocalFile(file: File) = ProbedMediaMetadata()
            override suspend fun inspectLocalImage(file: File) = ProbedImageMetadata()
            override suspend fun inspectLocalAudio(file: File) = ProbedMediaMetadata()
        }

        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = DouyinExtractor(
                mediaInspector = fakeInspector,
                enableRemoteHeaderProbe = true,
                webDetailBaseUrl = base,
                sharePageBaseUrl = base,
                fallbackSharePageBaseUrl = base,
                playApiBaseUrl = base
            )
            val res = extractor.extract("https://www.douyin.com/note/7725127792552019593")
            assertTrue("Expected photo note Success, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()

            assertEquals(MediaType.PHOTO_NOTE, item.mediaType)
            assertFalse(item.hasPlatformVideo)
            assertTrue("Must NOT fabricate video formats from audio URI", item.formats.isEmpty())
            assertTrue(item.notices.any { it.code == ExtractionNoticeCode.PHOTO_POST_NO_PLATFORM_VIDEO })

            assertEquals(3, item.photos.size)
            assertEquals(0, item.photos[0].index)
            assertEquals(1, item.photos[1].index)
            assertEquals(2, item.photos[2].index)

            val p0Best = item.photos[0].bestVariant!!
            assertTrue(p0Best.isUnresizedOriginal)
            assertEquals(3238, p0Best.width)
            assertEquals(2160, p0Best.height)
            assertEquals(ValueSource.PROBED, p0Best.resolutionSource)
            assertEquals(WatermarkStatus.NO_WATERMARK, p0Best.watermarkStatus)
            assertEquals("jpeg", p0Best.format)
            val p0OrigWebp = item.photos[0].variants.first { it.isUnresizedOriginal && it.format == "webp" }
            assertEquals(1, p0OrigWebp.backupUrls.size)

            assertEquals(2160, item.photos[1].effectiveWidth)
            assertEquals(1440, item.photos[1].effectiveHeight)

            val audio = item.audioTrack!!
            assertEquals("Legend Strings", audio.title)
            assertEquals("Musician", audio.author)
            assertEquals(57_000L, audio.durationMs)
            assertEquals(AudioCodec.AAC, audio.audioCodec)
            assertEquals("m4a", audio.container)
            assertEquals(923_517L, audio.fileSizeBytes)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun extractsPhotoNoteWithoutMusicCleanly() = runBlocking {
        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        val routerJson = """
            {
              "loaderData": {
                "note_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [
                      {
                        "aweme_id": "7725127792552019999",
                        "aweme_type": 2,
                        "desc": "Silent gallery",
                        "author": {"nickname": "SilentAuthor"},
                        "images": [
                          {"uri": "u1", "width": 1080, "height": 1440, "url_list": ["$base/1.webp"]},
                          {"uri": "u2", "width": 1080, "height": 1440, "url_list": ["$base/2.webp"]}
                        ]
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody("<script>window._ROUTER_DATA = $routerJson</script>"))
        try {
            val extractor = DouyinExtractor(
                enableRemoteHeaderProbe = false,
                webDetailBaseUrl = base,
                sharePageBaseUrl = base,
                fallbackSharePageBaseUrl = base
            )
            val res = extractor.extract("https://www.douyin.com/note/7725127792552019999")
            assertTrue(res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals(MediaType.PHOTO_NOTE, item.mediaType)
            assertEquals(2, item.photos.size)
            assertEquals(null, item.audioTrack)
            assertTrue(item.formats.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun liveDouyinExtractionIncludesAnonymous4kAnd2k60Masters() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = DouyinExtractor()
        val testUrls = listOf(
            "https://www.douyin.com/video/7371419627584326947", // Anonymous 4K HEVC master!
            "https://www.douyin.com/video/7691883287798762787", // Anonymous 2K 60fps 10-bit HEVC master (m.douyin fallback)!
            "https://www.douyin.com/video/7717210418007002408", // Anonymous 4K 10-bit HEVC 15Mbps master (3.2 GB tail moov)!
            "https://www.douyin.com/video/7336481666707229992", // Anonymous 1080p60 HEVC master!
            "https://www.douyin.com/video/6961737553342991651",
            "https://www.douyin.com/video/6953975910773099811",
            "https://www.douyin.com/video/6963263655114722595"
        )
        var verified4k = false
        var verified2k = false
        for (url in testUrls) {
            val res = extractor.extract(url)
            assertTrue("Expected Success for $url, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.first()
            assertEquals(com.hmy0901.yuadl.core.model.AuthContext.ANONYMOUS, item.authContext)
            assertTrue("No formats for $url", item.formats.isNotEmpty())
            val best = item.formats.first()
            assertNotNull("Expected probed metadata for $url", best.probed)
            if ((best.shortEdge ?: 0) >= 2160) verified4k = true
            if ((best.shortEdge ?: 0) in 1440..2159) verified2k = true
            println("[LIVE DOUYIN B2] id=${item.id} master=${best.isMasterSource} best=${best.resolutionText} ${best.effectiveFps}fps ${best.effectiveVideoCodec} ${best.effectiveVideoBitDepth ?: 8}bit vbr=${best.effectiveVideoBitrateBps} tbr=${best.effectiveTotalBitrateBps} wm=${best.watermarkStatus} formats=${item.formats.size}")
        }
        assertTrue("Expected at least one live anonymous Douyin 4K stream", verified4k)
        assertTrue("Expected at least one live anonymous Douyin 2K stream", verified2k)
    }

    @Test
    fun liveDouyinPhotoNoteExtractionFromUserShareUrl() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = DouyinExtractor(enableRemoteHeaderProbe = true)
        val res = extractor.extract("測試分享網址 https://v.douyin.com/VydVa8AHacg/ 複製此連結")
        assertTrue("Expected Success for user Douyin photo-note, got $res", res is ExtractionResult.Success)
        val item = (res as ExtractionResult.Success).items.single()
        assertEquals(MediaType.PHOTO_NOTE, item.mediaType)
        assertFalse("Must not fabricate platform video", item.hasPlatformVideo)
        assertTrue("Must have empty video formats", item.formats.isEmpty())
        assertEquals("7725127792552019593", item.id)
        assertEquals(58, item.photos.size)
        val p0 = item.photos.first().bestVariant!!
        assertTrue("Photo #1 should upgrade via img_bitrate ~q80", p0.isUnresizedOriginal)
        assertEquals(3238, p0.width)
        assertEquals(2160, p0.height)
        assertEquals(ValueSource.PROBED, p0.resolutionSource)
        val audio = item.audioTrack
        assertNotNull("Expected background audio track", audio)
        assertEquals(AudioCodec.AAC, audio!!.audioCodec)
        assertEquals("m4a", audio.container)
        println("[LIVE DOUYIN PHOTO-NOTE B5] id=${item.id} author=${item.authorName} photos=${item.photos.size} p0=${p0.width}x${p0.height}(${p0.format},${p0.resolutionSource}) audio=${audio.title}(${audio.audioCodec},${audio.durationMs}ms,${audio.fileSizeBytes}B)")
    }

    @Test
    fun extractsSlidesInfoMixedLivePhotosStaticAndUnavailableWithMasterVariant() = runBlocking {
        val server = MockWebServer()
        server.start()
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/web/api/v2/aweme/slidesinfo/") && path.contains("aid=6383") -> {
                        val json = """
                            {
                              "status_code": 0,
                              "aweme_details": [
                                {
                                  "aweme_id": "7725308479224946662",
                                  "aweme_type": 68,
                                  "desc": "2026年的最后一页🧩",
                                  "create_time": 1798640000,
                                  "author": {"nickname": "en王翊恩", "uid": "999"},
                                  "music": {
                                    "mid": "m1",
                                    "title": "BGM Track",
                                    "author": "Singer",
                                    "duration": 30,
                                    "play_url": {"url_list": ["$baseUrl/bgm.m4a"]}
                                  },
                                  "images": [
                                    {
                                      "uri": "tos-cn-i-0813c000-ce/live1",
                                      "width": 2160,
                                      "height": 3840,
                                      "clip_type": 5,
                                      "live_photo_type": 1,
                                      "url_list": [
                                        "$baseUrl/live1~tplv-dy-shrink.webp",
                                        "$baseUrl/live1~tplv-dy-aweme-images:q75.jpeg"
                                      ],
                                      "video": {
                                        "duration": 2210,
                                        "width": 720,
                                        "height": 1280,
                                        "play_addr": {
                                          "uri": "v_live_slot_1",
                                          "width": 720,
                                          "height": 1280,
                                          "url_list": ["$baseUrl/fallback_720p.mp4"]
                                        }
                                      }
                                    },
                                    {
                                      "uri": "tos-cn-i-0813c000-ce/static2",
                                      "width": 2160,
                                      "height": 3840,
                                      "clip_type": 2,
                                      "live_photo_type": 0,
                                      "url_list": ["$baseUrl/static2.jpeg"]
                                    },
                                    {
                                      "uri": "tos-cn-i-0813c000-ce/unavail3",
                                      "width": 1080,
                                      "height": 1440,
                                      "clip_type": 5,
                                      "live_photo_type": 1,
                                      "url_list": ["$baseUrl/unavail3.jpeg"]
                                    }
                                  ]
                                }
                              ]
                            }
                        """.trimIndent()
                        MockResponse().setResponseCode(200).setBody(json)
                    }
                    path.contains("video_id=v_live_slot_1") && path.contains("ratio=default") -> {
                        MockResponse().setResponseCode(302).addHeader("Location", "$baseUrl/video/tos/cn/tos-cn-v-0015c000-ce/master_live_4k.mp4")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val fakeInspector = object : MediaInspector {
            override suspend fun probeRemoteMp4(url: String, headers: Map<String, String>, maxMoovFetchBytes: Long): ProbedMediaMetadata? {
                return if (url.contains("master_live_4k")) {
                    ProbedMediaMetadata(width = 2160, height = 3840, fps = 50.0, videoCodec = VideoCodec.HEVC, videoBitrateBps = 28_250_000L, durationMs = 2210L, fileSizeBytes = 7_774_068L, hasVideoTrack = true, isIntegrityValid = true)
                } else null
            }
            override suspend fun probeRemoteImage(url: String, headers: Map<String, String>): ProbedImageMetadata? = null
            override suspend fun probeRemoteAudio(url: String, headers: Map<String, String>): ProbedMediaMetadata? = null
            override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
            override suspend fun inspectLocalImage(file: File): ProbedImageMetadata = ProbedImageMetadata()
            override suspend fun inspectLocalAudio(file: File): ProbedMediaMetadata = ProbedMediaMetadata()
        }
        try {
            val extractor = DouyinExtractor(
                mediaInspector = fakeInspector,
                enableRemoteHeaderProbe = true,
                webDetailBaseUrl = baseUrl,
                sharePageBaseUrl = baseUrl,
                fallbackSharePageBaseUrl = baseUrl,
                playApiBaseUrl = baseUrl
            )
            val res = extractor.extract("https://www.iesdouyin.com/share/slides/7725308479224946662/")
            assertTrue("Expected Success, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals(3, item.photos.size)
            assertEquals(1, item.motionPhotoCount)
            assertEquals(1, item.motionUnavailableCount)

            // Slot 0: Live Photo with unshrunk JPEG + probed 4K 50fps HEVC Master MP4!
            val p0 = item.photos[0]
            assertEquals(com.hmy0901.yuadl.core.model.MotionAssetType.LIVE_PHOTO_PAIR, p0.motionType)
            assertFalse("Shrink URL must be filtered out when unshrunk URL exists", p0.bestVariant!!.url.contains("shrink"))
            val m0 = p0.bestMotionVariant
            assertNotNull("Expected probed master motion variant", m0)
            assertEquals(2160, m0!!.width)
            assertEquals(3840, m0.height)
            assertEquals(VideoCodec.HEVC, m0.videoCodec)
            assertEquals(50.0, m0.fps ?: 0.0, 0.1)
            assertTrue(m0.isMasterSource)

            // Slot 1: Normal Static Photo
            assertEquals(com.hmy0901.yuadl.core.model.MotionAssetType.STATIC_IMAGE, item.photos[1].motionType)

            // Slot 2: Marked Live without video stream -> MOTION_UNAVAILABLE (never faked!)
            assertEquals(com.hmy0901.yuadl.core.model.MotionAssetType.MOTION_UNAVAILABLE, item.photos[2].motionType)
            assertNotNull(item.photos[2].motionUnavailableReason)
            assertTrue(item.notices.any { it.code == ExtractionNoticeCode.MOTION_PHOTOS_DETECTED })
            assertTrue(item.notices.any { it.code == ExtractionNoticeCode.MOTION_PHOTO_SOURCE_UNAVAILABLE })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun liveDouyinSlidesMotionPhotoExtraction7725308479224946662() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = DouyinExtractor(enableRemoteHeaderProbe = true)
        val res = extractor.extract("https://www.iesdouyin.com/share/slides/7725308479224946662/")
        assertTrue("Expected Success for Douyin live photo slides 7725308479224946662, got $res", res is ExtractionResult.Success)
        val item = (res as ExtractionResult.Success).items.single()
        assertEquals("7725308479224946662", item.id)
        assertEquals(MediaType.PHOTO_NOTE, item.mediaType)
        assertEquals(100, item.photos.size)
        val livePhotos = item.photos.filter { it.motionType == com.hmy0901.yuadl.core.model.MotionAssetType.LIVE_PHOTO_PAIR }
        val staticPhotos = item.photos.filter { it.motionType == com.hmy0901.yuadl.core.model.MotionAssetType.STATIC_IMAGE }
        assertTrue("Expected >= 60 live photos (actual 66), got ${livePhotos.size}", livePhotos.size >= 60)
        assertTrue("Expected >= 30 static photos (actual 34), got ${staticPhotos.size}", staticPhotos.size >= 30)
        val firstLive = livePhotos.first()
        val bestMotion = firstLive.bestMotionVariant
        assertNotNull("Expected best motion variant on slot #1", bestMotion)
        assertTrue("Expected probed >= 2160px master on slot #1, got ${bestMotion!!.resolutionText}", (bestMotion.width ?: 0) >= 2160)
        assertEquals(VideoCodec.HEVC, bestMotion.videoCodec)
        assertTrue(item.notices.any { it.code == ExtractionNoticeCode.MOTION_PHOTOS_DETECTED })
        assertNotNull("Expected BGM audio track", item.audioTrack)
        println("[LIVE DOUYIN SLIDES MOTION B8] id=${item.id} author=${item.authorName} total=${item.photos.size} live=${livePhotos.size} static=${staticPhotos.size} slot1Still=${firstLive.bestVariant?.resolutionText} slot1Motion=${bestMotion.resolutionText} ${bestMotion.fps}fps ${bestMotion.videoCodec} master=${bestMotion.isMasterSource} size=${bestMotion.fileSizeBytes}")
    }
}
