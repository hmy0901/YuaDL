package com.hmy0901.yuadl.extractor.weibo

import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionNoticeCode
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.MediaType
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
        val unwrapped = WeiboExtractor.unwrapPassportVisitorUrl(
            "https://passport.weibo.com/visitor/visitor?entry=krvideo&a=enter&url=https%3A%2F%2Fweibo.com%2Ftv%2Fshow%2F1034%3A4967272104787984%3Ffrom%3Dold_pc_videoshow&domain=.weibo.com"
        )
        assertEquals("1034:4967272104787984", WeiboExtractor.extractVideoOid(unwrapped))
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
    fun upgradesCoverToLargeAndFallsBackToComponentApiWhenPlaybackListEmpty() = runBlocking {
        assertEquals(
            "https://wx1.sinaimg.cn/large/abc123.jpg",
            WeiboExtractor.upgradeWeiboCoverUrl("https://wx1.sinaimg.cn/orj480/abc123.jpg")
        )
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/ajax/statuses/show") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "ok": 1,
                          "idstr": "4900000000000001",
                          "text_raw": "Legacy post without playback_list",
                          "user": {"idstr": "777", "screen_name": "LegacyUser"},
                          "page_info": {
                            "object_id": "1034:4900000000000001",
                            "page_pic": "https://wx2.sinaimg.cn/mw690/cover_legacy.jpg",
                            "media_info": {
                              "video_title": "Legacy Component Fallback",
                              "origin_total_bitrate": 38500000,
                              "playback_list": []
                            }
                          }
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/tv/api/component") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "code": "100000",
                          "data": {
                            "Component_Play_Playinfo": {
                              "urls": {
                                "高清 1080P": "//f.video.weibocdn.com/o0/legacy1080.mp4?template=1920x1080.25.0&Expires=1798300123",
                                "高清 720P": "//f.video.weibocdn.com/o0/legacy720.mp4?template=1280x720.25.0&Expires=1798300123"
                              }
                            }
                          }
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(enableRemoteHeaderProbe = false, weiboBaseUrl = base, passportBaseUrl = base)
            val res = extractor.extract("https://weibo.com/777/4900000000000001")
            assertTrue("Expected Success via component fallback, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals("https://wx2.sinaimg.cn/large/cover_legacy.jpg", item.coverUrl)
            assertEquals(38_500_000L, item.originTotalBitrateBps)
            assertEquals(2, item.formats.size)
            assertEquals(1920, item.formats.first().effectiveWidth)
            assertEquals(1798300123L, item.formats.first().urlExpiresAtEpochSec)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun preservesSameResolutionDistinctCodecAndBitrateStreams() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": 1,
                  "idstr": "5338655200907501",
                  "text_raw": "Same-res multi-bitrate & codec test",
                  "user": {"idstr": "1749127163", "screen_name": "Creator"},
                  "page_info": {
                    "media_info": {
                      "video_title": "Multi-stream same resolution",
                      "playback_list": [
                        {
                          "play_info": {
                            "type": 1, "mime": "video/mp4", "label": "mp4_2160p60_hevc",
                            "url": "https://f.video.weibocdn.com/o0/hevc4k60.mp4?template=3840x2160.23.0",
                            "width": 3840, "height": 2160, "fps": 60, "video_codecs": "hvc1.1.6.L153",
                            "audio_codecs": "mp4a.40.5", "bitrate": 12000000, "size": 30000000, "watermark": "none", "color_transfer": "smpte2084"
                          }
                        },
                        {
                          "play_info": {
                            "type": 1, "mime": "video/mp4", "label": "mp4_2160p60",
                            "url": "https://f.video.weibocdn.com/o0/h2644k60.mp4?template=3840x2160.23.0",
                            "width": 3840, "height": 2160, "fps": 60, "video_codecs": "avc1.640034",
                            "audio_codecs": "mp4a.40.5", "bitrate": 10600000, "size": 27000000, "watermark": "none", "color_transfer": "bt709"
                          }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(enableRemoteHeaderProbe = false, weiboBaseUrl = base, passportBaseUrl = base)
            val res = extractor.extract("https://weibo.com/1749127163/5338655200907501")
            assertTrue(res is ExtractionResult.Success)
            val formats = (res as ExtractionResult.Success).items.single().formats
            assertEquals("Both 4K60 streams with different codecs/HDR must be preserved", 2, formats.size)
            assertEquals(VideoCodec.HEVC, formats[0].effectiveVideoCodec)
            assertEquals(DynamicRange.HDR10, formats[0].effectiveDynamicRange)
            assertEquals(VideoCodec.H264, formats[1].effectiveVideoCodec)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun extractsWeiboMultiPhotoPostPreservingOrderAndSelectingLargestOriginal() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": 1,
                  "idstr": "5381805571312804",
                  "mblogid": "Ryk8t5vwg",
                  "text_raw": "Multi-photo editorial test",
                  "user": {"idstr": "123", "screen_name": "MarieClaire"},
                  "pic_ids": ["picA", "picB", "picA"],
                  "pic_infos": {
                    "picA": {
                      "pic_id": "picA",
                      "type": "pic",
                      "bmiddle": {"url": "https://wx1.sinaimg.cn/wap360/picA.jpg", "width": 270, "height": 360},
                      "large": {"url": "https://wx1.sinaimg.cn/orj960/picA.jpg", "width": 960, "height": 1279},
                      "original": {"url": "https://wx1.sinaimg.cn/orj1080/picA.jpg", "width": 1080, "height": 1439},
                      "mw2000": {"url": "https://wx1.sinaimg.cn/mw2000/picA.jpg", "width": 2000, "height": 2666},
                      "largest": {"url": "https://wx1.sinaimg.cn/large/picA.jpg", "width": 2048, "height": 2730}
                    },
                    "picB": {
                      "pic_id": "picB",
                      "type": "gif",
                      "bmiddle": {"url": "https://wx4.sinaimg.cn/wap360/picB.gif", "width": 270, "height": 480},
                      "largest": {"url": "https://wx4.sinaimg.cn/large/picB.gif", "width": 540, "height": 960},
                      "video": "https://g.us.sinaimg.cn/o0/picB.mp4?label=gif_mp4"
                    }
                  }
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(enableRemoteHeaderProbe = false, weiboBaseUrl = base, passportBaseUrl = base)
            val res = extractor.extract("https://weibo.com/123/Ryk8t5vwg")
            assertTrue("Expected Success, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals(MediaType.PHOTO_NOTE, item.mediaType)
            assertTrue(item.formats.isEmpty())
            assertEquals("Must preserve exact order including duplicate pic_id slot", 3, item.photos.size)
            assertEquals("https://wx1.sinaimg.cn/large/picA.jpg", item.photos[0].bestVariant?.url)
            assertTrue(item.photos[0].bestVariant!!.isUnresizedOriginal)
            assertEquals(4, item.photos[0].variants.size)
            assertTrue(item.photos[1].isAnimatedGif)
            assertEquals("gif", item.photos[1].effectiveFormat)
            assertEquals("https://wx1.sinaimg.cn/large/picA.jpg", item.photos[2].bestVariant?.url)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun extractsWeiboMixedPhotoAndVideoPostSeparately() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": 1,
                  "idstr": "5380875207836036",
                  "mblogid": "RxVVSwSvG",
                  "text_raw": "Mixed post with 1 video and 2 photos",
                  "user": {"idstr": "456", "screen_name": "MixedCreator"},
                  "mix_media_info": {
                    "items": [
                      {
                        "type": "video",
                        "id": "1034:5380875064639641",
                        "data": {
                          "object_id": "1034:5380875064639641",
                          "media_info": {
                            "video_title": "Mixed Clip",
                            "playback_list": [
                              {
                                "play_info": {
                                  "type": 1, "mime": "video/mp4", "label": "mp4_1080p",
                                  "url": "https://f.video.weibocdn.com/o0/mixvid.mp4?template=1920x1080.25.0",
                                  "width": 1920, "height": 1080, "fps": 30, "video_codecs": "avc1.640028",
                                  "audio_codecs": "mp4a.40.5", "bitrate": 4500000, "size": 5000000, "watermark": "none"
                                }
                              }
                            ]
                          }
                        }
                      },
                      {
                        "type": "pic",
                        "id": "mixPic1",
                        "data": {
                          "pic_id": "mixPic1",
                          "type": "pic",
                          "largest": {"url": "https://wx2.sinaimg.cn/large/mixPic1.jpg", "width": 1909, "height": 4000},
                          "mw2000": {"url": "https://wx2.sinaimg.cn/mw2000/mixPic1.jpg", "width": 1909, "height": 4000}
                        }
                      },
                      {
                        "type": "pic",
                        "id": "mixPic2",
                        "data": {
                          "pic_id": "mixPic2",
                          "type": "pic",
                          "largest": {"url": "https://wx3.sinaimg.cn/large/mixPic2.jpg", "width": 2000, "height": 3000}
                        }
                      }
                    ]
                  }
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(enableRemoteHeaderProbe = false, weiboBaseUrl = base, passportBaseUrl = base)
            val res = extractor.extract("https://weibo.com/456/RxVVSwSvG")
            assertTrue("Expected Success, got $res", res is ExtractionResult.Success)
            val success = res as ExtractionResult.Success
            assertEquals("Mixed post must emit distinct VIDEO item and PHOTO_NOTE item", 2, success.items.size)
            val vidItem = success.items.first { it.mediaType == MediaType.VIDEO }
            val photoItem = success.items.first { it.mediaType == MediaType.PHOTO_NOTE }
            assertEquals(1, vidItem.formats.size)
            assertEquals(2, photoItem.photos.size)
            assertEquals("https://wx2.sinaimg.cn/large/mixPic1.jpg", photoItem.photos[0].bestVariant?.url)
            assertEquals("https://wx3.sinaimg.cn/large/mixPic2.jpg", photoItem.photos[1].bestVariant?.url)
            assertTrue(success.notices.any { it.code == ExtractionNoticeCode.MIXED_MEDIA_POST_DETECTED })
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
            "https://video.weibo.com/show?fid=1034:4967272104787984",         // 4K 30fps via OID (15.1 Mbps)
            "https://weibo.com/0/5379056023372977",                           // 4K 50fps
            "https://weibo.com/0/5379295662049668",                           // 2K 60fps
            "https://weibo.com/tv/show/1034:4797699866951785",                // 1080p 30fps via TV OID
            "https://m.weibo.cn/status/4189191225395228",                     // 480p with declared bitrate=0 -> probed!
            "https://m.weibo.cn/detail/5120561132606436",                     // 9-video mix_media post
            "http://t.cn/A6WTpbEu"                                            // t.cn short link -> passport unwrap -> 4K30!
        )
        for (url in cases) {
            val res = extractor.extract(url)
            assertTrue("Expected Success for $url, got $res", res is ExtractionResult.Success)
            val items = (res as ExtractionResult.Success).items
            assertTrue("No items for $url", items.isNotEmpty())
            val first = items.first()
            val best = first.formats.first()
            println("[LIVE WEIBO B2] url=$url items=${items.size} id=${first.id} best=${best.resolutionText} ${best.effectiveFps}fps ${best.effectiveVideoCodec} vbr=${best.effectiveVideoBitrateBps} tbr=${best.effectiveTotalBitrateBps} (src=${best.bitrateSource}) originBr=${first.originTotalBitrateBps} cover=${first.coverUrl?.take(45)} wm=${best.watermarkStatus} probed=${best.probed != null}")
        }
    }

    @Test
    fun liveWeiboMultiPhotoAndMixedPostExtraction() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = WeiboExtractor(enableRemoteHeaderProbe = true)

        // 1. Pure multi-photo post (10 photos, true >4800px originals via `largest`!)
        val multiRes = extractor.extract("https://weibo.com/0/Ryk8t5vwg")
        assertTrue("Expected Success for Weibo multi-photo post, got $multiRes", multiRes is ExtractionResult.Success)
        val multiItem = (multiRes as ExtractionResult.Success).items.single()
        assertEquals(MediaType.PHOTO_NOTE, multiItem.mediaType)
        assertEquals(10, multiItem.photos.size)
        val mp0 = multiItem.photos.first().bestVariant!!
        assertTrue("Expected probed full-res original > 2048px, got ${mp0.width}x${mp0.height}", (mp0.width ?: 0) >= 4000)
        println("[LIVE WEIBO MULTI-PHOTO B5] id=${multiItem.id} photos=${multiItem.photos.size} p0=${mp0.width}x${mp0.height}(${mp0.format},${mp0.resolutionSource},${mp0.fileSizeBytes}B)")

        // 2. Mixed photo + video post (separately emitted!)
        val mixRes = extractor.extract("https://weibo.com/0/RxVVSwSvG")
        assertTrue("Expected Success for Weibo mixed post, got $mixRes", mixRes is ExtractionResult.Success)
        val mixItems = (mixRes as ExtractionResult.Success).items
        assertTrue("Expected separate VIDEO and PHOTO_NOTE items, got ${mixItems.map { it.mediaType }}",
            mixItems.any { it.mediaType == MediaType.VIDEO } && mixItems.any { it.mediaType == MediaType.PHOTO_NOTE })
        val mixPhoto = mixItems.first { it.mediaType == MediaType.PHOTO_NOTE }
        val mixVideo = mixItems.first { it.mediaType == MediaType.VIDEO }
        println("[LIVE WEIBO MIX B5] videoFormats=${mixVideo.formats.size} (${mixVideo.formats.first().resolutionText}) photos=${mixPhoto.photos.size} (${mixPhoto.photos.first().bestVariant?.resolutionText})")
    }

    @Test
    fun extractsWeiboLivePhotoAndAnimatedGifWithUnavailableHonesty() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": 1,
                  "idstr": "5390000000000001",
                  "mblogid": "WeiboMotionTest",
                  "text_raw": "Weibo LivePhoto + GIF audit test",
                  "user": {"idstr": "999", "screen_name": "WeiboTester"},
                  "pic_ids": ["liveOk", "gifOk", "liveMissing"],
                  "pic_infos": {
                    "liveOk": {
                      "pic_id": "liveOk",
                      "type": "livephoto",
                      "video_hd": "https://video.weibo.com/media/live_hd.mov",
                      "video": "https://video.weibo.com/media/live_sd.mov",
                      "largest": {"url": "https://wx1.sinaimg.cn/large/liveOk.jpg", "width": 3024, "height": 4032}
                    },
                    "gifOk": {
                      "pic_id": "gifOk",
                      "type": "gif",
                      "video": "https://g.us.sinaimg.cn/gifOk.mp4",
                      "largest": {"url": "https://wx2.sinaimg.cn/large/gifOk.gif", "width": 540, "height": 960}
                    },
                    "liveMissing": {
                      "pic_id": "liveMissing",
                      "type": "livephoto",
                      "largest": {"url": "https://wx3.sinaimg.cn/large/liveMissing.jpg", "width": 1080, "height": 1440}
                    }
                  }
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val extractor = WeiboExtractor(enableRemoteHeaderProbe = false, weiboBaseUrl = base, passportBaseUrl = base)
            val res = extractor.extract("https://weibo.com/999/WeiboMotionTest")
            assertTrue("Expected Success, got $res", res is ExtractionResult.Success)
            val item = (res as ExtractionResult.Success).items.single()
            assertEquals(3, item.photos.size)

            // 1. LivePhoto selects video_hd as primary motion variant + video as backup
            val pLive = item.photos[0]
            assertEquals(com.hmy0901.yuadl.core.model.MotionAssetType.LIVE_PHOTO_PAIR, pLive.motionType)
            assertEquals("https://video.weibo.com/media/live_hd.mov", pLive.bestMotionVariant?.url)
            assertTrue(pLive.bestMotionVariant!!.backupUrls.contains("https://video.weibo.com/media/live_sd.mov"))

            // 2. GIF preserves original .gif verbatim + attaches gif_mp4 companion
            val pGif = item.photos[1]
            assertEquals(com.hmy0901.yuadl.core.model.MotionAssetType.ANIMATED_GIF, pGif.motionType)
            assertTrue(pGif.isAnimatedGif)
            assertEquals("https://wx2.sinaimg.cn/large/gifOk.gif", pGif.bestVariant?.url)
            assertEquals("https://g.us.sinaimg.cn/gifOk.mp4", pGif.bestMotionVariant?.url)

            // 3. LivePhoto without video URL marked honestly as MOTION_UNAVAILABLE
            val pMissing = item.photos[2]
            assertEquals(com.hmy0901.yuadl.core.model.MotionAssetType.MOTION_UNAVAILABLE, pMissing.motionType)
            assertTrue(item.notices.any { it.code == ExtractionNoticeCode.MOTION_PHOTOS_DETECTED })
            assertTrue(item.notices.any { it.code == ExtractionNoticeCode.MOTION_PHOTO_SOURCE_UNAVAILABLE })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun liveWeiboAnimatedGifPostExtractionRyiCHklim() = runBlocking {
        assumeTrue("Set -Dyuadl.liveTests=true to run live platform tests", System.getProperty("yuadl.liveTests") == "true")
        val extractor = WeiboExtractor(enableRemoteHeaderProbe = true)
        val res = extractor.extract("https://weibo.com/7261795450/RyiCHklim")
        assertTrue("Expected Success for Weibo GIF post RyiCHklim, got $res", res is ExtractionResult.Success)
        val item = (res as ExtractionResult.Success).items.single()
        assertEquals(MediaType.PHOTO_NOTE, item.mediaType)
        val gifs = item.photos.filter { it.motionType == com.hmy0901.yuadl.core.model.MotionAssetType.ANIMATED_GIF }
        assertTrue("Expected at least 1 animated GIF in RyiCHklim, got ${item.photos.map { it.motionType }}", gifs.isNotEmpty())
        val gif = gifs.first()
        assertTrue("Original GIF URL must end with .gif", gif.bestVariant!!.url.contains(".gif", ignoreCase = true))
        println("[LIVE WEIBO GIF B8] id=${item.id} photos=${item.photos.size} gifs=${gifs.size} gifUrl=${gif.bestVariant?.url?.substringBefore('?')} res=${gif.bestVariant?.resolutionText} size=${gif.bestVariant?.fileSizeBytes} frames=${gif.animationFrameCount}")
    }
}
