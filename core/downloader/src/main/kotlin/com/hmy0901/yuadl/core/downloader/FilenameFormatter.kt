package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.PhotoAsset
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

    /**
     * Generates a safe, zero-padded sortable filename for an image inside a photo post.
     * Always includes post ID to guarantee distinct posts with identical titles never overwrite.
     */
    fun formatPhotoFilename(
        item: MediaItem,
        photo: PhotoAsset,
        totalPhotos: Int,
        extension: String,
        maxBaseLength: Int = 96
    ): String {
        val platformStr = item.platform.name.lowercase()
        val author = sanitizePart(item.authorName.ifBlank { "unknown" }, 20)
        val title = sanitizePart(item.title.ifBlank { item.id }, 32)
        val idTag = sanitizePart(item.id, 20).ifBlank { "post" }
        val padWidth = if (totalPhotos >= 100) 3 else 2
        val indexPart = "p${(photo.index + 1).toString().padStart(padWidth, '0')}"
        val base = listOf(platformStr, author, title, idTag, indexPart)
            .filter { it.isNotBlank() }
            .joinToString("_")
        val cleaned = sanitizePart(base, maxBaseLength).ifBlank { "${platformStr}_${idTag}_$indexPart" }
        val cleanExt = extension.lowercase().trimStart('.').let { if (it == "jpeg") "jpg" else it }.ifBlank { "jpg" }
        return "$cleaned.$cleanExt"
    }

    fun formatAudioFilename(
        item: MediaItem,
        audio: AudioAsset,
        extension: String,
        maxBaseLength: Int = 96
    ): String {
        val platformStr = item.platform.name.lowercase()
        val musicTitle = sanitizePart(audio.title.ifBlank { item.title }, 36)
        val author = sanitizePart(audio.author.ifBlank { item.authorName }.ifBlank { "unknown" }, 20)
        val idTag = sanitizePart(item.id, 20).ifBlank { "post" }
        val base = listOf(platformStr, author, musicTitle, idTag, "audio")
            .filter { it.isNotBlank() }
            .joinToString("_")
        val cleaned = sanitizePart(base, maxBaseLength).ifBlank { "${platformStr}_${idTag}_audio" }
        val cleanExt = extension.lowercase().trimStart('.').ifBlank { "m4a" }
        return "$cleaned.$cleanExt"
    }

    fun formatSlideshowFilename(
        item: MediaItem,
        photoCount: Int,
        durationSeconds: Int,
        maxBaseLength: Int = 96
    ): String {
        val platformStr = item.platform.name.lowercase()
        val author = sanitizePart(item.authorName.ifBlank { "unknown" }, 20)
        val title = sanitizePart(item.title.ifBlank { item.id }, 32)
        val idTag = sanitizePart(item.id, 20).ifBlank { "post" }
        val base = listOf(platformStr, author, title, idTag, "slideshow_${photoCount}p_${durationSeconds}s")
            .filter { it.isNotBlank() }
            .joinToString("_")
        val cleaned = sanitizePart(base, maxBaseLength).ifBlank { "${platformStr}_${idTag}_slideshow" }
        return "$cleaned.mp4"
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
