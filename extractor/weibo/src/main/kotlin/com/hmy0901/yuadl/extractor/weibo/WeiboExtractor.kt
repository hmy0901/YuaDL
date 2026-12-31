package com.hmy0901.yuadl.extractor.weibo

import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.media.ImageHeaderParser
import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.AuthContext
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionNotice
import com.hmy0901.yuadl.core.model.ExtractionNoticeCode
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.MediaType
import com.hmy0901.yuadl.core.model.MotionAssetType
import com.hmy0901.yuadl.core.model.MotionVideoVariant
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.core.network.CookieProvider
import com.hmy0901.yuadl.core.network.InMemoryCookieProvider
import com.hmy0901.yuadl.core.network.RedirectResolver
import com.hmy0901.yuadl.core.network.ShareTextUrlExtractor
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import kotlin.math.roundToInt
import kotlin.random.Random

class WeiboExtractor(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient(),
    private val noRedirectClient: OkHttpClient = YuaHttpClientFactory.createNoRedirectClient(httpClient),
    private val cookieProvider: CookieProvider = InMemoryCookieProvider(),
    private val mediaInspector: MediaInspector = DefaultMediaInspector(httpClient),
    private val formatSelector: MediaFormatSelector = MediaFormatSelector(),
    private val enableRemoteHeaderProbe: Boolean = true,
    private val weiboBaseUrl: String = "https://weibo.com",
    private val passportBaseUrl: String = "https://passport.weibo.com"
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val redirectResolver = RedirectResolver(noRedirectClient)
    private val visitorMutex = Mutex()

    @Volatile
    private var cachedVisitorCookies: String? = null

    suspend fun extract(rawInput: String): ExtractionResult = withContext(Dispatchers.IO) {
        val urls = ShareTextUrlExtractor.extractUrls(rawInput)
        val targetUrl = urls.firstOrNull { ShareTextUrlExtractor.detectPlatform(it) == Platform.WEIBO }
            ?: urls.firstOrNull()
            ?: return@withContext ExtractionResult.Failure(
                ExtractorError.InvalidInput("No valid Weibo URL found in input")
            )

        val rawResolvedUrl = try {
            if (isShortWeiboUrl(targetUrl)) {
                redirectResolver.resolveFinalUrl(targetUrl, YuaHttpClientFactory.DESKTOP_CHROME_UA)
            } else {
                targetUrl
            }
        } catch (e: IOException) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.NetworkError("Failed to resolve Weibo short link: ${e.message}", e)
            )
        }
        val resolvedUrl = unwrapPassportVisitorUrl(rawResolvedUrl)

        if (ShareTextUrlExtractor.detectPlatform(resolvedUrl) != Platform.WEIBO) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.UnsupportedUrl("URL does not resolve to a Weibo post or video: $resolvedUrl")
            )
        }

        val oid = extractVideoOid(resolvedUrl)
        val statusId = if (oid != null) {
            resolveMidFromOid(oid, resolvedUrl)
                ?: return@withContext ExtractionResult.Failure(
                    ExtractorError.ContentUnavailable("Failed to resolve Weibo video OID $oid to post metadata")
                )
        } else {
            extractStatusId(resolvedUrl)
                ?: return@withContext ExtractionResult.Failure(
                    ExtractorError.UnsupportedUrl("Unsupported Weibo URL format: $resolvedUrl")
                )
        }

        val authContext = if (!cookieProvider.getCookieHeader(Platform.WEIBO).isNullOrBlank()) {
            AuthContext.AUTHENTICATED
        } else {
            AuthContext.ANONYMOUS
        }

        val statusJson = try {
            fetchWeiboJson(
                url = "$weiboBaseUrl/ajax/statuses/show?id=$statusId&locale=zh-CN&isGetLongText=true",
                referer = "$weiboBaseUrl/"
            )
        } catch (e: IOException) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.NetworkError("Network error fetching Weibo status $statusId: ${e.message}", e)
            )
        } catch (e: WeiboAuthException) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.LoginRequired(Platform.WEIBO, e.message ?: "Weibo requires login for this content")
            )
        } catch (e: Exception) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.ParseError("Failed to parse Weibo status JSON: ${e.message}", e)
            )
        }

        if (statusJson["ok"]?.asIntOrNull() == 0) {
            val msg = statusJson["msg"]?.asStringOrNull() ?: "Weibo post is unavailable or restricted"
            return@withContext if (msg.contains("登录") || msg.contains("login", true)) {
                ExtractionResult.Failure(ExtractorError.LoginRequired(Platform.WEIBO, msg))
            } else {
                ExtractionResult.Failure(ExtractorError.ContentUnavailable(msg))
            }
        }

        val notices = mutableListOf<ExtractionNotice>()
        val items = parseStatusJson(statusJson, targetUrl, notices, authContext)
        if (items.isEmpty()) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.ContentUnavailable("No downloadable videos or photos found in Weibo post $statusId")
            )
        }

        // Probe top 2 distinct video formats on each of the first 3 video items,
        // and bounded image headers on the first 5 photos (to reveal true full-res dimensions
        // behind Weibo's capped `largest` JSON declaration, e.g. 4805x6407 vs declared 2048x2730).
        val enrichedItems = if (enableRemoteHeaderProbe) {
            items.mapIndexed { idx, item ->
                when {
                    idx < 3 && item.formats.isNotEmpty() -> {
                        val topIds = item.formats.take(2).map { it.id }.toSet()
                        val updatedFormats = coroutineScope {
                            item.formats.map { fmt ->
                                if (fmt.id in topIds && fmt.deliveryType == StreamDeliveryType.PROGRESSIVE_MP4) {
                                    async {
                                        val probed = mediaInspector.probeRemoteMp4(fmt.videoUrl, fmt.httpHeaders)
                                        if (probed != null) fmt.copy(probed = probed) else fmt
                                    }
                                } else {
                                    async { fmt }
                                }
                            }.awaitAll()
                        }
                        item.copy(formats = formatSelector.rankFormats(updatedFormats))
                    }
                    item.photos.isNotEmpty() -> {
                        val liveProbeIds = item.photos
                            .filter { it.motionType == MotionAssetType.LIVE_PHOTO_PAIR && it.bestMotionVariant != null }
                            .take(3)
                            .map { it.id }
                            .toSet()
                        val updatedPhotos = coroutineScope {
                            item.photos.mapIndexed { pIdx, photo ->
                                async {
                                    var cur = photo
                                    if (pIdx < 5 && cur.bestVariant != null) {
                                        val best = cur.bestVariant!!
                                        val probed = mediaInspector.probeRemoteImage(best.url, best.httpHeaders)
                                        if (probed?.width != null && probed.height != null) {
                                            val updatedVariants = cur.variants.mapIndexed { vIdx, v ->
                                                if (vIdx == 0) {
                                                    v.copy(
                                                        width = probed.width,
                                                        height = probed.height,
                                                        resolutionSource = ValueSource.PROBED,
                                                        format = probed.format ?: v.format,
                                                        mimeType = probed.mimeType ?: v.mimeType,
                                                        fileSizeBytes = probed.fileSizeBytes ?: v.fileSizeBytes,
                                                        label = buildWeiboPhotoVariantLabel(
                                                            tier = if (v.isUnresizedOriginal) "Original" else v.label.substringBefore(' '),
                                                            width = probed.width,
                                                            height = probed.height,
                                                            format = probed.format ?: v.format
                                                        )
                                                    )
                                                } else v
                                            }
                                            val detectedMotion = if (cur.motionType == MotionAssetType.STATIC_IMAGE) {
                                                probed.inferMotionAssetType()
                                            } else {
                                                cur.motionType
                                            }
                                            cur = cur.copy(
                                                width = probed.width,
                                                height = probed.height,
                                                variants = updatedVariants,
                                                isAnimatedGif = detectedMotion == MotionAssetType.ANIMATED_GIF || cur.isAnimatedGif,
                                                motionType = detectedMotion,
                                                animationFrameCount = probed.frameCount ?: cur.animationFrameCount,
                                                animationDurationMs = probed.durationMs ?: cur.animationDurationMs,
                                                animationLoopCount = probed.loopCount ?: cur.animationLoopCount
                                            )
                                        }
                                    }
                                    if (cur.id in liveProbeIds && cur.bestMotionVariant != null) {
                                        val mv = cur.bestMotionVariant!!
                                        val probedMv = mediaInspector.probeRemoteMp4(mv.url, mv.httpHeaders)
                                        if (probedMv != null) {
                                            val updatedMv = mv.copy(
                                                width = probedMv.width ?: mv.width,
                                                height = probedMv.height ?: mv.height,
                                                resolutionSource = if (probedMv.width != null && probedMv.height != null) ValueSource.PROBED else mv.resolutionSource,
                                                fps = probedMv.fps ?: mv.fps,
                                                durationMs = probedMv.durationMs ?: mv.durationMs,
                                                videoCodec = probedMv.videoCodec.takeIf { it != VideoCodec.UNKNOWN } ?: mv.videoCodec,
                                                bitrateBps = probedMv.videoBitrateBps ?: probedMv.totalBitrateBps ?: mv.bitrateBps,
                                                fileSizeBytes = probedMv.fileSizeBytes ?: mv.fileSizeBytes,
                                                hasAudio = probedMv.hasAudioTrack
                                            )
                                            cur = cur.copy(motionVariants = listOf(updatedMv) + cur.motionVariants.drop(1))
                                        }
                                    }
                                    cur
                                }
                            }.awaitAll()
                        }
                        item.copy(photos = updatedPhotos)
                    }
                    else -> item
                }
            }
        } else {
            items
        }

        ExtractionResult.Success(items = enrichedItems, notices = notices.toList())
    }

    private suspend fun resolveMidFromOid(oid: String, referer: String): String? {
        val componentUrl = "$weiboBaseUrl/tv/api/component?page=/tv/show/$oid"
        val payload = """{"Component_Play_Playinfo":{"oid":"$oid"}}"""
        val respJson = runCatching {
            fetchWeiboJson(
                url = componentUrl,
                referer = referer,
                postFormData = mapOf("data" to payload)
            )
        }.getOrNull() ?: return null
        return respJson["data"]?.asObjectOrNull()
            ?.get("Component_Play_Playinfo")?.asObjectOrNull()
            ?.get("mid")?.asStringOrNull()
    }

    private suspend fun fetchComponentPlayUrls(oid: String): List<MediaFormat> {
        val componentUrl = "$weiboBaseUrl/tv/api/component?page=/tv/show/$oid"
        val payload = """{"Component_Play_Playinfo":{"oid":"$oid"}}"""
        val respJson = runCatching {
            fetchWeiboJson(
                url = componentUrl,
                referer = "$weiboBaseUrl/tv/show/$oid",
                postFormData = mapOf("data" to payload)
            )
        }.getOrNull() ?: return emptyList()

        val playInfo = respJson["data"]?.asObjectOrNull()
            ?.get("Component_Play_Playinfo")?.asObjectOrNull()
            ?: return emptyList()
        val urlsObj = playInfo["urls"]?.asObjectOrNull() ?: return emptyList()

        val headers = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$weiboBaseUrl/"
        )
        val seen = linkedSetOf<String>()
        val results = mutableListOf<MediaFormat>()
        urlsObj.entries.forEachIndexed { idx, (label, el) ->
            val rawUrl = el.asStringOrNull()?.trim() ?: return@forEachIndexed
            val url = normalizeWeiboUrl(rawUrl)
            if (!url.startsWith("http")) return@forEachIndexed
            if (!seen.add(normalizeUrlDedupKey(url))) return@forEachIndexed
            val resMatch = templateResRegex.find(url)
            val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            val vcodec = inferCodecFromHint(label, url)
            results += MediaFormat(
                id = "wb_comp_$idx",
                formatLabel = buildWeiboLabel(w, h, null, vcodec, DynamicRange.UNKNOWN, label, label),
                videoUrl = url,
                deliveryType = if (url.contains(".m3u8", ignoreCase = true)) StreamDeliveryType.HLS_M3U8 else StreamDeliveryType.PROGRESSIVE_MP4,
                httpHeaders = headers,
                watermarkStatus = WatermarkStatus.UNKNOWN,
                declared = DeclaredMediaMetadata(
                    width = w,
                    height = h,
                    videoCodec = vcodec,
                    container = if (url.contains(".m3u8", ignoreCase = true)) "m3u8" else "mp4"
                ),
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(url),
                sourceNote = "Weibo tv/api/component ($label)"
            )
        }
        return results
    }

    internal suspend fun parseStatusJson(
        status: JsonObject,
        sourceUrl: String,
        notices: MutableList<ExtractionNotice>,
        authContext: AuthContext = AuthContext.ANONYMOUS
    ): List<MediaItem> {
        val statusId = status["idstr"]?.asStringOrNull()
            ?: status["mid"]?.asStringOrNull()
            ?: status["id"]?.asStringOrNull()
            ?: "unknown"
        val mblogId = status["mblogid"]?.asStringOrNull() ?: statusId
        val user = status["user"]?.asObjectOrNull()
        val authorName = user?.get("screen_name")?.asStringOrNull().orEmpty()
        val authorId = user?.get("idstr")?.asStringOrNull() ?: user?.get("id")?.asStringOrNull().orEmpty()
        val textRaw = extractFullWeiboText(status, mblogId)
        val canonicalUrl = if (authorId.isNotBlank()) "$weiboBaseUrl/$authorId/$mblogId" else "$weiboBaseUrl/0/$statusId"

        val imageHeaders = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$weiboBaseUrl/"
        )

        val mixItems = status["mix_media_info"]?.asObjectOrNull()?.get("items")?.asArrayOrNull()
        if (!mixItems.isNullOrEmpty()) {
            val allEntries = mixItems.mapNotNull { it.asObjectOrNull() }
            val videoEntries = allEntries.filter { it["type"]?.asStringOrNull()?.lowercase() != "pic" }
            val picEntries = allEntries.filter { it["type"]?.asStringOrNull()?.lowercase() == "pic" }

            val videoItems = if (videoEntries.isNotEmpty()) {
                if (videoEntries.size > 1) {
                    notices += ExtractionNotice(
                        code = ExtractionNoticeCode.MULTI_VIDEO_POST_DETECTED,
                        message = "Detected ${videoEntries.size} videos in this Weibo mix-media post.",
                        detailArg = videoEntries.size.toString()
                    )
                }
                videoEntries.mapIndexedNotNull { idx, entry ->
                    val data = entry["data"]?.asObjectOrNull() ?: return@mapIndexedNotNull null
                    val mediaInfo = data["media_info"]?.asObjectOrNull() ?: return@mapIndexedNotNull null
                    val objId = data["object_id"]?.asStringOrNull() ?: "${statusId}_${idx + 1}"
                    val formats = extractFormatsFromMediaInfo(mediaInfo).ifEmpty {
                        if (objId.contains(':')) fetchComponentPlayUrls(objId) else emptyList()
                    }
                    if (formats.isEmpty()) return@mapIndexedNotNull null
                    val ranked = formatSelector.rankFormats(formats)
                    val titleBase = mediaInfo["video_title"]?.asStringOrNull()
                        ?: mediaInfo["name"]?.asStringOrNull()
                        ?: textRaw.lineSequence().firstOrNull()?.take(72)
                        ?: "Weibo_$objId"
                    val title = if (videoEntries.size > 1) "$titleBase [${idx + 1}/${videoEntries.size}]" else titleBase
                    val originBitrate = mediaInfo["origin_total_bitrate"]?.asLongOrNull()?.takeIf { it > 0 }
                    MediaItem(
                        id = objId,
                        platform = Platform.WEIBO,
                        mediaType = MediaType.VIDEO,
                        authContext = authContext,
                        sourceUrl = sourceUrl,
                        canonicalUrl = canonicalUrl,
                        title = title.trim(),
                        description = textRaw,
                        authorName = authorName,
                        authorId = authorId,
                        coverUrl = extractBestCoverUrl(mediaInfo, data),
                        durationMs = mediaInfo["duration"]?.asDoubleOrNull()?.let { (it * 1000.0).toLong() }
                            ?: ranked.firstOrNull()?.effectiveDurationMs,
                        createdAtEpochSec = mediaInfo["video_publish_time"]?.asLongOrNull(),
                        originTotalBitrateBps = originBitrate,
                        formats = ranked,
                        hasPlatformVideo = true
                    )
                }
            } else {
                emptyList()
            }

            val mixPhotos = picEntries.mapIndexedNotNull { idx, entry ->
                val data = entry["data"]?.asObjectOrNull() ?: return@mapIndexedNotNull null
                val picId = entry["id"]?.asStringOrNull() ?: data["pic_id"]?.asStringOrNull() ?: "mix_pic_$idx"
                extractWeiboPhotoAsset(index = idx, picId = picId, picInfo = data, headers = imageHeaders, statusId = statusId)
            }

            val photoItems = if (mixPhotos.isNotEmpty()) {
                val photoNotices = mutableListOf<ExtractionNotice>()
                if (videoItems.isNotEmpty()) {
                    val mixedNotice = ExtractionNotice(
                        code = ExtractionNoticeCode.MIXED_MEDIA_POST_DETECTED,
                        message = "Detected mixed Weibo post with ${mixPhotos.size} photos and ${videoItems.size} videos.",
                        detailArg = "${mixPhotos.size}/${videoItems.size}"
                    )
                    notices += mixedNotice
                    photoNotices += mixedNotice
                }
                listOf(
                    MediaItem(
                        id = if (videoItems.isNotEmpty()) "${statusId}_photos" else statusId,
                        platform = Platform.WEIBO,
                        mediaType = MediaType.PHOTO_NOTE,
                        authContext = authContext,
                        sourceUrl = sourceUrl,
                        canonicalUrl = canonicalUrl,
                        title = textRaw.replace('\n', ' ').take(72).trim().ifBlank { "Weibo_$statusId" },
                        description = textRaw,
                        authorName = authorName,
                        authorId = authorId,
                        coverUrl = mixPhotos.firstOrNull()?.previewUrl,
                        formats = emptyList(),
                        photos = mixPhotos,
                        hasPlatformVideo = false,
                        notices = photoNotices
                    )
                )
            } else {
                emptyList()
            }

            val combined = videoItems + photoItems
            if (combined.isNotEmpty()) {
                return combined
            }
        }

        // Single video post (also check retweeted_status if main post has no page_info)
        val effectiveStatus = when {
            status["page_info"]?.asObjectOrNull()?.get("media_info") != null -> status
            !status["pic_ids"]?.asArrayOrNull().isNullOrEmpty() && status["pic_infos"]?.asObjectOrNull() != null -> status
            else -> status["retweeted_status"]?.asObjectOrNull() ?: status
        }

        val pageInfo = effectiveStatus["page_info"]?.asObjectOrNull()
        val mediaInfo = pageInfo?.get("media_info")?.asObjectOrNull()
        val videoItem = if (pageInfo != null && mediaInfo != null) {
            val objectId = pageInfo["object_id"]?.asStringOrNull()
            val formats = extractFormatsFromMediaInfo(mediaInfo).ifEmpty {
                if (!objectId.isNullOrBlank() && objectId.contains(':')) {
                    fetchComponentPlayUrls(objectId)
                } else {
                    emptyList()
                }
            }
            if (formats.isNotEmpty()) {
                val ranked = formatSelector.rankFormats(formats)
                val rawTitle = mediaInfo["video_title"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
                    ?: mediaInfo["kol_title"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
                    ?: mediaInfo["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
                    ?: pageInfo["page_title"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
                    ?: textRaw.replace('\n', ' ').take(72).takeIf { it.isNotBlank() }
                    ?: "Weibo_$statusId"
                val originBitrate = mediaInfo["origin_total_bitrate"]?.asLongOrNull()?.takeIf { it > 0 }
                MediaItem(
                    id = statusId,
                    platform = Platform.WEIBO,
                    mediaType = MediaType.VIDEO,
                    authContext = authContext,
                    sourceUrl = sourceUrl,
                    canonicalUrl = canonicalUrl,
                    title = rawTitle.replace('\n', ' ').trim(),
                    description = textRaw,
                    authorName = authorName,
                    authorId = authorId,
                    coverUrl = extractBestCoverUrl(mediaInfo, pageInfo),
                    durationMs = mediaInfo["duration"]?.asDoubleOrNull()?.let { (it * 1000.0).toLong() }
                        ?: ranked.firstOrNull()?.effectiveDurationMs,
                    createdAtEpochSec = mediaInfo["video_publish_time"]?.asLongOrNull(),
                    originTotalBitrateBps = originBitrate,
                    formats = ranked,
                    hasPlatformVideo = true
                )
            } else null
        } else null

        // Multi-photo / single-photo post (`pic_ids` + `pic_infos`, preserving exact order!)
        val photos = extractPhotosFromStatus(effectiveStatus, imageHeaders, statusId)
        val photoItem = if (photos.isNotEmpty()) {
            val photoNotices = mutableListOf<ExtractionNotice>()
            if (videoItem != null) {
                val mixedNotice = ExtractionNotice(
                    code = ExtractionNoticeCode.MIXED_MEDIA_POST_DETECTED,
                    message = "Detected mixed Weibo post with ${photos.size} photos and 1 video.",
                    detailArg = "${photos.size}/1"
                )
                notices += mixedNotice
                photoNotices += mixedNotice
            }
            val motionCnt = photos.count { it.isMotionAsset }
            if (motionCnt > 0) {
                val mn = ExtractionNotice(
                    code = ExtractionNoticeCode.MOTION_PHOTOS_DETECTED,
                    message = "Detected $motionCnt animated/live photo(s) out of ${photos.size} items.",
                    detailArg = "$motionCnt/${photos.size}"
                )
                notices += mn
                photoNotices += mn
            }
            val unavailCnt = photos.count { it.isMotionUnavailable }
            if (unavailCnt > 0) {
                val un = ExtractionNotice(
                    code = ExtractionNoticeCode.MOTION_PHOTO_SOURCE_UNAVAILABLE,
                    message = "$unavailCnt Weibo livephoto slot(s) had no playable motion video stream.",
                    detailArg = "$unavailCnt"
                )
                notices += un
                photoNotices += un
            }
            val effectiveText = extractFullWeiboText(
                effectiveStatus,
                effectiveStatus["mblogid"]?.asStringOrNull() ?: mblogId
            ).ifBlank { textRaw }
            MediaItem(
                id = if (videoItem != null) "${statusId}_photos" else statusId,
                platform = Platform.WEIBO,
                mediaType = MediaType.PHOTO_NOTE,
                authContext = authContext,
                sourceUrl = sourceUrl,
                canonicalUrl = canonicalUrl,
                title = effectiveText.replace('\n', ' ').take(72).trim().ifBlank { "Weibo_$statusId" },
                description = effectiveText,
                authorName = authorName,
                authorId = authorId,
                coverUrl = photos.firstOrNull()?.previewUrl,
                formats = emptyList(),
                photos = photos,
                hasPlatformVideo = false,
                notices = photoNotices
            )
        } else null

        return listOfNotNull(videoItem, photoItem)
    }

    /**
     * Preserves 100% of original Weibo post copy (line breaks, Emoji, Hashtags, original script).
     * Checks `longText.longTextContent` first; if `isLongText == true` and `text_raw` is truncated,
     * queries `/ajax/statuses/longtext?id=...` safely without failing extraction if unavailable.
     */
    private suspend fun extractFullWeiboText(status: JsonObject, mblogId: String): String {
        val raw = status["text_raw"]?.asStringOrNull()?.trim().orEmpty()
        val embeddedLong = status["longText"]?.asObjectOrNull()
            ?.get("longTextContent")?.asStringOrNull()?.trim().orEmpty()
        if (embeddedLong.length > raw.length) return embeddedLong
        val isLongText = status["isLongText"]?.asStringOrNull()?.equals("true", ignoreCase = true) == true
        if (isLongText && mblogId.isNotBlank() && mblogId != "unknown" &&
            (raw.endsWith("...") || raw.endsWith("…") || raw.contains("展开全文") || raw.contains("展開全文"))
        ) {
            val longResp = runCatching {
                fetchWeiboJson(
                    url = "$weiboBaseUrl/ajax/statuses/longtext?id=$mblogId",
                    referer = "$weiboBaseUrl/"
                )
            }.getOrNull()
            val fullLong = longResp?.get("data")?.asObjectOrNull()
                ?.get("longTextContent")?.asStringOrNull()?.trim().orEmpty()
            if (fullLong.length > raw.length) return fullLong
        }
        return raw
    }

    internal fun extractPhotosFromStatus(
        status: JsonObject,
        headers: Map<String, String>,
        statusId: String = status["idstr"]?.asStringOrNull() ?: "wb"
    ): List<PhotoAsset> {
        val picInfos = status["pic_infos"]?.asObjectOrNull() ?: return emptyList()
        val picIds = status["pic_ids"]?.asArrayOrNull()
            ?.mapNotNull { it.asStringOrNull()?.takeIf { id -> id.isNotBlank() } }
            ?.takeIf { it.isNotEmpty() }
            ?: picInfos.keys.toList()

        return picIds.mapIndexedNotNull { index, picId ->
            val info = picInfos[picId]?.asObjectOrNull() ?: return@mapIndexedNotNull null
            extractWeiboPhotoAsset(index = index, picId = picId, picInfo = info, headers = headers, statusId = statusId)
        }
    }

    /**
     * Extracts official Weibo image variants strictly from JSON (never fabricating URLs by string mutation).
     * Empirically verified highest-resolution order on Weibo:
     *   `largest` (`/large/` = true full-resolution original, e.g. 4805x6407, preserves GIF)
     *   > `mw2000` (`/mw2000/`, capped at 2000px wide)
     *   > `original` (`/orj1080/`, capped at 1080px wide)
     *   > `large` (`/orj960/`, capped at 960px wide)
     * Also distinguishes animated GIFs (`type=gif`) from LivePhotos (`type=livephoto` + `video_hd`/`video`)
     * so original GIFs are never converted to JPG and LivePhoto pairs retain both still + video.
     */
    internal fun extractWeiboPhotoAsset(
        index: Int,
        picId: String,
        picInfo: JsonObject,
        headers: Map<String, String>,
        statusId: String = "wb"
    ): PhotoAsset? {
        val picType = picInfo["type"]?.asStringOrNull()?.lowercase().orEmpty()
        val variants = mutableListOf<ImageVariant>()
        val seenUrls = linkedSetOf<String>()

        val orderedTiers = listOf(
            Triple("largest", "Original", true),
            Triple("mw2000", "2000px", false),
            Triple("original", "1080px", false),
            Triple("large", "960px", false)
        )

        for ((key, tierLabel, isOrig) in orderedTiers) {
            val obj = picInfo[key]?.asObjectOrNull() ?: continue
            val rawUrl = obj["url"]?.asStringOrNull()?.trim() ?: continue
            val url = normalizeWeiboUrl(rawUrl)
            if (!url.startsWith("http") || !seenUrls.add(url)) continue

            val w = obj["width"]?.asIntOrNull()?.takeIf { it > 0 }
            val h = obj["height"]?.asIntOrNull()?.takeIf { it > 0 }
            val format = detectWeiboImageFormat(url, picType)
            val mime = ImageHeaderParser.mimeForExtension(if (format == "jpeg") "jpg" else format)

            variants += ImageVariant(
                id = "wb_p${index + 1}_$key",
                label = buildWeiboPhotoVariantLabel(tierLabel, w, h, format),
                url = url,
                width = w,
                height = h,
                resolutionSource = if (w != null && h != null) ValueSource.DECLARED else ValueSource.UNKNOWN,
                format = format,
                mimeType = mime,
                watermarkStatus = WatermarkStatus.UNKNOWN,
                isUnresizedOriginal = isOrig,
                httpHeaders = headers,
                sourceNote = "Weibo pic_infos.$key"
            )
        }

        if (variants.isEmpty()) return null

        val thumbUrl = listOf("bmiddle", "large", "thumbnail", "largest")
            .firstNotNullOfOrNull { k -> picInfo[k]?.asObjectOrNull()?.get("url")?.asStringOrNull()?.trim() }
            ?.let { normalizeWeiboUrl(it) }
            ?: variants.first().url

        // Collect all official Weibo motion video fields in priority order (`video_hd` > `video` > `video_src`)
        val videoEntries = listOf("video_hd" to "Live HD", "video" to "Live", "video_src" to "Live Source")
            .mapNotNull { (field, tag) ->
                val raw = picInfo[field]?.asStringOrNull()?.trim()?.takeIf { it.startsWith("http") || it.startsWith("//") }
                    ?: return@mapNotNull null
                val url = normalizeWeiboUrl(raw)
                Triple(field, tag, url)
            }
            .distinctBy { it.third }

        val motionVariants = videoEntries.mapIndexed { mIdx, (field, tag, url) ->
            val pathExt = url.substringBefore('?').substringAfterLast('.', "").lowercase()
            val container = if (pathExt == "mov") "mov" else "mp4"
            val resMatch = templateResRegex.find(url)
            val mw = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val mh = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            MotionVideoVariant(
                id = "wb_p${index + 1}_motion_${field}_$mIdx",
                label = if (picType == "gif") "GIF MP4" else tag,
                url = url,
                backupUrls = if (mIdx == 0) videoEntries.drop(1).map { it.third } else emptyList(),
                width = mw,
                height = mh,
                resolutionSource = if (mw != null && mh != null) ValueSource.DECLARED else ValueSource.UNKNOWN,
                container = container,
                mimeType = ImageHeaderParser.mimeForExtension(container),
                httpHeaders = headers,
                sourceNote = "Weibo pic_infos.$field"
            )
        }

        val best = variants.first()
        val isGif = picType == "gif" || best.format == "gif"
        val isLiveType = picType == "livephoto" || picType == "live_photo" || (!isGif && motionVariants.isNotEmpty())
        val motionType = when {
            isGif -> MotionAssetType.ANIMATED_GIF
            isLiveType && motionVariants.isNotEmpty() -> MotionAssetType.LIVE_PHOTO_PAIR
            isLiveType -> MotionAssetType.MOTION_UNAVAILABLE
            else -> MotionAssetType.STATIC_IMAGE
        }
        val motionUnavailReason = if (motionType == MotionAssetType.MOTION_UNAVAILABLE) {
            "Weibo marked pic $picId as $picType but did not return a playable video URL."
        } else null

        val primaryLiveVideo = motionVariants.firstOrNull()?.url
        val pairId = "${statusId}_p${(index + 1).toString().padStart(3, '0')}"
        return PhotoAsset(
            index = index,
            id = "wb_img_${index + 1}_$picId",
            originUri = picId,
            thumbnailUrl = thumbUrl,
            width = best.width,
            height = best.height,
            isAnimatedGif = isGif,
            livePhotoVideoUrl = primaryLiveVideo,
            livePhotoHeaders = if (primaryLiveVideo != null) headers else emptyMap(),
            variants = variants,
            itemId = statusId,
            pairId = pairId,
            motionType = motionType,
            motionVariants = motionVariants,
            motionUnavailableReason = motionUnavailReason
        )
    }

    internal fun extractFormatsFromMediaInfo(mediaInfo: JsonObject): List<MediaFormat> {
        val headers = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$weiboBaseUrl/"
        )
        val formats = mutableListOf<MediaFormat>()
        val seenAssets = linkedMapOf<String, Int>()

        val playbackList = mediaInfo["playback_list"]?.asArrayOrNull().orEmpty()
        for ((idx, element) in playbackList.withIndex()) {
            val entry = element.asObjectOrNull() ?: continue
            val playInfo = entry["play_info"]?.asObjectOrNull() ?: continue
            val meta = entry["meta"]?.asObjectOrNull()

            // Strictly filter out non-video tracks (scrubber thumbnails type=3 image/jpeg, subtitles type=4 srt)
            val type = playInfo["type"]?.asIntOrNull()
            val mime = playInfo["mime"]?.asStringOrNull()?.lowercase().orEmpty()
            val label = playInfo["label"]?.asStringOrNull() ?: meta?.get("label")?.asStringOrNull() ?: "wb_$idx"
            if (type != null && type != 1) continue
            if (mime.isNotEmpty() && !mime.startsWith("video/")) continue
            if (label.contains("scrubber", ignoreCase = true) || label.contains("subtitle", ignoreCase = true)) continue

            val rawUrl = playInfo["url"]?.asStringOrNull()?.trim() ?: continue
            val url = normalizeWeiboUrl(rawUrl)
            if (!url.startsWith("http")) continue

            val width = playInfo["width"]?.asIntOrNull()?.takeIf { it > 0 }
            val height = playInfo["height"]?.asIntOrNull()?.takeIf { it > 0 }
            val fps = playInfo["fps"]?.asDoubleOrNull()?.takeIf { it > 0 }
            val rawVcodec = playInfo["video_codecs"]?.asStringOrNull()
            val rawAcodec = playInfo["audio_codecs"]?.asStringOrNull()
            val vcodec = VideoCodec.fromString(rawVcodec).takeIf { it != VideoCodec.UNKNOWN }
                ?: inferCodecFromHint(label, url)
            val acodec = AudioCodec.fromString(rawAcodec)

            // IMPORTANT: Weibo API reports bitrate in bits per second (bps), NOT kbps!
            // Treat 0 as unknown (null) rather than displaying fake "0 bps".
            val bitrateBps = playInfo["bitrate"]?.asLongOrNull()?.takeIf { it > 0 }
            val sizeBytes = playInfo["size"]?.asLongOrNull()?.takeIf { it > 0 }
            val durationMs = playInfo["duration"]?.asDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 1000.0).toLong() }
            val sampleRate = playInfo["audio_sample_rate"]?.asIntOrNull()?.takeIf { it > 0 }
            val channels = playInfo["audio_channels"]?.asIntOrNull()?.takeIf { it > 0 }

            // Collapse ONLY truly identical CDN object paths; never merge distinct codec/fps/bitrate streams
            val dedupKey = normalizeUrlDedupKey(url)
            val existingIdx = seenAssets[dedupKey]
            if (existingIdx != null) {
                val existing = formats[existingIdx]
                if (url != existing.videoUrl && url !in existing.backupUrls) {
                    formats[existingIdx] = existing.copy(backupUrls = existing.backupUrls + url)
                }
                continue
            }

            val watermarkField = playInfo["watermark"]?.asStringOrNull()?.lowercase()
            val watermarkStatus = when {
                watermarkField == "none" -> WatermarkStatus.NO_WATERMARK
                !watermarkField.isNullOrBlank() -> WatermarkStatus.HAS_WATERMARK
                else -> WatermarkStatus.UNKNOWN
            }

            val colorTransfer = playInfo["color_transfer"]?.asStringOrNull()
            val originDr = playInfo["extension"]?.asObjectOrNull()
                ?.get("transcode_info")?.asObjectOrNull()
                ?.get("origin_video_dr")?.asStringOrNull()
            val dynamicRange = parseWeiboDynamicRange(colorTransfer, originDr, label)

            val container = when {
                mime.contains("mp4") -> "mp4"
                mime.contains("webm") -> "webm"
                mime.contains("mpegurl") -> "m3u8"
                else -> "mp4"
            }

            val delivery = if (container == "m3u8") StreamDeliveryType.HLS_M3U8 else StreamDeliveryType.PROGRESSIVE_MP4
            val qualityDesc = playInfo["quality_desc"]?.asStringOrNull()
                ?: meta?.get("quality_label")?.asStringOrNull()
                ?: ""
            val displayLabel = buildWeiboLabel(width, height, fps, vcodec, dynamicRange, qualityDesc, label)

            seenAssets[dedupKey] = formats.size
            formats += MediaFormat(
                id = "wb_${label}_$idx",
                formatLabel = displayLabel,
                videoUrl = url,
                deliveryType = delivery,
                httpHeaders = headers,
                watermarkStatus = watermarkStatus,
                declared = DeclaredMediaMetadata(
                    width = width,
                    height = height,
                    fps = fps,
                    videoCodec = vcodec,
                    rawVideoCodec = rawVcodec,
                    audioCodec = acodec,
                    rawAudioCodec = rawAcodec,
                    totalBitrateBps = bitrateBps,
                    dynamicRange = dynamicRange,
                    container = container,
                    fileSizeBytes = sizeBytes,
                    durationMs = durationMs,
                    audioSampleRateHz = sampleRate,
                    audioChannels = channels
                ),
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(url),
                sourceNote = "Weibo playback_list ($label)"
            )
        }

        // Also inspect top-level media_info direct keys & `urls` map so any extra high-tier/HEVC/legacy
        // streams not listed in playback_list are always discovered without duplicating existing CDN objects.
        val extraKeys = listOf(
            "mp4_4k_mp4",
            "mp4_2160p_mp4",
            "av1_mp4_2160p",
            "hevc_mp4_2160p",
            "mp4_2k_mp4",
            "mp4_1440p_mp4",
            "av1_mp4_1080p",
            "hevc_mp4_1080p",
            "hevc_mp4_hd",
            "h265_mp4_hd",
            "hevc_mp4_720p",
            "h265_mp4_ld",
            "mp4_1080p_mp4",
            "mp4_720p_mp4",
            "mp4_hd_mp4",
            "mp4_hd_url",
            "stream_url_hd",
            "mp4_sd_url",
            "stream_url"
        )
        for (key in extraKeys) {
            val raw = mediaInfo[key]?.asStringOrNull() ?: continue
            val url = normalizeWeiboUrl(raw)
            if (!url.startsWith("http")) continue
            val dedupKey = normalizeUrlDedupKey(url)
            if (seenAssets.containsKey(dedupKey)) continue
            val resMatch = templateResRegex.find(url)
            val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            val vcodec = inferCodecFromHint(key, url)
            seenAssets[dedupKey] = formats.size
            formats += MediaFormat(
                id = "wb_extra_$key",
                formatLabel = buildWeiboLabel(w, h, null, vcodec, DynamicRange.UNKNOWN, "", key),
                videoUrl = url,
                deliveryType = if (url.contains(".m3u8", ignoreCase = true)) StreamDeliveryType.HLS_M3U8 else StreamDeliveryType.PROGRESSIVE_MP4,
                httpHeaders = headers,
                watermarkStatus = WatermarkStatus.UNKNOWN,
                declared = DeclaredMediaMetadata(
                    width = w,
                    height = h,
                    videoCodec = vcodec,
                    container = if (url.contains(".m3u8", ignoreCase = true)) "m3u8" else "mp4"
                ),
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(url),
                sourceNote = "Weibo media_info ($key)"
            )
        }

        // Legacy `media_info.urls` map (`{"高清 1080P": "https://..."}`)
        val urlsMap = mediaInfo["urls"]?.asObjectOrNull()
        urlsMap?.entries?.forEachIndexed { idx, (label, el) ->
            val raw = el.asStringOrNull() ?: return@forEachIndexed
            val url = normalizeWeiboUrl(raw)
            if (!url.startsWith("http")) return@forEachIndexed
            val dedupKey = normalizeUrlDedupKey(url)
            if (seenAssets.containsKey(dedupKey)) return@forEachIndexed
            val resMatch = templateResRegex.find(url)
            val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            val vcodec = inferCodecFromHint(label, url)
            seenAssets[dedupKey] = formats.size
            formats += MediaFormat(
                id = "wb_urls_$idx",
                formatLabel = buildWeiboLabel(w, h, null, vcodec, DynamicRange.UNKNOWN, label, label),
                videoUrl = url,
                deliveryType = if (url.contains(".m3u8", ignoreCase = true)) StreamDeliveryType.HLS_M3U8 else StreamDeliveryType.PROGRESSIVE_MP4,
                httpHeaders = headers,
                watermarkStatus = WatermarkStatus.UNKNOWN,
                declared = DeclaredMediaMetadata(
                    width = w,
                    height = h,
                    videoCodec = vcodec,
                    container = if (url.contains(".m3u8", ignoreCase = true)) "m3u8" else "mp4"
                ),
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(url),
                sourceNote = "Weibo media_info.urls ($label)"
            )
        }

        return formats
    }

    private suspend fun fetchWeiboJson(
        url: String,
        referer: String,
        postFormData: Map<String, String>? = null
    ): JsonObject {
        val userCookies = cookieProvider.getCookieHeader(Platform.WEIBO)
        val initialCookie = userCookies ?: cachedVisitorCookies

        val firstResp = executeRequest(url, referer, initialCookie, postFormData)
        val firstParsed = if (!firstResp.redirectedToPassport && firstResp.code == 200 && firstResp.body.trimStart().startsWith("{")) {
            runCatching { json.parseToJsonElement(firstResp.body).jsonObject }.getOrNull()
        } else null
        val looksLikeGuestBlock = firstParsed == null ||
            (firstParsed["page_info"] == null &&
                firstParsed["mix_media_info"] == null &&
                firstParsed["pic_infos"] == null &&
                firstParsed["pic_ids"] == null &&
                firstParsed["data"] == null &&
                firstParsed["user"] == null &&
                firstParsed["ok"]?.asIntOrNull() != 0)

        if (firstResp.redirectedToPassport || firstResp.code == 403 || looksLikeGuestBlock) {
            if (!userCookies.isNullOrBlank() && firstResp.code == 403) {
                val guestCookie = refreshVisitorCookies(firstResp.finalUrl)
                val retry = executeRequest(url, referer, guestCookie, postFormData)
                if (!retry.body.trimStart().startsWith("{")) {
                    throw WeiboAuthException("Weibo requires a valid signed-in session for this content (HTTP ${retry.code})")
                }
                return json.parseToJsonElement(retry.body).jsonObject
            }
            val guestCookie = refreshVisitorCookies(firstResp.finalUrl)
            val retry = executeRequest(url, referer, guestCookie, postFormData)
            if (retry.redirectedToPassport || !retry.body.trimStart().startsWith("{")) {
                throw WeiboAuthException("Weibo requires login or rejected guest session (HTTP ${retry.code})")
            }
            return json.parseToJsonElement(retry.body).jsonObject
        }
        return firstParsed!!
    }

    private data class RawHttpResponse(
        val code: Int,
        val finalUrl: String,
        val body: String,
        val redirectedToPassport: Boolean
    )

    private fun executeRequest(
        url: String,
        referer: String,
        cookieHeader: String?,
        postFormData: Map<String, String>?
    ): RawHttpResponse {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
            .header("X-Requested-With", "XMLHttpRequest")
        if (!cookieHeader.isNullOrBlank()) {
            reqBuilder.header("Cookie", cookieHeader)
        }
        if (postFormData != null) {
            val form = FormBody.Builder()
            postFormData.forEach { (k, v) -> form.add(k, v) }
            reqBuilder.post(form.build())
        } else {
            reqBuilder.get()
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty()
            val isPassport = finalUrl.contains("passport.weibo.com", ignoreCase = true)
            return RawHttpResponse(resp.code, finalUrl, body, isPassport)
        }
    }

    private suspend fun refreshVisitorCookies(visitorReferer: String): String = visitorMutex.withLock {
        val ref = if (visitorReferer.contains("passport.weibo.com")) visitorReferer else "$passportBaseUrl/visitor/visitor"
        val fp = """{"os":"1","browser":"Chrome131,0,0,0","fonts":"undefined","screenInfo":"1920*1080*24","plugins":""}"""
        val genReq = Request.Builder()
            .url("$passportBaseUrl/visitor/genvisitor")
            .header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
            .header("Referer", ref)
            .post(
                FormBody.Builder()
                    .add("cb", "gen_callback")
                    .add("fp", fp)
                    .build()
            )
            .build()

        val collectedCookies = linkedMapOf<String, String>()
        val genBody = httpClient.newCall(genReq).execute().use { resp ->
            collectSetCookies(resp.headers("Set-Cookie"), collectedCookies)
            resp.body?.string().orEmpty()
        }
        val stripped = stripJsonp(genBody)
        val data = json.parseToJsonElement(stripped).jsonObject["data"]?.asObjectOrNull()
            ?: throw IOException("Weibo visitor genvisitor returned unexpected payload")
        val tid = data["tid"]?.asStringOrNull()
            ?: throw IOException("Missing tid in Weibo genvisitor response")
        val w = if (data["new_tid"]?.asStringOrNull() == "true") "3" else "2"
        val confidence = (data["confidence"]?.asIntOrNull() ?: 100).toString().padStart(3, '0')
        val rand = Random.nextDouble().toString()

        val incarnateUrl = "$passportBaseUrl/visitor/visitor".toHttpUrl().newBuilder()
            .addQueryParameter("a", "incarnate")
            .addQueryParameter("t", tid)
            .addQueryParameter("w", w)
            .addQueryParameter("c", confidence)
            .addQueryParameter("gc", "")
            .addQueryParameter("cb", "cross_domain")
            .addQueryParameter("from", "weibo")
            .addQueryParameter("_rand", rand)
            .build()

        val incReqBuilder = Request.Builder()
            .url(incarnateUrl)
            .header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
            .header("Referer", ref)
            .get()
        if (collectedCookies.isNotEmpty()) {
            incReqBuilder.header("Cookie", collectedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
        }

        httpClient.newCall(incReqBuilder.build()).execute().use { resp ->
            collectSetCookies(resp.headers("Set-Cookie"), collectedCookies)
        }

        val header = collectedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        cachedVisitorCookies = header
        header
    }

    private fun collectSetCookies(headers: List<String>, target: MutableMap<String, String>) {
        headers.forEach { setCookie ->
            val pair = setCookie.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                target[pair.substring(0, eq)] = pair.substring(eq + 1)
            }
        }
    }

    private class WeiboAuthException(message: String) : Exception(message)

    companion object {
        private val oidRegex = Regex("""(?:tv/show/|fid=)(\d+:(?:[\da-fA-F]{32}|\d{16,}))""")
        private val statusIdRegex = Regex("""https?://(?:m\.weibo\.cn/(?:status|detail)|(?:www\.)?weibo\.com/\d+)/([a-zA-Z0-9]+)""")
        private val layerIdRegex = Regex("""[?&]layerid=(\d+)""")
        private val templateResRegex = Regex("""template=(\d+)x(\d+)""")
        private val templateParamRegex = Regex("""[?&]template=([^&]+)""", RegexOption.IGNORE_CASE)
        private val expiresParamRegex = Regex("""[?&]Expires=(\d{9,11})\b""", RegexOption.IGNORE_CASE)
        private val weiboCoverSizeRegex = Regex("""/(?:orj\d+|mw\d+|bmiddle|thumb\d+|wap\d+)/""", RegexOption.IGNORE_CASE)

        fun isShortWeiboUrl(url: String): Boolean {
            val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            return host == "t.cn"
        }

        /**
         * Unwraps Weibo's guest visitor gate URL (`passport.weibo.com/visitor/visitor?...&url=<encoded>`)
         * which `t.cn` short links or browser redirects land on when no visitor cookie is present yet.
         */
        fun unwrapPassportVisitorUrl(url: String): String {
            val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return url
            if (parsed.host.equals("passport.weibo.com", ignoreCase = true)) {
                val inner = parsed.queryParameter("url")
                if (!inner.isNullOrBlank() && inner.startsWith("http", ignoreCase = true)) {
                    return inner
                }
            }
            return url
        }

        fun extractVideoOid(url: String): String? =
            oidRegex.find(url)?.groupValues?.getOrNull(1)

        fun extractStatusId(url: String): String? {
            statusIdRegex.find(url)?.groupValues?.getOrNull(1)?.let { return it }
            layerIdRegex.find(url)?.groupValues?.getOrNull(1)?.let { return it }
            return null
        }

        fun stripJsonp(raw: String): String {
            val trimmed = raw.trim()
            val open = trimmed.indexOf('(')
            val close = trimmed.lastIndexOf(')')
            return if (open >= 0 && close > open) trimmed.substring(open + 1, close) else trimmed
        }

        fun upgradeWeiboCoverUrl(rawUrl: String?): String? {
            if (rawUrl.isNullOrBlank()) return null
            val normalized = normalizeWeiboUrl(rawUrl.trim())
            return weiboCoverSizeRegex.replaceFirst(normalized, "/large/")
        }

        fun parseUrlExpiryEpochSec(url: String): Long? =
            expiresParamRegex.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()

        private fun extractBestCoverUrl(mediaInfo: JsonObject, containerObj: JsonObject): String? {
            val bigPic = mediaInfo["big_pic_info"]?.asObjectOrNull()
                ?.get("pic_big")?.asObjectOrNull()
                ?.get("url")?.asStringOrNull()
            val pagePic = containerObj["page_pic"]?.asStringOrNull()
            return upgradeWeiboCoverUrl(bigPic ?: pagePic)
        }

        private fun detectWeiboImageFormat(url: String, picType: String): String {
            val path = url.substringBefore('?').lowercase()
            return when {
                picType == "gif" || path.endsWith(".gif") -> "gif"
                path.endsWith(".png") -> "png"
                path.endsWith(".webp") -> "webp"
                path.endsWith(".heic") || path.endsWith(".heif") -> "heic"
                else -> "jpeg"
            }
        }

        private fun buildWeiboPhotoVariantLabel(tier: String, width: Int?, height: Int?, format: String?): String {
            val fmtLabel = when (format?.lowercase()) {
                "jpeg", "jpg" -> "JPEG"
                "png" -> "PNG"
                "gif" -> "GIF"
                "webp" -> "WebP"
                else -> format?.uppercase() ?: "JPEG"
            }
            val resPart = if (width != null && height != null && width > 0 && height > 0) "${width}x${height}" else null
            return listOfNotNull(tier.takeIf { it.isNotBlank() }, resPart, fmtLabel).joinToString(" ")
        }

        private fun normalizeWeiboUrl(raw: String): String = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://") -> raw.replaceFirst("http://", "https://")
            else -> raw
        }

        private fun normalizeUrlDedupKey(url: String): String {
            val path = runCatching { URI(url).path }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: url.substringBefore('?').substringAfter("://")
            val template = templateParamRegex.find(url)?.groupValues?.getOrNull(1).orEmpty()
            return "$path|$template"
        }

        private fun inferCodecFromHint(hint: String, url: String): VideoCodec {
            val combined = "$hint $url".lowercase()
            return when {
                combined.contains("av1") || combined.contains("av01") -> VideoCodec.AV1
                combined.contains("hevc") || combined.contains("h265") || combined.contains("265") -> VideoCodec.HEVC
                else -> VideoCodec.H264
            }
        }

        private fun parseWeiboDynamicRange(colorTransfer: String?, originDr: String?, label: String): DynamicRange {
            val combined = "${colorTransfer.orEmpty()} ${originDr.orEmpty()} $label".lowercase()
            return when {
                combined.contains("dolby") -> DynamicRange.DOLBY_VISION
                combined.contains("smpte2084") || combined.contains("hdr10") || combined.contains("pq") -> DynamicRange.HDR10
                combined.contains("arib-std-b67") || combined.contains("hlg") -> DynamicRange.HLG
                combined.contains("hdr") -> DynamicRange.HDR_GENERIC
                combined.contains("bt709") || combined.contains("sdr") -> DynamicRange.SDR
                else -> DynamicRange.UNKNOWN
            }
        }

        private fun buildWeiboLabel(
            width: Int?,
            height: Int?,
            fps: Double?,
            codec: VideoCodec,
            hdr: DynamicRange,
            qualityDesc: String,
            fallbackLabel: String
        ): String {
            val parts = mutableListOf<String>()
            if (width != null && height != null) {
                val shortEdge = minOf(width, height)
                val longEdge = maxOf(width, height)
                val tier = when {
                    shortEdge >= 2160 || longEdge >= 3840 -> "4K"
                    shortEdge >= 1440 || longEdge >= 2560 -> "2K"
                    shortEdge >= 1080 || longEdge >= 1920 -> "1080p"
                    shortEdge >= 720 || longEdge >= 1280 -> "720p"
                    else -> "${shortEdge}p"
                }
                parts += "$tier (${width}x${height})"
            } else {
                parts += qualityDesc.ifBlank { fallbackLabel }
            }
            if (fps != null && fps > 0) {
                parts += "${fps.roundToInt()}fps"
            }
            if (codec != VideoCodec.UNKNOWN) {
                parts += codec.displayName.substringBefore(" ")
            }
            if (hdr.isHdr) {
                parts += hdr.name
            }
            return parts.joinToString(" · ")
        }

        private fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject
        private fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray
        private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull
        private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
        private fun JsonElement.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull
        private fun JsonElement.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    }
}
