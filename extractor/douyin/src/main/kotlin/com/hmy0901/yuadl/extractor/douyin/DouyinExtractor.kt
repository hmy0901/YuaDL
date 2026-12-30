package com.hmy0901.yuadl.extractor.douyin

import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.media.ImageHeaderParser
import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.model.AudioAsset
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
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import kotlin.math.roundToInt

class DouyinExtractor(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient(),
    private val noRedirectClient: OkHttpClient = YuaHttpClientFactory.createNoRedirectClient(httpClient),
    private val cookieProvider: CookieProvider = InMemoryCookieProvider(),
    private val mediaInspector: MediaInspector = DefaultMediaInspector(httpClient),
    private val formatSelector: MediaFormatSelector = MediaFormatSelector(),
    private val enableRemoteHeaderProbe: Boolean = true,
    private val webDetailBaseUrl: String = "https://www.douyin.com",
    private val sharePageBaseUrl: String = "https://www.iesdouyin.com",
    private val fallbackSharePageBaseUrl: String = "https://m.douyin.com",
    private val playApiBaseUrl: String = "https://aweme.snssdk.com"
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val redirectResolver = RedirectResolver(noRedirectClient)

    suspend fun extract(rawInput: String): ExtractionResult = withContext(Dispatchers.IO) {
        val urls = ShareTextUrlExtractor.extractUrls(rawInput)
        val rawIdMatch = rawIdRegex.matchEntire(rawInput.trim())?.groupValues?.getOrNull(1)

        val targetUrl = urls.firstOrNull { ShareTextUrlExtractor.detectPlatform(it) == Platform.DOUYIN }
            ?: urls.firstOrNull()
            ?: rawIdMatch?.let { "$webDetailBaseUrl/video/$it" }
            ?: return@withContext ExtractionResult.Failure(
                ExtractorError.InvalidInput("No valid Douyin URL found in input")
            )

        if (isTikTokUrl(targetUrl)) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.UnsupportedUrl("TikTok is not supported; YuaDL currently supports Douyin (China) and Weibo only.")
            )
        }

        if (ShareTextUrlExtractor.detectPlatform(targetUrl) != Platform.DOUYIN && rawIdMatch == null) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.UnsupportedUrl("URL is not a Douyin link: $targetUrl")
            )
        }

        val resolvedUrl = try {
            if (isShortDouyinUrl(targetUrl)) {
                redirectResolver.resolveFinalUrl(targetUrl, YuaHttpClientFactory.MOBILE_SAFARI_UA)
            } else {
                targetUrl
            }
        } catch (e: IOException) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.NetworkError("Failed to resolve Douyin short link: ${e.message}", e)
            )
        }

        val awemeId = extractAwemeId(resolvedUrl)
            ?: extractAwemeId(targetUrl)
            ?: rawIdMatch
            ?: return@withContext ExtractionResult.Failure(
                ExtractorError.UnsupportedUrl("Could not extract Douyin video ID from URL: $resolvedUrl")
            )

        val isNoteUrl = resolvedUrl.contains("/note/", ignoreCase = true) ||
            resolvedUrl.contains("/slides/", ignoreCase = true) ||
            targetUrl.contains("/note/", ignoreCase = true) ||
            targetUrl.contains("/slides/", ignoreCase = true)
        val canonicalUrl = if (isNoteUrl) "$webDetailBaseUrl/note/$awemeId" else "$webDetailBaseUrl/video/$awemeId"
        val userCookies = cookieProvider.getCookieHeader(Platform.DOUYIN)
        val notices = mutableListOf<ExtractionNotice>()

        // Path 1: Authenticated Douyin web detail API (when user optionally signed in)
        // Also merges anonymous `ratio=default` master discovery if `play_addr.uri` is a real video ID!
        if (!userCookies.isNullOrBlank()) {
            val webDetailItem = tryExtractFromWebDetailApi(
                awemeId = awemeId,
                sourceUrl = targetUrl,
                canonicalUrl = canonicalUrl,
                cookieHeader = userCookies,
                notices = notices
            )
            if (webDetailItem != null && (webDetailItem.formats.isNotEmpty() || webDetailItem.photos.isNotEmpty())) {
                val ranked = formatSelector.rankFormats(webDetailItem.formats)
                return@withContext ExtractionResult.Success(
                    items = listOf(
                        webDetailItem.copy(
                            formats = ranked,
                            hasPlatformVideo = ranked.isNotEmpty(),
                            notices = (webDetailItem.notices + notices).distinctBy { it.code to it.detailArg }
                        )
                    ),
                    notices = (webDetailItem.notices + notices).distinctBy { it.code to it.detailArg }
                )
            }
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.FALLBACK_SHARE_ENDPOINT_USED,
                message = "Douyin web detail API did not return stream details for current session; falling back to public share metadata endpoint."
            )
        }

        // Path 2: Anonymous public share page (_ROUTER_DATA with iesdouyin -> m.douyin fallback)
        // Supports both video posts (with multi-ratio master discovery) and photo-note posts
        // (full original-order photos, img_bitrate unresized upgrades, and background music).
        return@withContext extractFromSharePage(
            awemeId = awemeId,
            sourceUrl = targetUrl,
            canonicalUrl = canonicalUrl,
            preferNotePath = isNoteUrl,
            notices = notices
        )
    }

    private suspend fun tryExtractFromWebDetailApi(
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        cookieHeader: String,
        notices: MutableList<ExtractionNotice>
    ): MediaItem? {
        return runCatching {
            val url = "$webDetailBaseUrl/aweme/v1/web/aweme/detail/?aweme_id=$awemeId&device_platform=webapp&aid=6383"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
                .header("Referer", canonicalUrl)
                .header("Cookie", cookieHeader)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()

            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string().orEmpty()
            }
            if (body.isBlank() || !body.trimStart().startsWith("{")) return null

            val root = json.parseToJsonElement(body).jsonObject
            val detail = root["aweme_detail"]?.asObjectOrNull() ?: return null
            val item = parseAwemeDetailObject(
                detail = detail,
                awemeId = awemeId,
                sourceUrl = sourceUrl,
                canonicalUrl = canonicalUrl,
                authContext = AuthContext.AUTHENTICATED
            ) ?: return null

            // Even when authenticated, check `ratio=default` master source if a real video_id uri exists
            // (never for photo-note audio URLs!)
            val video = detail["video"]?.asObjectOrNull()
            val videoUri = video?.get("play_addr")?.asObjectOrNull()?.get("uri")?.asStringOrNull()
            val declaredW = video?.get("width")?.asIntOrNull()
            val declaredH = video?.get("height")?.asIntOrNull()
            if (item.mediaType == MediaType.VIDEO && !videoUri.isNullOrBlank() && !isHttpUrl(videoUri)) {
                val masterFormats = discoverRatioStreams(
                    videoUri = videoUri,
                    rawPlayUrls = emptyList(),
                    ratios = listOf("default"),
                    declaredW = declaredW,
                    declaredH = declaredH,
                    durationMs = item.durationMs
                )
                val existingKeys = item.formats.map { normalizeAssetKey(it.videoUrl) }.toMutableSet()
                val additional = masterFormats.filter { existingKeys.add(normalizeAssetKey(it.videoUrl)) }
                if (additional.isNotEmpty()) {
                    val merged = item.formats + additional
                    if (merged.any { it.isMasterSource }) {
                        val bestMaster = formatSelector.rankFormats(merged.filter { it.isMasterSource }).firstOrNull()
                        notices += ExtractionNotice(
                            code = ExtractionNoticeCode.MASTER_STREAM_DISCOVERED,
                            message = "Discovered Douyin master source stream.",
                            detailArg = bestMaster?.qualityTierLabel
                        )
                    }
                    return item.copy(formats = formatSelector.rankFormats(merged))
                }
            }
            item
        }.getOrNull()
    }

    internal suspend fun parseAwemeDetailObject(
        detail: JsonObject,
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        authContext: AuthContext = AuthContext.AUTHENTICATED
    ): MediaItem? {
        // Handle Douyin photo-note / slides posts explicitly before video-only parsing!
        val imagesArr = detail["images"]?.asArrayOrNull().orEmpty()
        if (imagesArr.isNotEmpty()) {
            return parseDouyinPhotoNoteItem(
                item = detail,
                awemeId = awemeId,
                sourceUrl = sourceUrl,
                canonicalUrl = if (canonicalUrl.contains("/video/")) canonicalUrl.replace("/video/", "/note/") else canonicalUrl,
                authContext = authContext,
                notices = mutableListOf()
            )
        }

        val video = detail["video"]?.asObjectOrNull() ?: return null
        val desc = detail["desc"]?.asStringOrNull()?.trim().orEmpty()
        val author = detail["author"]?.asObjectOrNull()
        val authorName = author?.get("nickname")?.asStringOrNull().orEmpty()
        val authorId = author?.get("uid")?.asStringOrNull() ?: author?.get("sec_uid")?.asStringOrNull().orEmpty()
        val durationMs = video["duration"]?.asLongOrNull()?.takeIf { it > 0 }
        val createTime = detail["create_time"]?.asLongOrNull()
        val coverUrl = extractBestCoverUrl(video)

        val headers = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$webDetailBaseUrl/"
        )

        val candidates = mutableListOf<MediaFormat>()
        val seenKeys = linkedSetOf<String>()

        val bitRates = video["bit_rate"]?.asArrayOrNull().orEmpty()
        for ((index, el) in bitRates.withIndex()) {
            val brObj = el.asObjectOrNull() ?: continue
            val playAddr = brObj["play_addr"]?.asObjectOrNull() ?: continue
            val urlList = extractUrlList(playAddr)
            if (urlList.isEmpty()) continue
            val w = playAddr["width"]?.asIntOrNull() ?: 0
            val h = playAddr["height"]?.asIntOrNull() ?: 0
            val declaredBr = brObj["bit_rate"]?.asLongOrNull()?.takeIf { it > 0 }

            // Filter audio-only DASH tracks (avoid downloading audio-only file as video!)
            if (w <= 0 || h <= 0) continue

            val videoExtraObj = brObj["video_extra"]?.asStringOrNull()?.let { raw ->
                runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            }

            val gearName = brObj["gear_name"]?.asStringOrNull() ?: "tier_$index"
            val isH265 = (brObj["is_h265"]?.asIntOrNull() == 1) ||
                (brObj["is_bytevc1"]?.asIntOrNull() == 1) ||
                gearName.contains("265", ignoreCase = true) ||
                gearName.contains("hevc", ignoreCase = true) ||
                gearName.contains("bytevc1", ignoreCase = true)
            val codecStr = brObj["format"]?.asStringOrNull()
                ?: videoExtraObj?.get("codec_type")?.asStringOrNull()
            val vcodec = when {
                gearName.contains("av1", ignoreCase = true) || codecStr?.contains("av1", ignoreCase = true) == true -> VideoCodec.AV1
                isH265 -> VideoCodec.HEVC
                else -> VideoCodec.fromString(codecStr).takeIf { it != VideoCodec.UNKNOWN } ?: VideoCodec.H264
            }
            val fps = brObj["FPS"]?.asDoubleOrNull()
                ?: brObj["fps"]?.asDoubleOrNull()
                ?: videoExtraObj?.get("fps")?.asDoubleOrNull()
            val hdrType = brObj["HDR_type"]?.asStringOrNull()
                ?: brObj["hdr_type"]?.asStringOrNull()
                ?: videoExtraObj?.get("HDR_type")?.asStringOrNull()
            val hdrBit = brObj["HDR_bit"]?.asStringOrNull()
                ?: brObj["hdr_bit"]?.asStringOrNull()
                ?: videoExtraObj?.get("HDR_bit")?.asStringOrNull()
            val dynamicRange = parseDouyinDynamicRange(hdrType, hdrBit)
            val bitDepth = hdrBit?.toIntOrNull()?.takeIf { it == 8 || it == 10 || it == 12 }
            val dataSize = playAddr["data_size"]?.asLongOrNull()?.takeIf { it > 0 }

            val primaryUrl = urlList.first()
            val urlKey = playAddr["url_key"]?.asStringOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { "${it}|${vcodec.name}|${w}x${h}|${declaredBr ?: 0}" }
                ?: normalizeAssetKey(primaryUrl)
            if (!seenKeys.add(urlKey)) continue

            val wmStatus = if (primaryUrl.contains("/playwm/")) WatermarkStatus.HAS_WATERMARK else WatermarkStatus.NO_WATERMARK
            val isMaster = isMasterCdnUrl(primaryUrl)

            candidates += MediaFormat(
                id = "dy_br_${gearName}_${index}",
                formatLabel = buildDouyinLabel(w, h, fps, vcodec, bitDepth, dynamicRange, gearName),
                videoUrl = primaryUrl,
                backupUrls = urlList.drop(1),
                deliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
                httpHeaders = headers,
                watermarkStatus = wmStatus,
                declared = DeclaredMediaMetadata(
                    width = w,
                    height = h,
                    fps = fps,
                    videoCodec = vcodec,
                    rawVideoCodec = if (isH265) "hevc" else codecStr ?: "h264",
                    videoBitDepth = bitDepth,
                    audioCodec = AudioCodec.AAC,
                    totalBitrateBps = declaredBr,
                    dynamicRange = dynamicRange,
                    container = "mp4",
                    fileSizeBytes = dataSize,
                    durationMs = durationMs
                ),
                isMasterSource = isMaster,
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(primaryUrl),
                sourceNote = "Douyin web detail bit_rate ($gearName)"
            )
        }

        // Also inspect top-level play_addr_265 / play_addr_h264 / play_addr
        listOf(
            "play_addr_265" to VideoCodec.HEVC,
            "play_addr_h264" to VideoCodec.H264,
            "play_addr" to VideoCodec.UNKNOWN
        ).forEach { (field, hintCodec) ->
            val addr = video[field]?.asObjectOrNull() ?: return@forEach
            val urlList = extractUrlList(addr)
            if (urlList.isEmpty()) return@forEach
            val w = addr["width"]?.asIntOrNull() ?: video["width"]?.asIntOrNull()
            val h = addr["height"]?.asIntOrNull() ?: video["height"]?.asIntOrNull()
            val primaryUrl = urlList.first()
            val urlKey = addr["url_key"]?.asStringOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { "${it}|${hintCodec.name}|${w ?: 0}x${h ?: 0}" }
                ?: normalizeAssetKey(primaryUrl)
            if (!seenKeys.add(urlKey)) return@forEach

            candidates += MediaFormat(
                id = "dy_$field",
                formatLabel = buildDouyinLabel(w, h, null, hintCodec, null, DynamicRange.UNKNOWN, field),
                videoUrl = primaryUrl,
                backupUrls = urlList.drop(1),
                deliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
                httpHeaders = headers,
                watermarkStatus = if (primaryUrl.contains("/playwm/")) WatermarkStatus.HAS_WATERMARK else WatermarkStatus.NO_WATERMARK,
                declared = DeclaredMediaMetadata(
                    width = w,
                    height = h,
                    videoCodec = hintCodec,
                    container = "mp4",
                    fileSizeBytes = addr["data_size"]?.asLongOrNull()?.takeIf { it > 0 },
                    durationMs = durationMs
                ),
                isMasterSource = isMasterCdnUrl(primaryUrl),
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(primaryUrl),
                sourceNote = "Douyin $field"
            )
        }

        if (candidates.isEmpty()) return null

        // Probe top 4 candidates via HTTP Range so declared values are verified against real MP4 headers
        val enriched = if (enableRemoteHeaderProbe) {
            val preRanked = formatSelector.rankFormats(candidates)
            val topIds = preRanked.take(4).map { it.id }.toSet()
            coroutineScope {
                preRanked.map { fmt ->
                    if (fmt.id in topIds) {
                        async {
                            val probed = mediaInspector.probeRemoteMp4(fmt.videoUrl, fmt.httpHeaders)
                            if (probed != null) fmt.copy(probed = probed) else fmt
                        }
                    } else {
                        async { fmt }
                    }
                }.awaitAll()
            }
        } else {
            candidates
        }

        return MediaItem(
            id = awemeId,
            platform = Platform.DOUYIN,
            authContext = authContext,
            sourceUrl = sourceUrl,
            canonicalUrl = canonicalUrl,
            title = desc.ifBlank { "Douyin_$awemeId" },
            description = desc,
            authorName = authorName,
            authorId = authorId,
            coverUrl = coverUrl,
            durationMs = durationMs,
            createdAtEpochSec = createTime,
            formats = formatSelector.rankFormats(enriched)
        )
    }

    private suspend fun extractFromSharePage(
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        preferNotePath: Boolean,
        notices: MutableList<ExtractionNotice>
    ): ExtractionResult {
        val shareBases = listOf(sharePageBaseUrl, fallbackSharePageBaseUrl).distinct()
        val pathKinds = if (preferNotePath) listOf("note", "video") else listOf("video", "note")
        var routerJsonStr: String? = null
        var lastError: ExtractorError? = null

        outer@ for (base in shareBases) {
            for (kind in pathKinds) {
                val shareUrl = "$base/share/$kind/$awemeId/"
                try {
                    val req = Request.Builder()
                        .url(shareUrl)
                        .header("User-Agent", YuaHttpClientFactory.MOBILE_SAFARI_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .get()
                        .build()
                    val html = httpClient.newCall(req).execute().use { resp ->
                        if (resp.code == 429) {
                            lastError = ExtractorError.RateLimited("Douyin rate limited share page request (HTTP 429)")
                            return@use null
                        }
                        if (!resp.isSuccessful) {
                            lastError = ExtractorError.NetworkError("Douyin share page returned HTTP ${resp.code}")
                            return@use null
                        }
                        resp.body?.string().orEmpty()
                    }
                    if (!html.isNullOrBlank()) {
                        val extracted = extractRouterDataJson(html)
                        if (extracted != null) {
                            routerJsonStr = extracted
                            break@outer
                        } else {
                            lastError = ExtractorError.ParseError(
                                "Unable to locate _ROUTER_DATA in Douyin share page ($base)"
                            )
                        }
                    }
                } catch (e: IOException) {
                    lastError = ExtractorError.NetworkError("Network error fetching Douyin share page: ${e.message}", e)
                }
            }
        }

        if (routerJsonStr == null) {
            return ExtractionResult.Failure(
                lastError ?: ExtractorError.ParseError("Unable to locate _ROUTER_DATA in Douyin share page")
            )
        }

        val root = try {
            json.parseToJsonElement(routerJsonStr).jsonObject
        } catch (e: Exception) {
            return ExtractionResult.Failure(ExtractorError.ParseError("Failed to parse Douyin _ROUTER_DATA JSON", e))
        }

        val loaderData = root["loaderData"]?.asObjectOrNull()
            ?: return ExtractionResult.Failure(ExtractorError.ParseError("Missing loaderData in Douyin _ROUTER_DATA"))

        val videoInfoRes = loaderData.values
            .mapNotNull { it.asObjectOrNull()?.get("videoInfoRes")?.asObjectOrNull() }
            .firstOrNull()
            ?: return ExtractionResult.Failure(ExtractorError.ParseError("Missing videoInfoRes in Douyin _ROUTER_DATA"))

        val item = videoInfoRes["item_list"]?.asArrayOrNull()?.firstOrNull()?.asObjectOrNull()
        if (item == null) {
            val filterReason = videoInfoRes["filter_list"]?.asArrayOrNull()?.firstOrNull()?.asObjectOrNull()
                ?.get("detail_msg")?.asStringOrNull()
            return ExtractionResult.Failure(
                ExtractorError.ContentUnavailable(filterReason ?: "Douyin post $awemeId is unavailable, deleted, or private")
            )
        }

        // Photo-Note / Slides post detection: check `images[]` BEFORE touching `video`!
        // On Douyin photo-notes, `video.play_addr.uri` is typically the background audio M4A/MP3 URL,
        // NOT a video stream. Never misclassify music or cover images as a video!
        val imagesArr = item["images"]?.asArrayOrNull().orEmpty()
        if (imagesArr.isNotEmpty()) {
            val noteCanonical = if (canonicalUrl.contains("/video/")) canonicalUrl.replace("/video/", "/note/") else canonicalUrl
            val noteItem = parseDouyinPhotoNoteItem(
                item = item,
                awemeId = awemeId,
                sourceUrl = sourceUrl,
                canonicalUrl = noteCanonical,
                authContext = AuthContext.ANONYMOUS,
                notices = notices
            )
            return if (noteItem != null) {
                ExtractionResult.Success(items = listOf(noteItem), notices = noteItem.notices)
            } else {
                ExtractionResult.Failure(
                    ExtractorError.ContentUnavailable("No downloadable photos found in Douyin photo post $awemeId")
                )
            }
        }

        val video = item["video"]?.asObjectOrNull()
            ?: return ExtractionResult.Failure(ExtractorError.ContentUnavailable("Post $awemeId does not contain downloadable video or photos"))

        val desc = item["desc"]?.asStringOrNull()?.trim().orEmpty()
        val author = item["author"]?.asObjectOrNull()
        val authorName = author?.get("nickname")?.asStringOrNull().orEmpty()
        val authorId = author?.get("uid")?.asStringOrNull() ?: author?.get("sec_uid")?.asStringOrNull().orEmpty()
        val declaredW = video["width"]?.asIntOrNull()
        val declaredH = video["height"]?.asIntOrNull()
        val durationMs = video["duration"]?.asLongOrNull()?.takeIf { it > 0 }
        val createTime = item["create_time"]?.asLongOrNull()
        val coverUrl = extractBestCoverUrl(video)

        val playAddr = video["play_addr"]?.asObjectOrNull()
        val videoUri = playAddr?.get("uri")?.asStringOrNull()
        val rawPlayUrls = playAddr?.let { extractUrlList(it) }.orEmpty()

        val formats = mutableListOf<MediaFormat>()
        val seenAssetKeys = linkedSetOf<String>()

        // If share page already populated bit_rate[], include those too
        val shareBitRates = video["bit_rate"]?.asArrayOrNull().orEmpty()
        if (shareBitRates.isNotEmpty()) {
            parseAwemeDetailObject(
                detail = item,
                awemeId = awemeId,
                sourceUrl = sourceUrl,
                canonicalUrl = canonicalUrl,
                authContext = AuthContext.ANONYMOUS
            )?.formats?.forEach { fmt ->
                if (seenAssetKeys.add(normalizeAssetKey(fmt.videoUrl))) {
                    formats += fmt
                }
            }
        }

        // Discover ALL anonymous watermark-free ratio endpoints:
        // `default` resolves Douyin's master bucket `/tos-cn-v-` (2K / 4K / 60fps / 10-bit HEVC / high bitrate!)
        // while `1080p`, `720p`, `540p`, `4k` uncover all distinct transcode tiers.
        val discovered = discoverRatioStreams(
            videoUri = videoUri,
            rawPlayUrls = rawPlayUrls,
            ratios = ANONYMOUS_PLAY_RATIOS,
            declaredW = declaredW,
            declaredH = declaredH,
            durationMs = durationMs
        )
        for (fmt in discovered) {
            if (seenAssetKeys.add(normalizeAssetKey(fmt.videoUrl))) {
                formats += fmt
            }
        }

        if (formats.isEmpty()) {
            return ExtractionResult.Failure(
                ExtractorError.ContentUnavailable("No playable video streams found for Douyin video $awemeId")
            )
        }

        if (formats.none { it.probed != null }) {
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.SOME_FORMATS_UNPROBED,
                message = "Could not probe MP4 headers remotely; codec, FPS, and resolution may be incomplete until download finishes."
            )
        }

        if (formats.any { it.probed?.isPartialHeaderProbe == true }) {
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.PARTIAL_MOOV_PROBED,
                message = "One or more high-bitrate streams have large MP4 metadata headers; resolution and codec were verified via bounded header probe."
            )
        }

        val ranked = formatSelector.rankFormats(formats)
        val masterFormat = ranked.firstOrNull { it.isMasterSource }
        if (masterFormat != null) {
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.MASTER_STREAM_DISCOVERED,
                message = "Discovered Douyin anonymous master source stream (${masterFormat.qualityTierLabel}, no login required).",
                detailArg = masterFormat.qualityTierLabel
            )
        } else {
            val topShort = ranked.firstOrNull()?.shortEdge ?: 0
            val declaredShort = if (declaredW != null && declaredH != null) minOf(declaredW, declaredH) else 0
            if (declaredShort == 0 || topShort < declaredShort || topShort <= 1080) {
                notices += ExtractionNotice(
                    code = ExtractionNoticeCode.LOGIN_MAY_UNLOCK_HIGHER_QUALITY,
                    message = "This video did not expose an anonymous master stream; signing in may unlock additional tiers if provided by Douyin."
                )
            }
        }

        val mediaItem = MediaItem(
            id = awemeId,
            platform = Platform.DOUYIN,
            mediaType = MediaType.VIDEO,
            authContext = AuthContext.ANONYMOUS,
            sourceUrl = sourceUrl,
            canonicalUrl = canonicalUrl,
            title = desc.ifBlank { "Douyin_$awemeId" },
            description = desc,
            authorName = authorName,
            authorId = authorId,
            coverUrl = coverUrl,
            durationMs = durationMs ?: ranked.firstOrNull()?.effectiveDurationMs,
            createdAtEpochSec = createTime,
            formats = ranked,
            hasPlatformVideo = true,
            notices = notices.toList()
        )

        return ExtractionResult.Success(items = listOf(mediaItem), notices = notices.toList())
    }

    /**
     * Parses a Douyin photo-note / slides item (`images[]` non-empty):
     * - Preserves exact photo order and duplicate image slots (never inflates count via CDN mirrors)
     * - Discovers unresized original-resolution signed URLs (`~q80.jpeg`/`~q80.webp`) inside `img_bitrate`
     * - Extracts background music (`music.play_url` or `video.play_addr.uri` when it is an HTTP audio URL)
     * - Checks whether a real platform-rendered video track exists; never pretends music or cover is a video
     */
    internal suspend fun parseDouyinPhotoNoteItem(
        item: JsonObject,
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        authContext: AuthContext,
        notices: MutableList<ExtractionNotice>
    ): MediaItem? {
        val imagesArr = item["images"]?.asArrayOrNull().orEmpty()
        if (imagesArr.isEmpty()) return null

        val desc = item["desc"]?.asStringOrNull()?.trim().orEmpty()
        val author = item["author"]?.asObjectOrNull()
        val authorName = author?.get("nickname")?.asStringOrNull().orEmpty()
        val authorId = author?.get("uid")?.asStringOrNull() ?: author?.get("sec_uid")?.asStringOrNull().orEmpty()
        val createTime = item["create_time"]?.asLongOrNull()
        val videoObj = item["video"]?.asObjectOrNull()
        val musicObj = item["music"]?.asObjectOrNull()
        val mobileHeaders = mapOf("User-Agent" to YuaHttpClientFactory.MOBILE_SAFARI_UA)

        // Step 1: Index `img_bitrate` for (a) unresized original URLs (~q80 / ~noop without shrink/water)
        // and (b) fast thumbnail URLs (~tplv-dy-shrink) keyed by photo `uri`.
        val originalUrlsByUri = linkedMapOf<String, MutableList<String>>()
        val thumbUrlByUri = linkedMapOf<String, String>()
        val imgBitrate = item["img_bitrate"]?.asArrayOrNull().orEmpty()
        for (gearEl in imgBitrate) {
            val gearObj = gearEl.asObjectOrNull() ?: continue
            val gearImgs = gearObj["images"]?.asArrayOrNull().orEmpty()
            for (gImgEl in gearImgs) {
                val gImg = gImgEl.asObjectOrNull() ?: continue
                val uri = gImg["uri"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: continue
                val urls = extractUrlList(gImg)
                for (u in urls) {
                    val lower = u.lowercase()
                    if (lower.contains("shrink") || lower.contains("resize")) {
                        thumbUrlByUri.putIfAbsent(uri, u)
                    } else if (!lower.contains("water") && !lower.contains("playwm")) {
                        val bucket = originalUrlsByUri.getOrPut(uri) { mutableListOf() }
                        if (u !in bucket) bucket += u
                    }
                }
            }
        }

        // Step 2: Build PhotoAssets in EXACT original order (preserving duplicate image slots!)
        val rawPhotos = mutableListOf<PhotoAsset>()
        val upgradedIndices = mutableListOf<Int>()

        for ((index, imgEl) in imagesArr.withIndex()) {
            val imgObj = imgEl.asObjectOrNull() ?: continue
            val uri = imgObj["uri"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
            val declW = imgObj["width"]?.asIntOrNull()?.takeIf { it > 0 }
            val declH = imgObj["height"]?.asIntOrNull()?.takeIf { it > 0 }
            val cleanUrls = extractUrlList(imgObj)
            val watermarkUrls = imgObj["download_url_list"]?.asArrayOrNull()
                ?.mapNotNull { it.asStringOrNull()?.trim()?.takeIf { s -> s.startsWith("http") } }
                .orEmpty()

            val variants = mutableListOf<ImageVariant>()

            // Tier 1: Unresized original signed URLs from `img_bitrate` (e.g., 3238x2160 instead of 2158x1440!)
            val origUrls = uri?.let { originalUrlsByUri[it] }.orEmpty()
            if (origUrls.isNotEmpty()) {
                upgradedIndices += index
                variants += groupImageUrlsIntoVariants(
                    urls = origUrls,
                    idPrefix = "dy_p${index + 1}_orig",
                    width = null, // true original dimensions exceed images[] declared dims; probed below
                    height = null,
                    resolutionSource = ValueSource.UNKNOWN,
                    watermarkStatus = WatermarkStatus.NO_WATERMARK,
                    isUnresizedOriginal = true,
                    headers = mobileHeaders,
                    sourceNote = "Douyin img_bitrate original (~q80)"
                )
            }

            // Tier 2: Watermark-free full-resolution `images[].url_list`
            if (cleanUrls.isNotEmpty()) {
                variants += groupImageUrlsIntoVariants(
                    urls = cleanUrls,
                    idPrefix = "dy_p${index + 1}_std",
                    width = declW,
                    height = declH,
                    resolutionSource = if (declW != null && declH != null) ValueSource.DECLARED else ValueSource.UNKNOWN,
                    watermarkStatus = WatermarkStatus.NO_WATERMARK,
                    isUnresizedOriginal = false,
                    headers = mobileHeaders,
                    sourceNote = "Douyin images.url_list"
                )
            }

            // Tier 3: Fallback to `download_url_list` ONLY if no watermark-free URLs exist
            if (variants.isEmpty() && watermarkUrls.isNotEmpty()) {
                variants += groupImageUrlsIntoVariants(
                    urls = watermarkUrls,
                    idPrefix = "dy_p${index + 1}_dl",
                    width = declW,
                    height = declH,
                    resolutionSource = if (declW != null && declH != null) ValueSource.DECLARED else ValueSource.UNKNOWN,
                    watermarkStatus = if (watermarkUrls.first().contains("water", ignoreCase = true)) {
                        WatermarkStatus.HAS_WATERMARK
                    } else {
                        WatermarkStatus.UNKNOWN
                    },
                    isUnresizedOriginal = false,
                    headers = mobileHeaders,
                    sourceNote = "Douyin images.download_url_list"
                )
            }

            if (variants.isEmpty()) continue

            // Optional per-photo Live Photo clip (`images[i].video`)
            val liveVideoUrl = imgObj["video"]?.asObjectOrNull()
                ?.get("play_addr")?.asObjectOrNull()
                ?.let { extractUrlList(it) }
                ?.firstOrNull { !it.contains("/playwm/", ignoreCase = true) }

            val thumb = uri?.let { thumbUrlByUri[it] }
                ?: cleanUrls.firstOrNull { it.contains(".webp", ignoreCase = true) }
                ?: variants.first().url

            val slotId = "dy_img_${index + 1}_${(uri ?: "slot").hashCode().toUInt().toString(16)}"
            rawPhotos += PhotoAsset(
                index = index,
                id = slotId,
                originUri = uri,
                thumbnailUrl = thumb,
                width = declW,
                height = declH,
                isAnimatedGif = variants.first().format == "gif",
                livePhotoVideoUrl = liveVideoUrl,
                livePhotoHeaders = if (liveVideoUrl != null) mobileHeaders else emptyMap(),
                variants = variants
            )
        }

        if (rawPhotos.isEmpty()) return null

        // Step 3: Bounded remote image header probe for unresized `img_bitrate` photos (at most 5 photos)
        // so true original dimensions (e.g. 3238x2160) are verified without downloading full images!
        val photos = if (enableRemoteHeaderProbe && upgradedIndices.isNotEmpty()) {
            val probeSet = upgradedIndices.take(6).toSet()
            coroutineScope {
                rawPhotos.map { photo ->
                    if (photo.index in probeSet) {
                        async {
                            val origVariants = photo.variants.filter { it.isUnresizedOriginal }
                            val firstOrig = origVariants.firstOrNull() ?: return@async photo
                            val probed = mediaInspector.probeRemoteImage(firstOrig.url, mobileHeaders)
                                ?: firstOrig.backupUrls.firstNotNullOfOrNull { mediaInspector.probeRemoteImage(it, mobileHeaders) }
                                ?: origVariants.drop(1).firstNotNullOfOrNull { mediaInspector.probeRemoteImage(it.url, mobileHeaders) }
                            if (probed?.width != null && probed.height != null) {
                                val updatedVariants = photo.variants.map { v ->
                                    if (v.isUnresizedOriginal) {
                                        val sizeForThis = if (v.url == firstOrig.url) probed.fileSizeBytes else v.fileSizeBytes
                                        v.copy(
                                            width = probed.width,
                                            height = probed.height,
                                            resolutionSource = ValueSource.PROBED,
                                            fileSizeBytes = sizeForThis,
                                            label = buildPhotoVariantLabel(v.format, probed.width, probed.height, true)
                                        )
                                    } else v
                                }
                                photo.copy(width = probed.width, height = probed.height, variants = updatedVariants)
                            } else {
                                photo
                            }
                        }
                    } else {
                        async { photo }
                    }
                }.awaitAll()
            }
        } else {
            rawPhotos
        }

        if (upgradedIndices.isNotEmpty() && upgradedIndices.size < photos.size) {
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.DOUYIN_PARTIAL_ORIGINAL_IMAGES,
                message = "Discovered unresized original image sources for ${upgradedIndices.size} of ${photos.size} photos.",
                detailArg = "${upgradedIndices.size}/${photos.size}"
            )
        }

        // Step 4: Extract background music (`music.play_url` or `video.play_addr.uri` when it is an HTTP audio URL)
        val audioTrack = extractDouyinNoteAudio(musicObj, videoObj, awemeId, mobileHeaders)

        // Step 5: Check if platform actually provided a REAL video stream alongside the photos
        // (ONLY real video bit_rate tracks with width>0 & height>0, or a non-HTTP video_id that probes as video!)
        val platformVideoFormats = extractDouyinNotePlatformVideo(
            item = item,
            videoObj = videoObj,
            awemeId = awemeId,
            sourceUrl = sourceUrl,
            canonicalUrl = canonicalUrl,
            authContext = authContext
        )

        val mediaType = if (platformVideoFormats.isNotEmpty()) MediaType.MIXED else MediaType.PHOTO_NOTE
        if (platformVideoFormats.isEmpty()) {
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.PHOTO_POST_NO_PLATFORM_VIDEO,
                message = "Douyin did not provide a rendered video for this photo post; original photos and music can be downloaded directly."
            )
        }

        val coverUrl = photos.firstOrNull()?.thumbnailUrl
            ?: photos.firstOrNull()?.bestVariant?.url
            ?: videoObj?.let { extractBestCoverUrl(it) }

        return MediaItem(
            id = awemeId,
            platform = Platform.DOUYIN,
            mediaType = mediaType,
            authContext = authContext,
            sourceUrl = sourceUrl,
            canonicalUrl = canonicalUrl,
            title = desc.ifBlank { "Douyin_$awemeId" },
            description = desc,
            authorName = authorName,
            authorId = authorId,
            coverUrl = coverUrl,
            durationMs = audioTrack?.durationMs ?: platformVideoFormats.firstOrNull()?.effectiveDurationMs,
            createdAtEpochSec = createTime,
            formats = formatSelector.rankFormats(platformVideoFormats),
            photos = photos,
            audioTrack = audioTrack,
            hasPlatformVideo = platformVideoFormats.isNotEmpty(),
            notices = notices.toList()
        )
    }

    private suspend fun extractDouyinNoteAudio(
        musicObj: JsonObject?,
        videoObj: JsonObject?,
        awemeId: String,
        headers: Map<String, String>
    ): AudioAsset? {
        val candidateUrls = linkedSetOf<String>()

        // Source 1: `music.play_url.url_list` or `music.play_url.uri` (present in Web Detail & some share pages)
        val musicPlayUrl = musicObj?.get("play_url")?.asObjectOrNull()
        if (musicPlayUrl != null) {
            extractUrlList(musicPlayUrl).forEach { candidateUrls += it }
            musicPlayUrl["uri"]?.asStringOrNull()?.takeIf { isHttpUrl(it) }?.let { candidateUrls += it }
        }

        // Source 2: `video.play_addr.uri` when it is an HTTP URL (Douyin share/note stores the BGM M4A/MP3 URL here!)
        val playAddrUri = videoObj?.get("play_addr")?.asObjectOrNull()?.get("uri")?.asStringOrNull()?.trim()
        if (!playAddrUri.isNullOrBlank() && isHttpUrl(playAddrUri)) {
            candidateUrls += playAddrUri
        }

        if (candidateUrls.isEmpty()) return null

        val primaryUrl = candidateUrls.first()
        val backupUrls = candidateUrls.drop(1)
        val musicTitle = musicObj?.get("title")?.asStringOrNull()?.trim().orEmpty()
        val musicAuthor = musicObj?.get("author")?.asStringOrNull()?.trim().orEmpty()
        val musicId = musicObj?.get("mid")?.asStringOrNull()
            ?: musicObj?.get("id_str")?.asStringOrNull()
            ?: "dy_audio_$awemeId"
        val rawDur = musicObj?.get("duration")?.asLongOrNull()?.takeIf { it > 0 }
        val declaredDurationMs = rawDur?.let { if (it > 10_000L) it else it * 1000L }
        val musicCover = musicObj?.get("cover_hd")?.asObjectOrNull()?.let { extractUrlList(it).firstOrNull() }
            ?: musicObj?.get("cover_large")?.asObjectOrNull()?.let { extractUrlList(it).firstOrNull() }

        val probed = if (enableRemoteHeaderProbe) {
            mediaInspector.probeRemoteAudio(primaryUrl, headers)
        } else null

        val ext = ImageHeaderParser.extensionForFormat(
            format = probed?.container,
            mimeType = null,
            fallbackUrl = primaryUrl
        ).takeIf { it in setOf("m4a", "mp3", "aac", "ogg", "flac") } ?: "m4a"
        val mime = ImageHeaderParser.mimeForExtension(ext)
        val codec = probed?.audioCodec?.takeIf { it != AudioCodec.UNKNOWN } ?: when (ext) {
            "mp3" -> AudioCodec.MP3
            "ogg" -> AudioCodec.OPUS
            "flac" -> AudioCodec.FLAC
            else -> AudioCodec.AAC
        }

        return AudioAsset(
            id = "dy_audio_$musicId",
            title = musicTitle.ifBlank { "Douyin Audio" },
            author = musicAuthor,
            url = primaryUrl,
            backupUrls = backupUrls,
            coverUrl = musicCover,
            durationMs = probed?.durationMs ?: declaredDurationMs,
            audioCodec = codec,
            container = ext,
            mimeType = mime,
            bitrateBps = probed?.audioBitrateBps ?: probed?.totalBitrateBps,
            sampleRateHz = probed?.audioSampleRateHz,
            channels = probed?.audioChannels,
            fileSizeBytes = probed?.fileSizeBytes,
            httpHeaders = headers,
            sourceNote = if (musicPlayUrl != null) "Douyin music.play_url" else "Douyin note audio stream"
        )
    }

    private suspend fun extractDouyinNotePlatformVideo(
        item: JsonObject,
        videoObj: JsonObject?,
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        authContext: AuthContext
    ): List<MediaFormat> {
        if (videoObj == null) return emptyList()
        val bitRates = videoObj["bit_rate"]?.asArrayOrNull().orEmpty()
        if (bitRates.isNotEmpty()) {
            // Only keep genuine video tracks (width > 0 && height > 0)
            val parsed = parseVideoBitRatesOnly(item, videoObj, awemeId, sourceUrl, canonicalUrl, authContext)
            if (parsed.isNotEmpty()) return parsed
        }
        // Only try `/aweme/v1/play/` if `video.play_addr.uri` is a real non-HTTP video ID
        val videoUri = videoObj["play_addr"]?.asObjectOrNull()?.get("uri")?.asStringOrNull()?.trim()
        val videoDur = videoObj["duration"]?.asLongOrNull()?.takeIf { it > 0 }
        if (!videoUri.isNullOrBlank() && !isHttpUrl(videoUri) && videoDur != null) {
            val discovered = discoverRatioStreams(
                videoUri = videoUri,
                rawPlayUrls = emptyList(),
                ratios = listOf("default", "1080p", "720p"),
                declaredW = videoObj["width"]?.asIntOrNull(),
                declaredH = videoObj["height"]?.asIntOrNull(),
                durationMs = videoDur
            )
            // Require verified video track (never accidentally accept audio-only MP4 as platform video)
            return discovered.filter { fmt ->
                val p = fmt.probed
                if (p != null) p.hasVideoTrack && (p.width ?: 0) > 0 && (p.height ?: 0) > 0
                else (fmt.declared.width ?: 0) > 0 && (fmt.declared.height ?: 0) > 0
            }
        }
        return emptyList()
    }

    private fun parseVideoBitRatesOnly(
        detail: JsonObject,
        video: JsonObject,
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        authContext: AuthContext
    ): List<MediaFormat> {
        val durationMs = video["duration"]?.asLongOrNull()?.takeIf { it > 0 }
        val headers = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$webDetailBaseUrl/"
        )
        val candidates = mutableListOf<MediaFormat>()
        val seen = linkedSetOf<String>()
        val bitRates = video["bit_rate"]?.asArrayOrNull().orEmpty()
        for ((index, el) in bitRates.withIndex()) {
            val brObj = el.asObjectOrNull() ?: continue
            val playAddr = brObj["play_addr"]?.asObjectOrNull() ?: continue
            val urlList = extractUrlList(playAddr)
            if (urlList.isEmpty()) continue
            val w = playAddr["width"]?.asIntOrNull() ?: 0
            val h = playAddr["height"]?.asIntOrNull() ?: 0
            if (w <= 0 || h <= 0) continue
            val primaryUrl = urlList.first()
            if (!seen.add(normalizeAssetKey(primaryUrl))) continue
            val gearName = brObj["gear_name"]?.asStringOrNull() ?: "tier_$index"
            val vcodec = if (brObj["is_h265"]?.asIntOrNull() == 1 || gearName.contains("265", true)) VideoCodec.HEVC else VideoCodec.H264
            val fps = brObj["FPS"]?.asDoubleOrNull() ?: brObj["fps"]?.asDoubleOrNull()
            candidates += MediaFormat(
                id = "dy_note_vid_${gearName}_$index",
                formatLabel = buildDouyinLabel(w, h, fps, vcodec, null, DynamicRange.UNKNOWN, gearName),
                videoUrl = primaryUrl,
                backupUrls = urlList.drop(1),
                deliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
                httpHeaders = headers,
                watermarkStatus = if (primaryUrl.contains("/playwm/")) WatermarkStatus.HAS_WATERMARK else WatermarkStatus.NO_WATERMARK,
                declared = DeclaredMediaMetadata(
                    width = w,
                    height = h,
                    fps = fps,
                    videoCodec = vcodec,
                    audioCodec = AudioCodec.AAC,
                    totalBitrateBps = brObj["bit_rate"]?.asLongOrNull()?.takeIf { it > 0 },
                    container = "mp4",
                    fileSizeBytes = playAddr["data_size"]?.asLongOrNull()?.takeIf { it > 0 },
                    durationMs = durationMs
                ),
                isMasterSource = isMasterCdnUrl(primaryUrl),
                urlExpiresAtEpochSec = parseUrlExpiryEpochSec(primaryUrl),
                sourceNote = "Douyin note platform video ($gearName)"
            )
        }
        return candidates
    }

    private fun groupImageUrlsIntoVariants(
        urls: List<String>,
        idPrefix: String,
        width: Int?,
        height: Int?,
        resolutionSource: ValueSource,
        watermarkStatus: WatermarkStatus,
        isUnresizedOriginal: Boolean,
        headers: Map<String, String>,
        sourceNote: String
    ): List<ImageVariant> {
        // Collapse CDN mirror hosts of the SAME image format into backupUrls (never inflate photo count!)
        val byFormat = linkedMapOf<String, MutableList<String>>()
        for (u in urls) {
            val fmt = detectImageFormatFromUrl(u)
            val list = byFormat.getOrPut(fmt) { mutableListOf() }
            if (u !in list) list += u
        }
        // Order formats by compatibility & fidelity: png -> jpeg -> webp -> heic -> gif -> other
        val order = listOf("png", "jpeg", "webp", "heic", "avif", "gif")
        val sortedFormats = byFormat.keys.sortedBy { k ->
            val idx = order.indexOf(k)
            if (idx >= 0) idx else order.size
        }
        return sortedFormats.map { fmt ->
            val groupUrls = byFormat[fmt].orEmpty()
            ImageVariant(
                id = "${idPrefix}_$fmt",
                label = buildPhotoVariantLabel(fmt, width, height, isUnresizedOriginal),
                url = groupUrls.first(),
                backupUrls = groupUrls.drop(1),
                width = width,
                height = height,
                resolutionSource = resolutionSource,
                format = fmt,
                mimeType = ImageHeaderParser.mimeForExtension(if (fmt == "jpeg") "jpg" else fmt),
                watermarkStatus = watermarkStatus,
                isUnresizedOriginal = isUnresizedOriginal,
                httpHeaders = headers,
                sourceNote = sourceNote
            )
        }
    }

    private suspend fun discoverRatioStreams(
        videoUri: String?,
        rawPlayUrls: List<String>,
        ratios: List<String>,
        declaredW: Int?,
        declaredH: Int?,
        durationMs: Long?
    ): List<MediaFormat> {
        val mobileHeaders = mapOf("User-Agent" to YuaHttpClientFactory.MOBILE_SAFARI_UA)
        val candidateRequests = mutableListOf<Triple<String, String, WatermarkStatus>>()
        if (!videoUri.isNullOrBlank()) {
            for (ratio in ratios) {
                candidateRequests += Triple(
                    "play_$ratio",
                    "$playApiBaseUrl/aweme/v1/play/?video_id=$videoUri&ratio=$ratio&line=0",
                    WatermarkStatus.NO_WATERMARK
                )
            }
        } else if (rawPlayUrls.isNotEmpty()) {
            val first = rawPlayUrls.first()
            val noWm = first.replace("/playwm/", "/play/")
            candidateRequests += Triple(
                "play_direct",
                noWm,
                if (noWm.contains("/playwm/")) WatermarkStatus.HAS_WATERMARK else WatermarkStatus.NO_WATERMARK
            )
        }

        if (candidateRequests.isEmpty()) return emptyList()

        // Resolve redirects in parallel (discarding any HTTP 4xx/5xx unsupported ratios)
        val resolvedCandidates = coroutineScope {
            candidateRequests.map { (tag, endpointUrl, expectedWm) ->
                async {
                    val cdnUrl = resolvePlayEndpointUrl(endpointUrl) ?: return@async null
                    Triple(tag, cdnUrl, expectedWm)
                }
            }.awaitAll().filterNotNull()
        }

        // Collapse ONLY truly identical CDN object paths while keeping mirrors as backupUrls
        data class UniqueCandidate(
            val tag: String,
            val primaryUrl: String,
            val backupUrls: MutableList<String>,
            val expectedWm: WatermarkStatus
        )

        val uniqueByAssetPath = linkedMapOf<String, UniqueCandidate>()
        for ((tag, cdnUrl, expectedWm) in resolvedCandidates) {
            val key = normalizeAssetKey(cdnUrl)
            val existing = uniqueByAssetPath[key]
            if (existing == null) {
                uniqueByAssetPath[key] = UniqueCandidate(tag, cdnUrl, mutableListOf(), expectedWm)
            } else if (cdnUrl != existing.primaryUrl && cdnUrl !in existing.backupUrls) {
                existing.backupUrls += cdnUrl
            }
        }

        // Probe every unique CDN stream via bounded HTTP Range moov header parser
        return coroutineScope {
            uniqueByAssetPath.values.map { candidate ->
                async {
                    val probed: ProbedMediaMetadata? = if (enableRemoteHeaderProbe) {
                        mediaInspector.probeRemoteMp4(candidate.primaryUrl, mobileHeaders)
                    } else null

                    val isMaster = isMasterCdnUrl(candidate.primaryUrl)
                    val probedDur = probed?.durationMs
                    val watermarkStatus = when {
                        candidate.primaryUrl.contains("/mps/realtime/", ignoreCase = true) ||
                            candidate.primaryUrl.contains("/playwm/", ignoreCase = true) ->
                            WatermarkStatus.HAS_WATERMARK
                        candidate.expectedWm == WatermarkStatus.NO_WATERMARK &&
                            (probedDur == null || durationMs == null || (probedDur - durationMs) < 2000L) ->
                            WatermarkStatus.NO_WATERMARK
                        else -> WatermarkStatus.UNKNOWN
                    }

                    val label = if (probed?.width != null && probed.height != null) {
                        buildDouyinLabel(
                            width = probed.width,
                            height = probed.height,
                            fps = probed.fps,
                            codec = probed.videoCodec,
                            bitDepth = probed.videoBitDepth,
                            hdr = probed.dynamicRange,
                            fallbackTag = candidate.tag
                        )
                    } else {
                        "Douyin (${candidate.tag})"
                    }

                    MediaFormat(
                        id = "dy_${candidate.tag}",
                        formatLabel = label,
                        videoUrl = candidate.primaryUrl,
                        backupUrls = candidate.backupUrls,
                        deliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
                        httpHeaders = mobileHeaders,
                        watermarkStatus = watermarkStatus,
                        declared = DeclaredMediaMetadata(
                            // Never lie by stamping video.width/height onto a transcode tier;
                            // real resolution/codec/FPS/bitrate come strictly from probed MP4 headers.
                            container = "mp4",
                            durationMs = durationMs
                        ),
                        probed = probed,
                        isMasterSource = isMaster,
                        urlExpiresAtEpochSec = parseUrlExpiryEpochSec(candidate.primaryUrl),
                        sourceNote = when {
                            isMaster -> "Douyin CDN master (${candidate.tag})"
                            probed?.width != null && declaredW != null &&
                                minOf(probed.width!!, probed.height!!) < minOf(declaredW, declaredH ?: declaredW) ->
                                "Douyin CDN (${candidate.tag}) — probed ${probed.width}x${probed.height} (post declared ${declaredW}x${declaredH})"
                            else -> "Douyin CDN (${candidate.tag})"
                        }
                    )
                }
            }.awaitAll()
        }
    }

    /**
     * Resolves a Douyin `/aweme/v1/play/` redirect chain using `Range: bytes=0-0` so we never
     * trigger a full-file transfer during redirect discovery, and returns null if the ratio
     * endpoint responds with HTTP 4xx/5xx.
     */
    private fun resolvePlayEndpointUrl(endpointUrl: String, maxHops: Int = 5): String? {
        var current = endpointUrl
        var redirected = false
        repeat(maxHops) {
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", YuaHttpClientFactory.MOBILE_SAFARI_UA)
                .header("Range", "bytes=0-0")
                .get()
                .build()
            val next = runCatching {
                noRedirectClient.newCall(req).execute().use { resp ->
                    val loc = resp.header("Location")
                    when {
                        resp.code in 300..399 && !loc.isNullOrBlank() -> {
                            redirected = true
                            val resolved = runCatching { URI(current).resolve(loc).toString() }.getOrDefault(loc)
                            // Stop immediately once redirected onto a Douyin video object URL;
                            // avoids an unnecessary extra request before MediaInspector probes it.
                            if (resolved.contains("/video/tos/", ignoreCase = true)) {
                                return resolved
                            }
                            resolved
                        }
                        resp.code in 200..299 || resp.code == 416 -> return current
                        else -> return if (redirected && current.contains("/video/", ignoreCase = true)) current else null
                    }
                }
            }.getOrNull() ?: return null
            current = next
        }
        return current
    }

    companion object {
        private val ANONYMOUS_PLAY_RATIOS = listOf("default", "1080p", "720p", "540p", "4k")
        private val awemeIdRegex = Regex("""/(?:video|note|slides)/(\d{15,22})""")
        private val modalIdRegex = Regex("""[?&]modal_id=(\d{15,22})""")
        private val rawIdRegex = Regex("""^\s*(\d{15,22})\s*$""")
        private val routerDataRegex = Regex("""window\._ROUTER_DATA\s*=\s*(\{.*?\})\s*</script>""", setOf(RegexOption.DOT_MATCHES_ALL))
        private val expiryParamRegex = Regex("""[?&](?:x-expires|expires|dy_q)=(\d{9,11})\b""", RegexOption.IGNORE_CASE)

        fun isHttpUrl(raw: String): Boolean =
            raw.startsWith("https://", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true)

        fun detectImageFormatFromUrl(url: String): String {
            val path = url.substringBefore('?').lowercase()
            return when {
                path.endsWith(".jpeg") || path.endsWith(".jpg") -> "jpeg"
                path.endsWith(".webp") -> "webp"
                path.endsWith(".png") -> "png"
                path.endsWith(".gif") -> "gif"
                path.endsWith(".heic") || path.endsWith(".heif") -> "heic"
                path.endsWith(".avif") -> "avif"
                else -> "webp"
            }
        }

        fun buildPhotoVariantLabel(format: String?, width: Int?, height: Int?, isUnresizedOriginal: Boolean): String {
            val fmtLabel = when (format?.lowercase()) {
                "jpeg", "jpg" -> "JPEG"
                "webp" -> "WebP"
                "png" -> "PNG"
                "gif" -> "GIF"
                "heic" -> "HEIC"
                "avif" -> "AVIF"
                else -> format?.uppercase() ?: "IMG"
            }
            val resPart = if (width != null && height != null && width > 0 && height > 0) "${width}x${height}" else null
            return buildString {
                if (isUnresizedOriginal) append("Original ")
                if (resPart != null) {
                    append(resPart)
                    append(" ")
                }
                append(fmtLabel)
            }.trim()
        }

        fun isTikTokUrl(url: String): Boolean {
            val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            return host == "tiktok.com" || host.endsWith(".tiktok.com")
        }

        fun isShortDouyinUrl(url: String): Boolean {
            val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            return host == "v.douyin.com"
        }

        fun looksLikeRawDouyinId(input: String): Boolean = rawIdRegex.matches(input)

        fun extractAwemeId(url: String): String? {
            awemeIdRegex.find(url)?.groupValues?.getOrNull(1)?.let { return it }
            modalIdRegex.find(url)?.groupValues?.getOrNull(1)?.let { return it }
            return null
        }

        fun extractRouterDataJson(html: String): String? =
            routerDataRegex.find(html)?.groupValues?.getOrNull(1)

        fun isMasterCdnUrl(url: String): Boolean =
            url.contains("/tos-cn-v-", ignoreCase = true)

        fun normalizeAssetKey(url: String): String {
            val noQuery = url.substringBefore('?')
            val videoIdx = noQuery.indexOf("/video/")
            if (videoIdx >= 0) return noQuery.substring(videoIdx)
            val path = runCatching { URI(noQuery).path }.getOrNull()
            return if (!path.isNullOrBlank()) path else noQuery
        }

        fun parseUrlExpiryEpochSec(url: String): Long? =
            expiryParamRegex.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()

        private fun parseDouyinDynamicRange(hdrType: String?, hdrBit: String?): DynamicRange {
            val combined = "${hdrType.orEmpty()} ${hdrBit.orEmpty()}".lowercase()
            return when {
                combined.contains("dolby") -> DynamicRange.DOLBY_VISION
                combined.contains("hdr10") || combined.contains("pq") || hdrType == "1" -> DynamicRange.HDR10
                combined.contains("hlg") || hdrType == "2" -> DynamicRange.HLG
                hdrBit == "10" && !combined.contains("sdr") && combined.contains("hdr") -> DynamicRange.HDR_GENERIC
                hdrType == "0" || combined.contains("sdr") -> DynamicRange.SDR
                else -> DynamicRange.UNKNOWN
            }
        }

        private fun buildDouyinLabel(
            width: Int?,
            height: Int?,
            fps: Double?,
            codec: VideoCodec,
            bitDepth: Int?,
            hdr: DynamicRange,
            fallbackTag: String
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
                parts += fallbackTag
            }
            if (fps != null && fps > 0) {
                parts += "${fps.roundToInt()}fps"
            }
            if (codec != VideoCodec.UNKNOWN) {
                parts += codec.displayName.substringBefore(" ")
            }
            if (bitDepth != null && bitDepth >= 10) {
                parts += "${bitDepth}-bit"
            }
            if (hdr.isHdr) {
                parts += hdr.name
            }
            return parts.joinToString(" · ")
        }

        private fun extractBestCoverUrl(video: JsonObject): String? {
            val candidates = buildList {
                video["origin_cover"]?.asObjectOrNull()?.let { addAll(extractUrlList(it)) }
                video["cover"]?.asObjectOrNull()?.let { addAll(extractUrlList(it)) }
                video["dynamic_cover"]?.asObjectOrNull()?.let { addAll(extractUrlList(it)) }
            }
            return candidates.firstOrNull { !it.contains(".heic", ignoreCase = true) }
                ?: candidates.firstOrNull()
        }

        private fun extractUrlList(obj: JsonObject): List<String> =
            obj["url_list"]?.asArrayOrNull()
                ?.mapNotNull { it.asStringOrNull()?.takeIf { u -> u.startsWith("http") } }
                .orEmpty()

        private fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject
        private fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray
        private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull
        private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
        private fun JsonElement.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull
        private fun JsonElement.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    }
}
