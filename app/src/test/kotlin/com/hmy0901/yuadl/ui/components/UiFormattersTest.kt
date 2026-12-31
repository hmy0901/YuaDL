package com.hmy0901.yuadl.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UiFormattersTest {
    @Test
    fun formatsBitrateSizeDurationFpsAndUnknownGracefully() {
        assertEquals("15.11 Mbps", UiFormatters.formatBitrate(15_106_427L, "未知"))
        assertEquals("128 kbps", UiFormatters.formatBitrate(128_002L, "未知"))
        assertEquals("未知", UiFormatters.formatBitrate(null, "未知"))
        assertEquals("未知", UiFormatters.formatBitrate(0L, "未知"))
        assertEquals("1.50 GB", UiFormatters.formatFileSize(1_610_612_736L, "未知"))
        assertEquals("01:25", UiFormatters.formatDuration(85_430L, "未知"))
        assertEquals("00:57", UiFormatters.formatDuration(56_999L, "未知"))
        assertEquals("00:57", UiFormatters.formatDuration(57_000L, "未知"))
        assertEquals("00:56", UiFormatters.formatDuration(56_499L, "未知"))
        assertEquals("00:57 (57.00s)", UiFormatters.formatDurationPrecise(57_000L, "未知"))
        assertEquals("60 fps", UiFormatters.formatFps(60.0, "未知"))
        assertEquals("23.98 fps", UiFormatters.formatFps(23.976, "未知"))
    }

    @Test
    fun allFourLocaleStringResourcesHaveExactKeyParity() {
        val resRoot = File("src/main/res").takeIf { it.exists() }
            ?: File("app/src/main/res")
        assertTrue("Expected res directory at ${resRoot.absolutePath}", resRoot.exists())

        val keyRegex = Regex("""<string\s+name="([^"]+)"""")
        fun keysOf(relPath: String): Set<String> {
            val file = File(resRoot, relPath)
            assertTrue("Missing locale resource: ${file.absolutePath}", file.exists())
            return keyRegex.findAll(file.readText()).map { it.groupValues[1] }.toSet()
        }

        val defaultKeys = keysOf("values/strings.xml")
        val zhTwKeys = keysOf("values-zh-rTW/strings.xml")
        val zhCnKeys = keysOf("values-zh-rCN/strings.xml")
        val enKeys = keysOf("values-en/strings.xml")

        assertTrue("Expected >= 150 string resources", defaultKeys.size >= 150)
        assertEquals("values-zh-rTW must match values/strings.xml keys exactly", defaultKeys, zhTwKeys)
        assertEquals("values-zh-rCN must match values/strings.xml keys exactly", defaultKeys, zhCnKeys)
        assertEquals("values-en must match values/strings.xml keys exactly", defaultKeys, enKeys)

        // Ensure Traditional Chinese resources contain zero Simplified Chinese wording leakage
        val simplifiedTerms = listOf("视频", "链接", "设置", "界面", "保存", "队列", "记录", "网络", "支持", "登录", "账号", "应用", "文件", "分辨率", "默认", "码率", "缓存", "校验", "包名", "协议", "隐私", "只读", "批量", "粘贴")
        listOf("values/strings.xml", "values-zh-rTW/strings.xml").forEach { rel ->
            val lines = File(resRoot, rel).readLines()
            lines.forEachIndexed { idx, line ->
                if (!line.contains("lang_zh_cn")) {
                    simplifiedTerms.forEach { term ->
                        assertTrue(
                            "Found Simplified Chinese term '$term' in $rel:${idx + 1}: $line",
                            !line.contains(term)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun appLanguageTagMappingHandlesSystemAndRegionalTags() {
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.SYSTEM, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag(""))
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.SYSTEM, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag(null))
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.TRADITIONAL_CHINESE, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag("zh-TW"))
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.TRADITIONAL_CHINESE, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag("zh-Hant-TW"))
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.SIMPLIFIED_CHINESE, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag("zh-CN"))
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.SIMPLIFIED_CHINESE, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag("zh-Hans-CN"))
        assertEquals(com.hmy0901.yuadl.settings.AppLanguage.ENGLISH, com.hmy0901.yuadl.settings.AppLanguage.fromLanguageTag("en-US"))
    }
}
