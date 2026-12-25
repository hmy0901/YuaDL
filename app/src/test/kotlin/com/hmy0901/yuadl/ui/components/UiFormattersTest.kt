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
    }
}
