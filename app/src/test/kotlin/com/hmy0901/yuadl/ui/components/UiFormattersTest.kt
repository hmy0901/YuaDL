package com.hmy0901.yuadl.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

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
}
