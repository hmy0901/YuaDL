package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object FilenameFormatter {
    const val DEFAULT_TEMPLATE = "{platform}_{author}_{title}_{quality}"
    private val illegalCharsRegex = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneId.systemDefault())

    fun formatFilename(
        item: MediaItem,
        format: MediaFormat,
        template: String = DEFAULT_TEMPLATE,
        extension: String = format.effectiveContainer?.takeIf { it.isNotBlank() && it != "m3u8" } ?: "mp4",
        maxBaseLength: Int = 96
    ): String {
        val platformStr = item.platform.name.lowercase()
        val author = sanitizePart(item.authorName.ifBlank { "unknown" }, 28)
        val title = sanitizePart(item.title.ifBlank { item.id }, 48)
        val quality = sanitizePart(format.qualityTierLabel, 16)
        val codec = sanitizePart(format.effectiveVideoCodec.name.lowercase(), 12)
        val fps = format.effectiveFps?.toInt()?.let { "${it}fps" } ?: "fps"
        val date = dateFormatter.format(Instant.ofEpochMilli(item.extractedAtEpochMs))

        val rendered = template
            .replace("{platform}", platformStr)
            .replace("{author}", author)
            .replace("{title}", title)
            .replace("{id}", sanitizePart(item.id, 24))
            .replace("{quality}", quality)
            .replace("{codec}", codec)
            .replace("{fps}", fps)
            .replace("{date}", date)

        val cleaned = sanitizePart(rendered, maxBaseLength).ifBlank { "${platformStr}_${item.id}" }
        val cleanExt = extension.lowercase().trimStart('.').ifBlank { "mp4" }
        return "$cleaned.$cleanExt"
    }

    fun sanitizePart(raw: String, maxLen: Int): String {
        val replaced = raw
            .replace(illegalCharsRegex, "_")
            .replace(multiSpaceRegex, " ")
            .trim()
            .trim('.', '_', ' ')
        return if (replaced.length > maxLen) replaced.substring(0, maxLen).trimEnd('.', '_', ' ') else replaced
    }
}
