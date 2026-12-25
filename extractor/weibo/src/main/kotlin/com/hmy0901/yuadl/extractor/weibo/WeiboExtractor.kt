package com.hmy0901.yuadl.extractor.weibo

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

        val resolvedUrl = try {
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

        val statusJson = try {
            fetchWeiboJson(
                url = "$weiboBaseUrl/ajax/statuses/show?id=$statusId",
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
        val items = parseStatusJson(statusJson, targetUrl, notices)
        if (items.isEmpty()) {
            return@withContext ExtractionResult.Failure(
                ExtractorError.ContentUnavailable("No downloadable videos found in Weibo post $statusId")
            )
        }

        // Probe the top format of the first item (and up to 3 items) via HTTP Range to verify real codec/bitrate/HDR
        val enrichedItems = if (enableRemoteHeaderProbe) {
            items.mapIndexed { idx, item ->
                if (idx < 3 && item.formats.isNotEmpty()) {
                    val topFormat = item.formats.first()
                    val probed = mediaInspector.probeRemoteMp4(topFormat.videoUrl, topFormat.httpHeaders)
                    if (probed != null) {
                        val updated = item.formats.mapIndexed { fIdx, f ->
                            if (fIdx == 0) f.copy(probed = probed) else f
                        }
                        item.copy(formats = formatSelector.rankFormats(updated))
                    } else item
                } else item
            }
        } else {
            items
        }

        ExtractionResult.Success(items = enrichedItems, notices = notices)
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

    internal suspend fun parseStatusJson(
        status: JsonObject,
        sourceUrl: String,
        notices: MutableList<ExtractionNotice>
    ): List<MediaItem> {
        val statusId = status["idstr"]?.asStringOrNull()
            ?: status["mid"]?.asStringOrNull()
            ?: status["id"]?.asStringOrNull()
            ?: "unknown"
        val mblogId = status["mblogid"]?.asStringOrNull() ?: statusId
        val user = status["user"]?.asObjectOrNull()
        val authorName = user?.get("screen_name")?.asStringOrNull().orEmpty()
        val authorId = user?.get("idstr")?.asStringOrNull() ?: user?.get("id")?.asStringOrNull().orEmpty()
        val textRaw = status["text_raw"]?.asStringOrNull()?.trim().orEmpty()
        val canonicalUrl = if (authorId.isNotBlank()) "$weiboBaseUrl/$authorId/$mblogId" else "$weiboBaseUrl/0/$statusId"

        val mixItems = status["mix_media_info"]?.asObjectOrNull()?.get("items")?.asArrayOrNull()
        if (!mixItems.isNullOrEmpty()) {
            val videoEntries = mixItems.mapNotNull { it.asObjectOrNull() }
                .filter { it["type"]?.asStringOrNull()?.lowercase() != "pic" }
            if (videoEntries.isNotEmpty()) {
                if (videoEntries.size > 1) {
                    notices += ExtractionNotice(
                        code = ExtractionNoticeCode.MULTI_VIDEO_POST_DETECTED,
                        message = "Detected ${videoEntries.size} videos in this Weibo mix-media post."
                    )
                }
                return videoEntries.mapIndexedNotNull { idx, entry ->
                    val data = entry["data"]?.asObjectOrNull() ?: return@mapIndexedNotNull null
                    val mediaInfo = data["media_info"]?.asObjectOrNull() ?: return@mapIndexedNotNull null
                    val objId = data["object_id"]?.asStringOrNull() ?: "${statusId}_${idx + 1}"
                    val formats = extractFormatsFromMediaInfo(mediaInfo)
                    if (formats.isEmpty()) return@mapIndexedNotNull null
                    val ranked = formatSelector.rankFormats(formats)
                    val titleBase = mediaInfo["video_title"]?.asStringOrNull()
                        ?: mediaInfo["name"]?.asStringOrNull()
                        ?: textRaw.lineSequence().firstOrNull()?.take(72)
                        ?: "Weibo_$objId"
                    val title = if (videoEntries.size > 1) "$titleBase [${idx + 1}/${videoEntries.size}]" else titleBase
                    MediaItem(
                        id = objId,
                        platform = Platform.WEIBO,
                        sourceUrl = sourceUrl,
                        canonicalUrl = canonicalUrl,
                        title = title.trim(),
                        description = textRaw,
                        authorName = authorName,
                        authorId = authorId,
                        coverUrl = data["page_pic"]?.asStringOrNull(),
                        durationMs = mediaInfo["duration"]?.asDoubleOrNull()?.let { (it * 1000.0).toLong() }
                            ?: ranked.firstOrNull()?.effectiveDurationMs,
                        createdAtEpochSec = mediaInfo["video_publish_time"]?.asLongOrNull(),
                        formats = ranked
                    )
                }
            }
        }

        // Single video post (also check retweeted_status if main post has no page_info)
        val effectiveStatus = if (status["page_info"]?.asObjectOrNull()?.get("media_info") != null) {
            status
        } else {
            status["retweeted_status"]?.asObjectOrNull() ?: status
        }

        val pageInfo = effectiveStatus["page_info"]?.asObjectOrNull() ?: return emptyList()
        val mediaInfo = pageInfo["media_info"]?.asObjectOrNull() ?: return emptyList()
        val formats = extractFormatsFromMediaInfo(mediaInfo)
        if (formats.isEmpty()) return emptyList()

        val ranked = formatSelector.rankFormats(formats)
        val rawTitle = mediaInfo["video_title"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: mediaInfo["kol_title"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: mediaInfo["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: pageInfo["page_title"]?.asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: textRaw.replace('\n', ' ').take(72).takeIf { it.isNotBlank() }
            ?: "Weibo_$statusId"

        return listOf(
            MediaItem(
                id = statusId,
                platform = Platform.WEIBO,
                sourceUrl = sourceUrl,
                canonicalUrl = canonicalUrl,
                title = rawTitle.replace('\n', ' ').trim(),
                description = textRaw,
                authorName = authorName,
                authorId = authorId,
                coverUrl = pageInfo["page_pic"]?.asStringOrNull(),
                durationMs = mediaInfo["duration"]?.asDoubleOrNull()?.let { (it * 1000.0).toLong() }
                    ?: ranked.firstOrNull()?.effectiveDurationMs,
                createdAtEpochSec = mediaInfo["video_publish_time"]?.asLongOrNull(),
                formats = ranked
            )
        )
    }

    internal fun extractFormatsFromMediaInfo(mediaInfo: JsonObject): List<MediaFormat> {
        val headers = mapOf(
            "User-Agent" to YuaHttpClientFactory.DESKTOP_CHROME_UA,
            "Referer" to "$weiboBaseUrl/"
        )
        val formats = mutableListOf<MediaFormat>()
        val seenUrls = linkedSetOf<String>()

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

            val dedupKey = normalizeUrlDedupKey(url)
            if (!seenUrls.add(dedupKey)) continue

            val width = playInfo["width"]?.asIntOrNull()?.takeIf { it > 0 }
            val height = playInfo["height"]?.asIntOrNull()?.takeIf { it > 0 }
            val fps = playInfo["fps"]?.asDoubleOrNull()?.takeIf { it > 0 }
            val rawVcodec = playInfo["video_codecs"]?.asStringOrNull()
            val rawAcodec = playInfo["audio_codecs"]?.asStringOrNull()
            val vcodec = VideoCodec.fromString(rawVcodec)
            val acodec = AudioCodec.fromString(rawAcodec)

            // IMPORTANT: Weibo API reports bitrate in bits per second (bps), NOT kbps!
            // Treat 0 as unknown (null) rather than displaying fake "0 bps".
            val bitrateBps = playInfo["bitrate"]?.asLongOrNull()?.takeIf { it > 0 }
            val sizeBytes = playInfo["size"]?.asLongOrNull()?.takeIf { it > 0 }
            val durationMs = playInfo["duration"]?.asDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 1000.0).toLong() }
            val sampleRate = playInfo["audio_sample_rate"]?.asIntOrNull()?.takeIf { it > 0 }
            val channels = playInfo["audio_channels"]?.asIntOrNull()?.takeIf { it > 0 }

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
            val qualityDesc = playInfo["quality_desc"]?.asStringOrNull().orEmpty()
            val displayLabel = buildWeiboLabel(width, height, fps, vcodec, dynamicRange, qualityDesc, label)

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
                sourceNote = "Weibo playback_list ($label)"
            )
        }

        // Fallback if playback_list is missing (older Weibo posts)
        if (formats.isEmpty()) {
            val fallbackKeys = listOf("mp4_720p_mp4", "mp4_hd_url", "stream_url_hd", "mp4_sd_url", "stream_url")
            for (key in fallbackKeys) {
                val raw = mediaInfo[key]?.asStringOrNull() ?: continue
                val url = normalizeWeiboUrl(raw)
                if (!url.startsWith("http")) continue
                if (!seenUrls.add(normalizeUrlDedupKey(url))) continue
                val resMatch = templateResRegex.find(url)
                val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
                formats += MediaFormat(
                    id = "wb_fallback_$key",
                    formatLabel = buildWeiboLabel(w, h, null, VideoCodec.H264, DynamicRange.UNKNOWN, "", key),
                    videoUrl = url,
                    deliveryType = StreamDeliveryType.PROGRESSIVE_MP4,
                    httpHeaders = headers,
                    watermarkStatus = WatermarkStatus.UNKNOWN,
                    declared = DeclaredMediaMetadata(
                        width = w,
                        height = h,
                        videoCodec = VideoCodec.H264,
                        container = "mp4"
                    ),
                    sourceNote = "Weibo media_info fallback ($key)"
                )
            }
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
            (firstParsed["page_info"] == null && firstParsed["mix_media_info"] == null && firstParsed["data"] == null && firstParsed["user"] == null && firstParsed["ok"]?.asIntOrNull() != 0)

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

        fun isShortWeiboUrl(url: String): Boolean {
            val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            return host == "t.cn"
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

        private fun normalizeWeiboUrl(raw: String): String = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://") -> raw.replaceFirst("http://", "https://")
            else -> raw
        }

        private fun normalizeUrlDedupKey(url: String): String =
            url.substringBefore('?').substringAfter("://")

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
                val tier = when {
                    shortEdge >= 2160 -> "4K"
                    shortEdge >= 1440 -> "2K"
                    shortEdge >= 1080 -> "1080p"
                    shortEdge >= 720 -> "720p"
                    else -> "${shortEdge}p"
                }
                parts += "$tier (${width}x${height})"
            } else {
                parts += qualityDesc.ifBlank { fallbackLabel }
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

        private fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject
        private fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray
        private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull
        private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
        private fun JsonElement.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull
        private fun JsonElement.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    }
}
