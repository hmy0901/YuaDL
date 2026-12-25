package com.hmy0901.yuadl.core.network

import com.hmy0901.yuadl.core.model.Platform
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI

data class ParsedInputUrl(
    val rawUrl: String,
    val platform: Platform
)

object ShareTextUrlExtractor {
    private val urlRegex = Regex("""https?://[^\s\u3000"'<>()\[\]{}，。！？、；：（）【】]+""", RegexOption.IGNORE_CASE)
    private val trailingPunctRegex = Regex("""[.,!?;:)'"\]]+$""")

    fun extractUrls(input: String): List<String> {
        if (input.isBlank()) return emptyList()
        return urlRegex.findAll(input)
            .map { match -> match.value.replace(trailingPunctRegex, "") }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
            .toList()
    }

    fun detectPlatform(url: String): Platform {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return when {
            host == "douyin.com" ||
                host.endsWith(".douyin.com") ||
                host == "iesdouyin.com" ||
                host.endsWith(".iesdouyin.com") -> Platform.DOUYIN

            host == "weibo.com" ||
                host.endsWith(".weibo.com") ||
                host == "weibo.cn" ||
                host.endsWith(".weibo.cn") ||
                host == "t.cn" -> Platform.WEIBO

            else -> Platform.UNKNOWN
        }
    }

    fun parseBatch(input: String): List<ParsedInputUrl> =
        extractUrls(input).map { url -> ParsedInputUrl(rawUrl = url, platform = detectPlatform(url)) }
}

class RedirectResolver(
    private val noRedirectClient: OkHttpClient
) {
    /**
     * Resolves HTTP 3xx redirects up to [maxHops] hops and returns the final URL.
     */
    fun resolveFinalUrl(
        url: String,
        userAgent: String = YuaHttpClientFactory.MOBILE_SAFARI_UA,
        headers: Map<String, String> = emptyMap(),
        maxHops: Int = 5
    ): String {
        var current = url
        repeat(maxHops) {
            val reqBuilder = Request.Builder()
                .url(current)
                .header("User-Agent", userAgent)
                .get()
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
                val loc = resp.header("Location")
                if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                    current = runCatching { URI(current).resolve(loc).toString() }.getOrDefault(loc)
                } else {
                    return current
                }
            }
        }
        return current
    }
}
