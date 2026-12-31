package com.hmy0901.yuadl.ui.components

import com.hmy0901.yuadl.core.model.DurationRounding
import java.util.Locale

object UiFormatters {
    fun formatFileSize(bytes: Long?, unknownLabel: String): String {
        if (bytes == null || bytes <= 0L) return unknownLabel
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatBitrate(bps: Long?, unknownLabel: String): String {
        if (bps == null || bps <= 0L) return unknownLabel
        return when {
            bps >= 1_000_000L -> String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
            bps >= 1_000L -> String.format(Locale.US, "%.0f kbps", bps / 1_000.0)
            else -> "$bps bps"
        }
    }

    fun formatDuration(ms: Long?, unknownLabel: String): String {
        if (ms == null || ms <= 0L) return unknownLabel
        val totalSec = DurationRounding.msToDisplaySeconds(ms)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun formatDurationPrecise(ms: Long?, unknownLabel: String): String {
        if (ms == null || ms <= 0L) return unknownLabel
        val rounded = formatDuration(ms, unknownLabel)
        val exactSec = String.format(Locale.US, "%.2fs", ms / 1000.0)
        return "$rounded ($exactSec)"
    }

    fun formatFps(fps: Double?, unknownLabel: String): String {
        if (fps == null || fps <= 0.0) return unknownLabel
        val nearestInt = kotlin.math.round(fps)
        return if (kotlin.math.abs(fps - nearestInt) < 0.01) {
            "${nearestInt.toInt()} fps"
        } else {
            String.format(Locale.US, "%.2f fps", fps)
        }
    }

    fun formatSpeed(bytesPerSec: Long): String = when {
        bytesPerSec >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024L -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
        bytesPerSec > 0L -> "$bytesPerSec B/s"
        else -> "--"
    }

    fun formatEta(sec: Long?): String {
        if (sec == null || sec < 0L) return "--"
        return when {
            sec >= 3600L -> "${sec / 3600}h ${(sec % 3600) / 60}m"
            sec >= 60L -> "${sec / 60}m ${sec % 60}s"
            else -> "${sec}s"
        }
    }
}
