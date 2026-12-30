package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import java.io.File
import java.io.RandomAccessFile

data class ProbedImageMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val format: String? = null, // "jpeg", "webp", "png", "gif"
    val mimeType: String? = null,
    val fileSizeBytes: Long? = null,
    val isAnimated: Boolean = false,
    val isIntegrityValid: Boolean = false,
    val integrityDetails: String? = null
)

/**
 * Pure Kotlin image and audio header parser (zero Android framework dependency).
 * Parses JPEG (SOF0..SOF15), WebP (VP8 / VP8L / VP8X), PNG (IHDR), and GIF (87a/89a)
 * dimensions + verifies file magic bytes so corrupt or HTML error bodies are rejected.
 */
object ImageHeaderParser {

    fun parseImageFile(file: File): ProbedImageMetadata {
        if (!file.exists() || !file.isFile) {
            return ProbedImageMetadata(isIntegrityValid = false, integrityDetails = "Image file missing")
        }
        val size = file.length()
        if (size < 12L) {
            return ProbedImageMetadata(fileSizeBytes = size, isIntegrityValid = false, integrityDetails = "Image file too small ($size bytes)")
        }
        val readLen = minOf(size, 131_072L).toInt()
        val header = ByteArray(readLen)
        val actualRead = RandomAccessFile(file, "r").use { raf -> raf.read(header) }
        if (actualRead < 12) {
            return ProbedImageMetadata(fileSizeBytes = size, isIntegrityValid = false, integrityDetails = "Unable to read image header")
        }
        val parsed = parseImageBytes(if (actualRead == header.size) header else header.copyOf(actualRead), totalFileSizeBytes = size)
        if (!parsed.isIntegrityValid) return parsed

        // Verify structural trailer sanity for JPEG/PNG where full file is available
        if (parsed.format == "png" && size >= 24L) {
            val tail = readTail(file, 16)
            val hasIend = indexOfAscii(tail, "IEND") >= 0
            if (!hasIend) {
                return parsed.copy(isIntegrityValid = false, integrityDetails = "PNG missing IEND trailer (truncated)")
            }
        } else if (parsed.format == "jpeg" && size >= 16L) {
            // Valid JPEGs end with EOI 0xFF 0xD9 (possibly followed by trailing zero padding)
            val tail = readTail(file, 32)
            var foundEoi = false
            for (i in 0 until tail.size - 1) {
                if ((tail[i].toInt() and 0xFF) == 0xFF && (tail[i + 1].toInt() and 0xFF) == 0xD9) {
                    foundEoi = true
                    break
                }
            }
            if (!foundEoi) {
                return parsed.copy(isIntegrityValid = false, integrityDetails = "JPEG missing EOI marker (truncated)")
            }
        }
        return parsed
    }

    fun parseImageBytes(bytes: ByteArray, totalFileSizeBytes: Long? = bytes.size.toLong()): ProbedImageMetadata {
        if (bytes.size < 12) {
            return ProbedImageMetadata(fileSizeBytes = totalFileSizeBytes, isIntegrityValid = false, integrityDetails = "Buffer too short")
        }
        if (looksLikeTextError(bytes)) {
            return ProbedImageMetadata(fileSizeBytes = totalFileSizeBytes, isIntegrityValid = false, integrityDetails = "Response is HTML/JSON text, not an image")
        }

        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (bytes.size >= 24 &&
            u8(bytes, 0) == 0x89 && u8(bytes, 1) == 0x50 && u8(bytes, 2) == 0x4E && u8(bytes, 3) == 0x47 &&
            u8(bytes, 4) == 0x0D && u8(bytes, 5) == 0x0A && u8(bytes, 6) == 0x1A && u8(bytes, 7) == 0x0A
        ) {
            val w = u32be(bytes, 16)
            val h = u32be(bytes, 20)
            return ProbedImageMetadata(
                width = w.takeIf { it > 0 },
                height = h.takeIf { it > 0 },
                format = "png",
                mimeType = "image/png",
                fileSizeBytes = totalFileSizeBytes,
                isIntegrityValid = w > 0 && h > 0,
                integrityDetails = if (w > 0 && h > 0) "Valid PNG (${w}x${h})" else "Invalid PNG dimensions"
            )
        }

        // GIF: GIF87a / GIF89a
        if (bytes.size >= 10 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() && (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            val w = u16le(bytes, 6)
            val h = u16le(bytes, 8)
            return ProbedImageMetadata(
                width = w.takeIf { it > 0 },
                height = h.takeIf { it > 0 },
                format = "gif",
                mimeType = "image/gif",
                fileSizeBytes = totalFileSizeBytes,
                isAnimated = true,
                isIntegrityValid = w > 0 && h > 0,
                integrityDetails = if (w > 0 && h > 0) "Valid GIF (${w}x${h})" else "Invalid GIF dimensions"
            )
        }

        // WebP: RIFF....WEBP
        if (bytes.size >= 30 &&
            asciiMatches(bytes, 0, "RIFF") && asciiMatches(bytes, 8, "WEBP")
        ) {
            return parseWebp(bytes, totalFileSizeBytes)
        }

        // JPEG: FF D8
        if (u8(bytes, 0) == 0xFF && u8(bytes, 1) == 0xD8) {
            return parseJpeg(bytes, totalFileSizeBytes)
        }

        // HEIC/HEIF/AVIF (ISO BMFF `ftyp` with heic/heix/mif1/avif)
        if (bytes.size >= 12 && asciiMatches(bytes, 4, "ftyp")) {
            val brand = String(bytes, 8, 4, Charsets.ISO_8859_1).lowercase()
            if (brand in setOf("heic", "heix", "hevc", "mif1", "msf1", "avif", "avis")) {
                val isAvif = brand.startsWith("avi")
                return ProbedImageMetadata(
                    format = if (isAvif) "avif" else "heic",
                    mimeType = if (isAvif) "image/avif" else "image/heic",
                    fileSizeBytes = totalFileSizeBytes,
                    isIntegrityValid = true,
                    integrityDetails = "Valid ISO BMFF image ($brand)"
                )
            }
        }

        return ProbedImageMetadata(
            fileSizeBytes = totalFileSizeBytes,
            isIntegrityValid = false,
            integrityDetails = "Unrecognized image header magic"
        )
    }

    private fun parseWebp(bytes: ByteArray, totalSize: Long?): ProbedImageMetadata {
        val chunk = String(bytes, 12, 4, Charsets.ISO_8859_1)
        return when (chunk) {
            "VP8 " -> {
                // Lossy WebP bitstream: frame header starts at offset 20, sync code 9D 01 2A at 23..25
                if (bytes.size >= 30 && u8(bytes, 23) == 0x9D && u8(bytes, 24) == 0x01 && u8(bytes, 25) == 0x2A) {
                    val w = u16le(bytes, 26) and 0x3FFF
                    val h = u16le(bytes, 28) and 0x3FFF
                    ProbedImageMetadata(
                        width = w.takeIf { it > 0 },
                        height = h.takeIf { it > 0 },
                        format = "webp",
                        mimeType = "image/webp",
                        fileSizeBytes = totalSize,
                        isIntegrityValid = w > 0 && h > 0,
                        integrityDetails = "Valid WebP VP8 (${w}x${h})"
                    )
                } else {
                    ProbedImageMetadata(format = "webp", mimeType = "image/webp", fileSizeBytes = totalSize, isIntegrityValid = true, integrityDetails = "WebP VP8")
                }
            }
            "VP8L" -> {
                // Lossless WebP: signature 0x2F at offset 20, 14-bit width-1 and 14-bit height-1 in bits 0..27 at offset 21..24
                if (bytes.size >= 25 && u8(bytes, 20) == 0x2F) {
                    val b0 = u8(bytes, 21)
                    val b1 = u8(bytes, 22)
                    val b2 = u8(bytes, 23)
                    val b3 = u8(bytes, 24)
                    val w = 1 + (b0 or ((b1 and 0x3F) shl 8))
                    val h = 1 + (((b1 and 0xC0) shr 6) or (b2 shl 2) or ((b3 and 0x0F) shl 10))
                    ProbedImageMetadata(
                        width = w,
                        height = h,
                        format = "webp",
                        mimeType = "image/webp",
                        fileSizeBytes = totalSize,
                        isIntegrityValid = w > 0 && h > 0,
                        integrityDetails = "Valid WebP VP8L (${w}x${h})"
                    )
                } else {
                    ProbedImageMetadata(format = "webp", mimeType = "image/webp", fileSizeBytes = totalSize, isIntegrityValid = true, integrityDetails = "WebP VP8L")
                }
            }
            "VP8X" -> {
                // Extended WebP: flags at 20, canvas width-1 (24-bit LE) at 24..26, height-1 (24-bit LE) at 27..29
                if (bytes.size >= 30) {
                    val flags = u8(bytes, 20)
                    val animated = (flags and 0x02) != 0
                    val w = 1 + (u8(bytes, 24) or (u8(bytes, 25) shl 8) or (u8(bytes, 26) shl 16))
                    val h = 1 + (u8(bytes, 27) or (u8(bytes, 28) shl 8) or (u8(bytes, 29) shl 16))
                    ProbedImageMetadata(
                        width = w,
                        height = h,
                        format = "webp",
                        mimeType = "image/webp",
                        fileSizeBytes = totalSize,
                        isAnimated = animated,
                        isIntegrityValid = w > 0 && h > 0,
                        integrityDetails = "Valid WebP VP8X (${w}x${h})"
                    )
                } else {
                    ProbedImageMetadata(format = "webp", mimeType = "image/webp", fileSizeBytes = totalSize, isIntegrityValid = true, integrityDetails = "WebP VP8X")
                }
            }
            else -> ProbedImageMetadata(format = "webp", mimeType = "image/webp", fileSizeBytes = totalSize, isIntegrityValid = true, integrityDetails = "WebP ($chunk)")
        }
    }

    private fun parseJpeg(bytes: ByteArray, totalSize: Long?): ProbedImageMetadata {
        var offset = 2
        var width: Int? = null
        var height: Int? = null
        var exifOrientation = 1

        while (offset + 4 <= bytes.size) {
            if (u8(bytes, offset) != 0xFF) {
                offset++
                continue
            }
            while (offset < bytes.size && u8(bytes, offset) == 0xFF) offset++
            if (offset >= bytes.size) break
            val marker = u8(bytes, offset++)
            if (marker == 0xD8 || marker == 0x01 || (marker in 0xD0..0xD7)) continue
            if (marker == 0xD9 || marker == 0xDA) break // EOI or SOS (scan data follows)

            if (offset + 2 > bytes.size) break
            val segLen = u16be(bytes, offset)
            if (segLen < 2) break

            // APP1 EXIF orientation check
            if (marker == 0xE1 && offset + segLen <= bytes.size && segLen > 14 && asciiMatches(bytes, offset + 2, "Exif")) {
                parseExifOrientation(bytes, offset + 8, offset + segLen)?.let { exifOrientation = it }
            }

            // SOF markers (Baseline, Extended, Progressive, Lossless, etc.)
            if (marker in setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)) {
                if (offset + 7 <= bytes.size) {
                    height = u16be(bytes, offset + 3)
                    width = u16be(bytes, offset + 5)
                    break
                }
            }
            offset += segLen
        }

        // Apply EXIF 90/270-degree orientation swap to match rendered display dimensions
        val (displayW, displayH) = if (exifOrientation in setOf(5, 6, 7, 8) && width != null && height != null) {
            height to width
        } else {
            width to height
        }

        return ProbedImageMetadata(
            width = displayW?.takeIf { it > 0 },
            height = displayH?.takeIf { it > 0 },
            format = "jpeg",
            mimeType = "image/jpeg",
            fileSizeBytes = totalSize,
            isIntegrityValid = true,
            integrityDetails = if (displayW != null && displayH != null) "Valid JPEG (${displayW}x${displayH})" else "Valid JPEG header"
        )
    }

    private fun parseExifOrientation(bytes: ByteArray, tiffStart: Int, end: Int): Int? {
        if (tiffStart + 8 > end) return null
        val littleEndian = when {
            bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte() -> true
            bytes[tiffStart] == 'M'.code.toByte() && bytes[tiffStart + 1] == 'M'.code.toByte() -> false
            else -> return null
        }
        val ifdOffset = readU32(bytes, tiffStart + 4, littleEndian)
        val ifdStart = tiffStart + ifdOffset
        if (ifdStart + 2 > end || ifdStart < tiffStart) return null
        val entries = readU16(bytes, ifdStart, littleEndian)
        var pos = ifdStart + 2
        repeat(entries.coerceAtMost(64)) {
            if (pos + 12 > end) return null
            val tag = readU16(bytes, pos, littleEndian)
            if (tag == 0x0112) {
                return readU16(bytes, pos + 8, littleEndian).takeIf { it in 1..8 }
            }
            pos += 12
        }
        return null
    }

    fun inspectAudioFile(file: File): ProbedMediaMetadata {
        if (!file.exists() || !file.isFile) {
            return ProbedMediaMetadata(isIntegrityValid = false, integrityDetails = "Audio file missing")
        }
        val size = file.length()
        if (size < 64L) {
            return ProbedMediaMetadata(fileSizeBytes = size, isIntegrityValid = false, integrityDetails = "Audio file too small ($size bytes)")
        }
        val header = ByteArray(minOf(size, 4096L).toInt())
        RandomAccessFile(file, "r").use { it.read(header) }
        if (looksLikeTextError(header)) {
            return ProbedMediaMetadata(fileSizeBytes = size, isIntegrityValid = false, integrityDetails = "Response is HTML/JSON text, not audio")
        }

        // ISO BMFF / M4A / MP4 audio
        if (header.size >= 12 && asciiMatches(header, 4, "ftyp")) {
            val mp4 = Mp4HeaderParser.parseLocalFile(file)
            return mp4.copy(
                container = mp4.container?.takeIf { it.isNotBlank() } ?: "m4a",
                hasAudioTrack = mp4.hasAudioTrack || mp4.audioCodec != AudioCodec.UNKNOWN,
                isIntegrityValid = mp4.isIntegrityValid && (mp4.hasAudioTrack || mp4.audioCodec != AudioCodec.UNKNOWN)
            )
        }

        // MP3: ID3 tag or MPEG audio frame sync (FF Ex / FF Fx)
        val isId3 = header.size >= 10 && asciiMatches(header, 0, "ID3")
        val isMpegSync = header.size >= 4 && u8(header, 0) == 0xFF && (u8(header, 1) and 0xE0) == 0xE0
        if (isId3 || isMpegSync) {
            return ProbedMediaMetadata(
                audioCodec = AudioCodec.MP3,
                rawAudioCodec = "mp3",
                container = "mp3",
                fileSizeBytes = size,
                hasAudioTrack = true,
                isIntegrityValid = true,
                integrityDetails = "Valid MP3 audio (${size} bytes)"
            )
        }

        // OGG / Opus
        if (header.size >= 4 && asciiMatches(header, 0, "OggS")) {
            return ProbedMediaMetadata(
                audioCodec = AudioCodec.OPUS,
                rawAudioCodec = "ogg",
                container = "ogg",
                fileSizeBytes = size,
                hasAudioTrack = true,
                isIntegrityValid = true,
                integrityDetails = "Valid OGG audio"
            )
        }

        // FLAC
        if (header.size >= 4 && asciiMatches(header, 0, "fLaC")) {
            return ProbedMediaMetadata(
                audioCodec = AudioCodec.FLAC,
                rawAudioCodec = "flac",
                container = "flac",
                fileSizeBytes = size,
                hasAudioTrack = true,
                isIntegrityValid = true,
                integrityDetails = "Valid FLAC audio"
            )
        }

        return ProbedMediaMetadata(
            fileSizeBytes = size,
            isIntegrityValid = false,
            integrityDetails = "Unrecognized audio container header"
        )
    }

    fun inspectAudioHeaderBytes(bytes: ByteArray, contentType: String?, totalSize: Long?): ProbedMediaMetadata? {
        if (bytes.size < 12 || looksLikeTextError(bytes)) return null
        if (asciiMatches(bytes, 4, "ftyp")) {
            val mp4 = Mp4HeaderParser.parseFromBuffer(bytes, totalFileSizeBytes = totalSize)
            return if (mp4 != null) {
                mp4.copy(
                    container = "m4a",
                    audioCodec = mp4.audioCodec.takeIf { it != AudioCodec.UNKNOWN } ?: AudioCodec.AAC,
                    hasAudioTrack = true
                )
            } else {
                ProbedMediaMetadata(
                    audioCodec = AudioCodec.AAC,
                    container = "m4a",
                    fileSizeBytes = totalSize,
                    hasAudioTrack = true,
                    isIntegrityValid = true
                )
            }
        }
        val isId3 = asciiMatches(bytes, 0, "ID3")
        val isMpegSync = u8(bytes, 0) == 0xFF && (u8(bytes, 1) and 0xE0) == 0xE0
        if (isId3 || isMpegSync || contentType?.contains("mpeg", ignoreCase = true) == true) {
            return ProbedMediaMetadata(
                audioCodec = AudioCodec.MP3,
                rawAudioCodec = "mp3",
                container = "mp3",
                fileSizeBytes = totalSize,
                hasAudioTrack = true,
                isIntegrityValid = true
            )
        }
        return null
    }

    fun extensionForFormat(format: String?, mimeType: String?, fallbackUrl: String? = null): String {
        val f = format?.lowercase().orEmpty()
        val m = mimeType?.lowercase().orEmpty()
        return when {
            f == "jpeg" || f == "jpg" || m.contains("jpeg") -> "jpg"
            f == "webp" || m.contains("webp") -> "webp"
            f == "png" || m.contains("png") -> "png"
            f == "gif" || m.contains("gif") -> "gif"
            f == "heic" || m.contains("heic") -> "heic"
            f == "avif" || m.contains("avif") -> "avif"
            f == "m4a" || m.contains("audio/mp4") || m.contains("audio/m4a") -> "m4a"
            f == "mp3" || m.contains("audio/mpeg") -> "mp3"
            f == "aac" || m.contains("audio/aac") -> "aac"
            f == "ogg" || m.contains("audio/ogg") -> "ogg"
            f == "flac" || m.contains("audio/flac") -> "flac"
            else -> {
                val pathExt = fallbackUrl?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase()
                if (pathExt in setOf("jpg", "jpeg", "webp", "png", "gif", "heic", "avif", "m4a", "mp3", "aac", "ogg")) {
                    if (pathExt == "jpeg") "jpg" else pathExt!!
                } else {
                    "jpg"
                }
            }
        }
    }

    fun mimeForExtension(ext: String): String = when (ext.lowercase().trimStart('.')) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "heic" -> "image/heic"
        "avif" -> "image/avif"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        else -> "video/mp4"
    }

    private fun looksLikeTextError(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 64)
        val text = String(bytes, 0, sampleLen, Charsets.ISO_8859_1).trimStart().lowercase()
        return text.startsWith("<!doctype") || text.startsWith("<html") || text.startsWith("<?xml") || text.startsWith("{\"")
    }

    private fun readTail(file: File, maxBytes: Int): ByteArray {
        val len = file.length()
        val take = minOf(len, maxBytes.toLong()).toInt()
        val buf = ByteArray(take)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(len - take)
            raf.readFully(buf)
        }
        return buf
    }

    private fun indexOfAscii(haystack: ByteArray, needle: String): Int {
        val nBytes = needle.toByteArray(Charsets.ISO_8859_1)
        outer@ for (i in 0..(haystack.size - nBytes.size)) {
            for (j in nBytes.indices) {
                if (haystack[i + j] != nBytes[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun asciiMatches(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (offset + text.length > bytes.size) return false
        for (i in text.indices) {
            if (bytes[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16be(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun u16le(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u32be(b: ByteArray, i: Int): Int =
        (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)

    private fun readU16(b: ByteArray, i: Int, le: Boolean): Int = if (le) u16le(b, i) else u16be(b, i)
    private fun readU32(b: ByteArray, i: Int, le: Boolean): Int = if (le) {
        u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16) or (u8(b, i + 3) shl 24)
    } else {
        u32be(b, i)
    }
}
