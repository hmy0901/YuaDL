package com.hmy0901.yuadl.core.network

import com.hmy0901.yuadl.core.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ShareTextUrlExtractorTest {

    @Test
    fun extractsMultipleDouyinAndWeiboUrlsFromShareText() {
        val raw = """
            4.89 复制打开抖音，看看【测试作品】 https://v.douyin.com/iRNBho6u/ 精彩瞬间！
            顺便看看微博超清视频 http://t.cn/A6WTpbEu 以及 https://weibo.com/7827771738/N4xlMvjhI。
        """.trimIndent()

        val parsed = ShareTextUrlExtractor.parseBatch(raw)
        assertEquals(3, parsed.size)
        assertEquals(Platform.DOUYIN, parsed[0].platform)
        assertEquals("https://v.douyin.com/iRNBho6u/", parsed[0].rawUrl)
        assertEquals(Platform.WEIBO, parsed[1].platform)
        assertEquals("http://t.cn/A6WTpbEu", parsed[1].rawUrl)
        assertEquals(Platform.WEIBO, parsed[2].platform)
        assertEquals("https://weibo.com/7827771738/N4xlMvjhI", parsed[2].rawUrl)
    }

    @Test
    fun redactsSensitiveHeadersNeverExposingSecrets() {
        val redacted = SecretRedactor.redactHeaders(
            mapOf(
                "User-Agent" to "Mozilla/5.0",
                "Cookie" to "SUB=secret_value",
                "Authorization" to "Bearer ghp_secret"
            )
        )
        assertEquals("Mozilla/5.0", redacted["User-Agent"])
        assertEquals("<REDACTED>", redacted["Cookie"])
        assertEquals("<REDACTED>", redacted["Authorization"])
        assertFalse(redacted.values.any { it.contains("secret") })
    }
}
