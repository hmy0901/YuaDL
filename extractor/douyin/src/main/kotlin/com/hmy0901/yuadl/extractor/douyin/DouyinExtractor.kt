package com.hmy0901.yuadl.extractor.douyin

import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionNotice
import com.hmy0901.yuadl.core.model.ExtractionNoticeCode
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.StreamDeliveryType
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI

class DouyinExtractor(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient(),
    private val noRedirectClient: OkHttpClient = YuaHttpClientFactory.createNoRedirectClient(httpClient),
    private val cookieProvider: CookieProvider = InMemoryCookieProvider(),
    private val mediaInspector: MediaInspector = DefaultMediaInspector(httpClient),
    private val formatSelector: MediaFormatSelector = MediaFormatSelector(),
    private val enableRemoteHeaderProbe: Boolean = true,
    private val webDetailBaseUrl: String = "https://www.douyin.com",
    private val sharePageBaseUrl: String = "https://www.iesdouyin.com",
    private val playApiBaseUrl: String = "https://aweme.snssdk.com"
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val redirectResolver = RedirectResolver(noRedirectClient)

    suspend fun extract(rawInput: String): ExtractionResult = withContext(Dispatchers.IO) {
        val urls = ShareTextUrlExtractor.extractUrls(rawInput)
        val targetUrl = urls.firstOrNull { ShareTextUrlExtractor.detectPlatform(it) == Platform.DOUYIN }
            ?: urls.firstOrNull()
            ?: return@withContext ExtractionResult.Failure(
                ExtractorError.InvalidInput("No valid Douyin URL found in input")
            )

        if (isTikTokUrl(targetUrl)) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.UnsupportedUrl("TikTok is not supported in Phase 1; YuaDL currently supports Douyin (China) and Weibo only.")
            )
        }

        if (ShareTextUrlExtractor.detectPlatform(targetUrl) != Platform.DOUYIN && !looksLikeRawDouyinId(rawInput)) {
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
            ?: return@withContext ExtractionResult.Failure(
                ExtractorError.UnsupportedUrl("Could not extract Douyin video ID from URL: $resolvedUrl")
            )

        val canonicalUrl = "$webDetailBaseUrl/video/$awemeId"
        val userCookies = cookieProvider.getCookieHeader(Platform.DOUYIN)
        val notices = mutableListOf<ExtractionNotice>()

        // Path 1: Authenticated Douyin web detail API (unlocks full bit_rate[] / HEVC / 60fps / 2K / 4K if user logged in)
        if (!userCookies.isNullOrBlank()) {
            val webDetailItem = tryExtractFromWebDetailApi(
                awemeId = awemeId,
                sourceUrl = targetUrl,
                canonicalUrl = canonicalUrl,
                cookieHeader = userCookies
            )
            if (webDetailItem != null && webDetailItem.formats.isNotEmpty()) {
                val ranked = formatSelector.rankFormats(webDetailItem.formats)
                return@withContext ExtractionResult.Success(
                    items = listOf(webDetailItem.copy(formats = ranked, notices = notices)),
                    notices = notices
                )
            }
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.FALLBACK_SHARE_ENDPOINT_USED,
                message = "Douyin web detail API did not return stream details for current session; falling back to share metadata endpoint."
            )
        } else {
            notices += ExtractionNotice(
                code = ExtractionNoticeCode.LOGIN_MAY_UNLOCK_HIGHER_QUALITY,
                message = "Not signed in to Douyin. Public share endpoint provides watermark-free streams up to 1080p when available; signing in may unlock additional HEVC/60fps/2K/4K bitrate tiers."
            )
        }

        // Path 2: Public share page _ROUTER_DATA + watermark-free play endpoint resolution + real MP4 moov probing
        return@withContext extractFromSharePage(
            awemeId = awemeId,
            sourceUrl = targetUrl,
            canonicalUrl = canonicalUrl,
            notices = notices
        )
    }

    private suspend fun tryExtractFromWebDetailApi(
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String,
        cookieHeader: String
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
            parseAwemeDetailObject(detail, awemeId, sourceUrl, canonicalUrl)
        }.getOrNull()
    }

    internal suspend fun parseAwemeDetailObject(
        detail: JsonObject,
        awemeId: String,
        sourceUrl: String,
        canonicalUrl: String
    ): MediaItem? {
        val video = detail["video"]?.asObjectOrNull() ?: return null
        val desc = detail["desc"]?.asStringOrNull()?.trim().orEmpty()
        val author = detail["author"]?.asObjectOrNull()
        val authorName = author?.get("nickname")?.asStringOrNull().orEmpty()
        val authorId = author?.get("uid")?.asStringOrNull() ?: author?.get("sec_uid")?.asStringOrNull().orEmpty()
        val durationMs = video["duration"]?.asLongOrNull()?.takeIf { it > 0 }
        val createTime = detail["create_time"]?.asLongOrNull()
        val coverUrl = extractFirstUrl(video["origin_cover"]) ?: extractFirstUrl(video["cover"])

        val headers = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$webDetailBaseUrl/"
        )

        val candidates = mutableListOf<MediaFormat>()
        val seenKeys = linkedSetOf<String>()

        // Collect separate audio URLs if present (for DASH / width==0 audio entries)
        val audioOnlyEntries = mutableListOf<Pair<String, Long?>>()

        val bitRates = video["bit_rate"]?.asArrayOrNull().orEmpty()
        for ((index, el) in bitRates.withIndex()) {
            val brObj = el.asObjectOrNull() ?: continue
            val playAddr = brObj["play_addr"]?.asObjectOrNull() ?: continue
            val urlList = extractUrlList(playAddr)
            if (urlList.isEmpty()) continue
            val w = playAddr["width"]?.asIntOrNull() ?: 0
            val h = playAddr["height"]?.asIntOrNull() ?: 0
            val declaredBr = brObj["bit_rate"]?.asLongOrNull()

            // Filter audio-only DASH tracks (avoid downloading audio-only file as video!)
            if (w <= 0 || h <= 0) {
                audioOnlyEntries += urlList.first() to declaredBr
                continue
            }

            val gearName = brObj["gear_name"]?.asStringOrNull() ?: "tier_$index"
            val isH265 = (brObj["is_h265"]?.asIntOrNull() == 1) ||
                (brObj["is_bytevc1"]?.asIntOrNull() == 1) ||
                gearName.contains("265", ignoreCase = true) ||
                gearName.contains("hevc", ignoreCase = true) ||
                gearName.contains("bytevc1", ignoreCase = true)
            val codecStr = brObj["format"]?.asStringOrNull()
            val vcodec = when {
                gearName.contains("av1", ignoreCase = true) -> VideoCodec.AV1
                isH265 -> VideoCodec.HEVC
                else -> VideoCodec.fromString(codecStr).takeIf { it != VideoCodec.UNKNOWN } ?: VideoCodec.H264
            }
            val fps = brObj["FPS"]?.asDoubleOrNull() ?: brObj["fps"]?.asDoubleOrNull()
            val hdrType = brObj["HDR_type"]?.asStringOrNull() ?: brObj["hdr_type"]?.asStringOrNull()
            val hdrBit = brObj["HDR_bit"]?.asStringOrNull() ?: brObj["hdr_bit"]?.asStringOrNull()
            val dynamicRange = parseDouyinDynamicRange(hdrType, hdrBit)
            val dataSize = playAddr["data_size"]?.asLongOrNull()?.takeIf { it > 0 }
            val urlKey = playAddr["url_key"]?.asStringOrNull() ?: normalizeAssetKey(urlList.first())
            if (!seenKeys.add(urlKey)) continue

            val primaryUrl = urlList.first()
            val wmStatus = when {
                primaryUrl.contains("/playwm/") -> WatermarkStatus.HAS_WATERMARK
                else -> WatermarkStatus.NO_WATERMARK
            }

            candidates += MediaFormat(
                id = "dy_br_${gearName}_${index}",
                formatLabel = buildDouyinLabel(w, h, fps, vcodec, dynamicRange, gearName),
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
                    rawVideoCodec = if (isH265) "hevc" else "h264",
                    audioCodec = AudioCodec.AAC,
                    totalBitrateBps = declaredBr,
                    dynamicRange = dynamicRange,
                    container = "mp4",
                    fileSizeBytes = dataSize,
                    durationMs = durationMs
                ),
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
            val urlKey = addr["url_key"]?.asStringOrNull() ?: normalizeAssetKey(urlList.first())
            if (!seenKeys.add(urlKey)) return@forEach

            val primaryUrl = urlList.first()
            candidates += MediaFormat(
                id = "dy_$field",
                formatLabel = buildDouyinLabel(w, h, null, hintCodec, DynamicRange.UNKNOWN, field),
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
                sourceNote = "Douyin $field"
            )
        }

        if (candidates.isEmpty()) return null

        // Probe top 2 candidates via HTTP Range so declared values are verified against real moov headers
        val enriched = if (enableRemoteHeaderProbe) {
            val preRanked = formatSelector.rankFormats(candidates)
            val topIds = preRanked.take(2).map { it.id }.toSet()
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
        notices: MutableList<ExtractionNotice>
    ): ExtractionResult {
        val shareUrl = "$sharePageBaseUrl/share/video/$awemeId/"
        val html = try {
            val req = Request.Builder()
                .url(shareUrl)
                .header("User-Agent", YuaHttpClientFactory.MOBILE_SAFARI_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 429) {
                    return ExtractionResult.Failure(ExtractorError.RateLimited("Douyin rate limited share page request (HTTP 429)"))
                }
                if (!resp.isSuccessful) {
                    return ExtractionResult.Failure(ExtractorError.NetworkError("Douyin share page returned HTTP ${resp.code}"))
                }
                resp.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            return ExtractionResult.Failure(ExtractorError.NetworkError("Network error fetching Douyin share page: ${e.message}", e))
        }

        val routerJsonStr = extractRouterDataJson(html)
            ?: return ExtractionResult.Failure(
                ExtractorError.ParseError("Unable to locate _ROUTER_DATA in Douyin share page (page structure changed or verification challenge returned)")
            )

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
                ExtractorError.ContentUnavailable(filterReason ?: "Douyin video $awemeId is unavailable, deleted, or private")
            )
        }

        val video = item["video"]?.asObjectOrNull()
            ?: return ExtractionResult.Failure(ExtractorError.ContentUnavailable("Post $awemeId does not contain a downloadable video (may be photo/slides only)"))

        val desc = item["desc"]?.asStringOrNull()?.trim().orEmpty()
        val author = item["author"]?.asObjectOrNull()
        val authorName = author?.get("nickname")?.asStringOrNull().orEmpty()
        val authorId = author?.get("uid")?.asStringOrNull() ?: author?.get("sec_uid")?.asStringOrNull().orEmpty()
        val declaredW = video["width"]?.asIntOrNull()
        val declaredH = video["height"]?.asIntOrNull()
        val durationMs = video["duration"]?.asLongOrNull()?.takeIf { it > 0 }
        val createTime = item["create_time"]?.asLongOrNull()
        val coverUrl = extractFirstUrl(video["origin_cover"]) ?: extractFirstUrl(video["cover"])

        val playAddr = video["play_addr"]?.asObjectOrNull()
        val videoUri = playAddr?.get("uri")?.asStringOrNull()
        val rawPlayUrls = playAddr?.let { extractUrlList(it) }.orEmpty()

        val mobileHeaders = mapOf("User-Agent" to YuaHttpClientFactory.MOBILE_SAFARI_UA)
        val formats = mutableListOf<MediaFormat>()

        // If share page already populated bit_rate[], include those too
        val shareBitRates = video["bit_rate"]?.asArrayOrNull().orEmpty()
        if (shareBitRates.isNotEmpty()) {
            parseAwemeDetailObject(item, awemeId, sourceUrl, canonicalUrl)?.formats?.let {
                formats.addAll(it)
            }
        }

        // Resolve watermark-free play endpoints & probe actual MP4 headers to prevent Douyin's ratio=1080p -> 576p downgrade!
        val candidateRequests = mutableListOf<Triple<String, String, WatermarkStatus>>()
        if (!videoUri.isNullOrBlank()) {
            candidateRequests += Triple(
                "play_1080p",
                "$playApiBaseUrl/aweme/v1/play/?video_id=$videoUri&ratio=1080p&line=0",
                WatermarkStatus.NO_WATERMARK
            )
            candidateRequests += Triple(
                "play_720p",
                "$playApiBaseUrl/aweme/v1/play/?video_id=$videoUri&ratio=720p&line=0",
                WatermarkStatus.NO_WATERMARK
            )
        } else if (rawPlayUrls.isNotEmpty()) {
            val first = rawPlayUrls.first()
            val noWm = first.replace("/playwm/", "/play/")
            candidateRequests += Triple("play_direct", noWm, if (noWm.contains("/playwm/")) WatermarkStatus.HAS_WATERMARK else WatermarkStatus.NO_WATERMARK)
        }

        // Resolve redirects in parallel and deduplicate identical CDN streams
        val resolvedCandidates = coroutineScope {
            candidateRequests.map { (tag, endpointUrl, expectedWm) ->
                async {
                    val cdnUrl = runCatching {
                        redirectResolver.resolveFinalUrl(endpointUrl, YuaHttpClientFactory.MOBILE_SAFARI_UA)
                    }.getOrDefault(endpointUrl)
                    Triple(tag, cdnUrl, expectedWm)
                }
            }.awaitAll()
        }

        val uniqueByAssetPath = linkedMapOf<String, Triple<String, String, WatermarkStatus>>()
        for (entry in resolvedCandidates) {
            val key = normalizeAssetKey(entry.second)
            if (!uniqueByAssetPath.containsKey(key)) {
                uniqueByAssetPath[key] = entry
            }
        }

        // Probe every unique CDN stream via HTTP Range moov header parser!
        val probedFormats = coroutineScope {
            uniqueByAssetPath.values.map { (tag, cdnUrl, expectedWm) ->
                async {
                    val probed: ProbedMediaMetadata? = if (enableRemoteHeaderProbe) {
                        mediaInspector.probeRemoteMp4(cdnUrl, mobileHeaders)
                    } else null

                    // Reliable watermark determination:
                    // Douyin's realtime watermark pipeline uses `/mps/realtime/` and appends ~3s outro.
                    val watermarkStatus = when {
                        cdnUrl.contains("/mps/realtime/", ignoreCase = true) || cdnUrl.contains("/playwm/", ignoreCase = true) ->
                            WatermarkStatus.HAS_WATERMARK
                        expectedWm == WatermarkStatus.NO_WATERMARK &&
                            (probed == null || durationMs == null || probed.durationMs == null || (probed.durationMs!! - durationMs) < 2000L) ->
                            WatermarkStatus.NO_WATERMARK
                        else -> WatermarkStatus.UNKNOWN
                    }

                    val label = if (probed?.width != null && probed.height != null) {
                        buildDouyinLabel(
                            probed.width,
                            probed.height,
                            probed.fps,
                            probed.videoCodec,
                            probed.dynamicRange,
                            tag
                        )
                    } else {
                        "Douyin ($tag)"
                    }

                    MediaFormat(
                        id = "dy_$tag",
                        formatLabel = label,
                        videoUrl = cdnUrl,
                        deliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
                        httpHeaders = mobileHeaders,
                        watermarkStatus = watermarkStatus,
                        declared = DeclaredMediaMetadata(
                            // Do NOT lie and stamp video.width/height as declared for a ratio endpoint that may return 720p or 576p!
                            // Only record container & video duration as declared metadata; true resolution comes from probed moov.
                            container = "mp4",
                            durationMs = durationMs
                        ),
                        probed = probed,
                        sourceNote = when {
                            probed?.width != null && declaredW != null && minOf(probed.width!!, probed.height!!) < minOf(declaredW, declaredH ?: declaredW) ->
                                "Douyin CDN ($tag) — actual probed ${probed.width}x${probed.height} (source declared ${declaredW}x${declaredH})"
                            else -> "Douyin CDN ($tag)"
                        }
                    )
                }
            }.awaitAll()
        }

        formats.addAll(probedFormats)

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

        val ranked = formatSelector.rankFormats(formats)
        val mediaItem = MediaItem(
            id = awemeId,
            platform = Platform.DOUYIN,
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
            notices = notices
        )

        return ExtractionResult.Success(items = listOf(mediaItem), notices = notices)
    }

    companion object {
        private val awemeIdRegex = Regex("""/(?:video|note|slides)/(\d{15,22})""")
        private val modalIdRegex = Regex("""[?&]modal_id=(\d{15,22})""")
        private val rawIdRegex = Regex("""^\s*(\d{15,22})\s*$""")
        private val routerDataRegex = Regex("""window\._ROUTER_DATA\s*=\s*(\{.*?\})\s*</script>""", setOf(RegexOption.DOT_MATCHES_ALL))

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

        fun normalizeAssetKey(url: String): String {
            val noQuery = url.substringBefore('?')
            val videoIdx = noQuery.indexOf("/video/")
            return if (videoIdx >= 0) noQuery.substring(videoIdx) else noQuery
        }

        private fun parseDouyinDynamicRange(hdrType: String?, hdrBit: String?): DynamicRange {
            val combined = "${hdrType.orEmpty()} ${hdrBit.orEmpty()}".lowercase()
            return when {
                combined.contains("dolby") -> DynamicRange.DOLBY_VISION
                combined.contains("hdr10") || combined.contains("pq") || hdrType == "1" -> DynamicRange.HDR10
                combined.contains("hlg") || hdrType == "2" -> DynamicRange.HLG
                hdrBit == "10" && !combined.contains("sdr") -> DynamicRange.HDR_GENERIC
                hdrType == "0" || combined.contains("sdr") -> DynamicRange.SDR
                else -> DynamicRange.UNKNOWN
            }
        }

        private fun buildDouyinLabel(
            width: Int?,
            height: Int?,
            fps: Double?,
            codec: VideoCodec,
            hdr: DynamicRange,
            fallbackTag: String
        ): String {
            val parts = mutableListOf<String>()
            if (width != null && height != null) {
                val shortEdge = minOf(width, height)
                val tier = when {
                    shortEdge >= 2160 -> "4K"
                    shortEdge >= 1440 -> "2K"
                    shortEdge >= 1080 -> "1080p"
                    shortEdge >= 720 -> "720p"
                    else -> "${shortEdge}p"
                }
                parts += "$tier (${width}x${height})"
            } else {
                parts += fallbackTag
            }
            if (fps != null && fps > 0) {
                parts += "${fps.toInt()}fps"
            }
            if (codec != VideoCodec.UNKNOWN) {
                parts += codec.displayName.substringBefore(" ")
            }
            if (hdr.isHdr) {
                parts += hdr.name
            }
            return parts.joinToString(" · ")
        }

        private fun extractFirstUrl(element: JsonElement?): String? =
            element?.asObjectOrNull()?.let { extractUrlList(it).firstOrNull() }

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
