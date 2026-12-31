package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.DurationRounding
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

    /**
     * Generates a paired motion video filename matching [formatPhotoFilename] so the still image
     * (`..._p01.jpg`) and motion video (`..._p01_motion.mp4`) sort side-by-side and never overwrite.
     */
    fun formatMotionVideoFilename(
        item: MediaItem,
        photo: PhotoAsset,
        totalPhotos: Int,
        extension: String = "mp4",
        maxBaseLength: Int = 96
    ): String {
        val platformStr = item.platform.name.lowercase()
        val author = sanitizePart(item.authorName.ifBlank { "unknown" }, 18)
        val title = sanitizePart(item.title.ifBlank { item.id }, 28)
        val idTag = sanitizePart(item.id, 20).ifBlank { "post" }
        val padWidth = if (totalPhotos >= 100) 3 else 2
        val indexPart = "p${(photo.index + 1).toString().padStart(padWidth, '0')}"
        val suffix = "${indexPart}_motion"
        val prefixBudget = (maxBaseLength - suffix.length - 1).coerceAtLeast(16)
        val base = listOf(platformStr, author, title, idTag)
            .filter { it.isNotBlank() }
            .joinToString("_")
            .let { sanitizePart(it, prefixBudget) }
            .ifBlank { "${platformStr}_$idTag" }
        val cleanExt = extension.lowercase().trimStart('.').ifBlank { "mp4" }
        return "${base}_${suffix}.$cleanExt"
    }

    /**
     * Generates a filename for an experimental single-file Android Motion Photo 1.0 JPEG (`..._p01_motion.jpg`).
     */
    fun formatMotionPhotoSingleFilename(
        item: MediaItem,
        photo: PhotoAsset,
        totalPhotos: Int,
        maxBaseLength: Int = 96
    ): String = formatMotionVideoFilename(
        item = item,
        photo = photo,
        totalPhotos = totalPhotos,
        extension = "jpg",
        maxBaseLength = maxBaseLength
    )

    fun buildMotionPairId(itemId: String, photoIndex: Int): String =
        "${sanitizePart(itemId, 32).ifBlank { "item" }}_p${photoIndex + 1}"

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
    ): String = formatSlideshowFilenameParts(
        platformName = item.platform.name,
        authorName = item.authorName,
        title = item.title,
        itemId = item.id,
        photoCount = photoCount,
        durationSeconds = durationSeconds.coerceAtLeast(1),
        canvasWidth = null,
        canvasHeight = null,
        maxBaseLength = maxBaseLength
    )

    /**
     * Generates the authoritative post-mux slideshow filename from verified measured duration
     * (using unified DurationRounding.msToDisplaySeconds) and optional verified canvas dimensions,
     * guaranteeing the trailing `slideshow_<N>p_<S>s` suffix is NEVER truncated away.
     */
    fun formatSlideshowFilenameFromActual(
        platformName: String,
        authorName: String,
        title: String,
        itemId: String,
        photoCount: Int,
        actualDurationMs: Long,
        canvasWidth: Int? = null,
        canvasHeight: Int? = null,
        maxBaseLength: Int = 112
    ): String {
        val sec = DurationRounding.msToDisplaySeconds(actualDurationMs).coerceAtLeast(1L).toInt()
        return formatSlideshowFilenameParts(
            platformName = platformName,
            authorName = authorName,
            title = title,
            itemId = itemId,
            photoCount = photoCount,
            durationSeconds = sec,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            maxBaseLength = maxBaseLength
        )
    }

    private fun formatSlideshowFilenameParts(
        platformName: String,
        authorName: String,
        title: String,
        itemId: String,
        photoCount: Int,
        durationSeconds: Int,
        canvasWidth: Int?,
        canvasHeight: Int?,
        maxBaseLength: Int
    ): String {
        val platformStr = sanitizePart(platformName.lowercase(), 16).ifBlank { "media" }
        val author = sanitizePart(authorName.ifBlank { "unknown" }, 18)
        val idTag = sanitizePart(itemId, 20).ifBlank { "post" }
        val canvasPart = if (canvasWidth != null && canvasHeight != null && canvasWidth > 0 && canvasHeight > 0) {
            "_${canvasWidth}x${canvasHeight}"
        } else {
            ""
        }
        val suffix = "slideshow_${photoCount}p_${durationSeconds}s$canvasPart"
        val prefixBudget = (maxBaseLength - suffix.length - 1).coerceAtLeast(16)
        val fixedMetaLen = platformStr.length + author.length + idTag.length + 3
        val titleBudget = (prefixBudget - fixedMetaLen).coerceIn(8, 32)
        val titlePart = sanitizePart(title.ifBlank { itemId }, titleBudget)

        val prefix = listOf(platformStr, author, titlePart, idTag)
            .filter { it.isNotBlank() }
            .joinToString("_")
            .let { sanitizePart(it, prefixBudget) }
            .ifBlank { "${platformStr}_${idTag}" }

        return "${prefix}_${suffix}.mp4"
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
