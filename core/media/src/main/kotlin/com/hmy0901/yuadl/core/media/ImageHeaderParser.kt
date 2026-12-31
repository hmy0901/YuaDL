package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.MotionAssetType
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import java.io.File
import java.io.RandomAccessFile

data class ProbedImageMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val format: String? = null, // "jpeg", "webp", "png", "apng", "gif", "heic", "avif"
    val mimeType: String? = null,
    val fileSizeBytes: Long? = null,
    val isAnimated: Boolean = false,
    val isIntegrityValid: Boolean = false,
    val integrityDetails: String? = null,
    val frameCount: Int? = null,
    val durationMs: Long? = null,
    val loopCount: Int? = null,
    val exifOrientation: Int = 1,
    val isMotionPhoto: Boolean = false,
    val embeddedVideoOffset: Long? = null,
    val embeddedVideoLength: Long? = null
) {
    fun inferMotionAssetType(): MotionAssetType = when {
        isMotionPhoto -> MotionAssetType.SINGLE_FILE_MOTION_PHOTO
        format == "gif" && isAnimated -> MotionAssetType.ANIMATED_GIF
        format == "webp" && isAnimated -> MotionAssetType.ANIMATED_WEBP
        format == "apng" || (format == "png" && isAnimated) -> MotionAssetType.ANIMATED_APNG
        (format == "heic" || format == "avif") && isAnimated -> MotionAssetType.ANIMATED_HEIF
        else -> MotionAssetType.STATIC_IMAGE
    }
}

/**
 * Pure Kotlin image and audio header/container parser (zero Android framework dependency).
 * Accurately distinguishes static vs animated GIF/APNG/WebP/HEIF/AVIF and single-file JPEG Motion Photos
 * from real magic bytes, container boxes/chunks, and animation frame tables — never by extension alone.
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
        val headerSlice = if (actualRead == header.size) header else header.copyOf(actualRead)
        var parsed = parseImageBytes(headerSlice, totalFileSizeBytes = size, isCompleteBuffer = actualRead.toLong() == size)
        if (!parsed.isIntegrityValid) return parsed

        // Full-file structural checks and accurate multi-frame / Motion Photo inspection
        when (parsed.format) {
            "png", "apng" -> if (size >= 24L) {
                val tail = readTail(file, 32)
                if (indexOfAscii(tail, "IEND") < 0) {
                    return parsed.copy(isIntegrityValid = false, integrityDetails = "PNG missing IEND trailer (truncated)")
                }
            }
            "jpeg" -> if (size >= 16L) {
                // Check if single-file Motion Photo (MP4 appended after JPEG EOI!)
                val mpInfo = MotionPhotoPackager.inspectMotionPhoto(file)
                if (mpInfo.isValidMotionPhoto) {
                    parsed = parsed.copy(
                        isAnimated = true,
                        isMotionPhoto = true,
                        embeddedVideoOffset = mpInfo.videoOffset,
                        embeddedVideoLength = mpInfo.videoLength,
                        durationMs = mpInfo.embeddedVideoMetadata?.durationMs ?: parsed.durationMs,
                        integrityDetails = "Valid Motion Photo JPEG+MP4 (${parsed.width ?: 0}x${parsed.height ?: 0}, video=${mpInfo.videoLength}B)"
                    )
                } else {
                    // Normal JPEG: must end with EOI 0xFF 0xD9 (possibly followed by trailing zero padding)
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
            }
            "gif" -> {
                // Parse full GIF blocks to get exact frameCount, durationMs, and loopCount (up to 32 MiB safe bound)
                if (size <= 32L * 1024L * 1024L) {
                    val gifStats = parseGifFileStats(file)
                    if (gifStats != null) {
                        parsed = parsed.copy(
                            isAnimated = gifStats.frameCount > 1,
                            frameCount = gifStats.frameCount,
                            durationMs = gifStats.durationMs.takeIf { it > 0L },
                            loopCount = gifStats.loopCount,
                            integrityDetails = "Valid GIF (${parsed.width}x${parsed.height}, ${gifStats.frameCount}f)"
                        )
                    }
                }
            }
            "webp" -> {
                if (parsed.isAnimated && size <= 32L * 1024L * 1024L) {
                    val webpStats = parseAnimatedWebpFileStats(file)
                    if (webpStats != null) {
                        parsed = parsed.copy(
                            isAnimated = webpStats.frameCount > 1,
                            frameCount = webpStats.frameCount,
                            durationMs = webpStats.durationMs.takeIf { it > 0L },
                            loopCount = webpStats.loopCount,
                            integrityDetails = "Valid Animated WebP (${parsed.width}x${parsed.height}, ${webpStats.frameCount}f)"
                        )
                    }
                }
            }
        }
        return parsed
    }

    fun parseImageBytes(
        bytes: ByteArray,
        totalFileSizeBytes: Long? = bytes.size.toLong(),
        isCompleteBuffer: Boolean = totalFileSizeBytes == null || totalFileSizeBytes == bytes.size.toLong()
    ): ProbedImageMetadata {
        if (bytes.size < 12) {
            return ProbedImageMetadata(fileSizeBytes = totalFileSizeBytes, isIntegrityValid = false, integrityDetails = "Buffer too short")
        }
        if (looksLikeTextError(bytes)) {
            return ProbedImageMetadata(fileSizeBytes = totalFileSizeBytes, isIntegrityValid = false, integrityDetails = "Response is HTML/JSON text, not an image")
        }

        // PNG / APNG: 89 50 4E 47 0D 0A 1A 0A
        if (bytes.size >= 24 &&
            u8(bytes, 0) == 0x89 && u8(bytes, 1) == 0x50 && u8(bytes, 2) == 0x4E && u8(bytes, 3) == 0x47 &&
            u8(bytes, 4) == 0x0D && u8(bytes, 5) == 0x0A && u8(bytes, 6) == 0x1A && u8(bytes, 7) == 0x0A
        ) {
            return parsePngOrApng(bytes, totalFileSizeBytes)
        }

        // GIF: GIF87a / GIF89a
        if (bytes.size >= 10 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() && (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            val w = u16le(bytes, 6)
            val h = u16le(bytes, 8)
            val stats = parseGifBytesStats(bytes)
            val animated = when {
                stats.frameCount > 1 -> true
                isCompleteBuffer && stats.frameCount == 1 -> false
                else -> true // Partial header probe of GIF defaults to animated until full file proves 1-frame
            }
            return ProbedImageMetadata(
                width = w.takeIf { it > 0 },
                height = h.takeIf { it > 0 },
                format = "gif",
                mimeType = "image/gif",
                fileSizeBytes = totalFileSizeBytes,
                isAnimated = animated,
                frameCount = stats.frameCount.takeIf { it > 0 && (isCompleteBuffer || it > 1) },
                durationMs = stats.durationMs.takeIf { it > 0L && isCompleteBuffer },
                loopCount = stats.loopCount,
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

        // HEIC/HEIF/AVIF (ISO BMFF `ftyp` with heic/heix/mif1/msf1/hevc/avif/avis)
        if (bytes.size >= 12 && asciiMatches(bytes, 4, "ftyp")) {
            val ftypSize = u32be(bytes, 0).coerceAtMost(bytes.size)
            val majorBrand = String(bytes, 8, 4, Charsets.ISO_8859_1).lowercase()
            val compatBrands = mutableSetOf(majorBrand)
            var p = 16
            while (p + 4 <= ftypSize) {
                compatBrands += String(bytes, p, 4, Charsets.ISO_8859_1).lowercase()
                p += 4
            }
            val imageBrands = setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif", "avis")
            if (compatBrands.any { it in imageBrands }) {
                val isAvif = "avif" in compatBrands || "avis" in compatBrands
                val isAnimatedSeq = "msf1" in compatBrands || "avis" in compatBrands || "hevc" in compatBrands || "hevx" in compatBrands
                return ProbedImageMetadata(
                    format = if (isAvif) "avif" else "heic",
                    mimeType = if (isAvif) "image/avif" else "image/heic",
                    fileSizeBytes = totalFileSizeBytes,
                    isAnimated = isAnimatedSeq,
                    isIntegrityValid = true,
                    integrityDetails = "Valid ISO BMFF ${if (isAnimatedSeq) "animated " else ""}image ($majorBrand)"
                )
            }
        }

        return ProbedImageMetadata(
            fileSizeBytes = totalFileSizeBytes,
            isIntegrityValid = false,
            integrityDetails = "Unrecognized image header magic"
        )
    }

    private fun parsePngOrApng(bytes: ByteArray, totalSize: Long?): ProbedImageMetadata {
        val w = u32be(bytes, 16)
        val h = u32be(bytes, 20)
        var isApng = false
        var frameCount: Int? = null
        var loopCount: Int? = null
        var durationMs = 0L

        var pos = 8
        while (pos + 12 <= bytes.size) {
            val chunkLen = u32be(bytes, pos)
            if (chunkLen < 0 || pos + 12L + chunkLen.toLong() > bytes.size.toLong()) break
            val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            val dataStart = pos + 8
            when (type) {
                "acTL" -> if (chunkLen >= 8) {
                    val frames = u32be(bytes, dataStart)
                    val plays = u32be(bytes, dataStart + 4)
                    if (frames > 1) {
                        isApng = true
                        frameCount = frames
                        loopCount = plays
                    }
                }
                "fcTL" -> if (chunkLen >= 26) {
                    val delayNum = u16be(bytes, dataStart + 20)
                    val delayDen = u16be(bytes, dataStart + 22).let { if (it == 0) 100 else it }
                    durationMs += ((delayNum * 1000L) / delayDen).coerceAtLeast(10L)
                }
                "IEND" -> break
            }
            pos += 12 + chunkLen
        }

        return ProbedImageMetadata(
            width = w.takeIf { it > 0 },
            height = h.takeIf { it > 0 },
            format = if (isApng) "apng" else "png",
            mimeType = if (isApng) "image/apng" else "image/png",
            fileSizeBytes = totalSize,
            isAnimated = isApng,
            frameCount = frameCount,
            durationMs = durationMs.takeIf { it > 0L },
            loopCount = loopCount,
            isIntegrityValid = w > 0 && h > 0,
            integrityDetails = if (w > 0 && h > 0) {
                if (isApng) "Valid APNG (${w}x${h}, ${frameCount}f)" else "Valid PNG (${w}x${h})"
            } else {
                "Invalid PNG dimensions"
            }
        )
    }

    private data class AnimationStats(
        val frameCount: Int,
        val durationMs: Long,
        val loopCount: Int?
    )

    private fun parseGifFileStats(file: File): AnimationStats? = runCatching {
        parseGifBytesStats(file.readBytes())
    }.getOrNull()

    private fun parseGifBytesStats(bytes: ByteArray): AnimationStats {
        if (bytes.size < 14) return AnimationStats(0, 0L, null)
        var pos = 10
        val packed = u8(bytes, pos)
        pos += 3 // packed, bgColor, aspect
        if ((packed and 0x80) != 0) {
            val gctSize = 3 * (1 shl ((packed and 0x07) + 1))
            pos += gctSize
        }

        var frames = 0
        var totalDelayMs = 0L
        var pendingDelayMs = 100L
        var loopCount: Int? = null

        while (pos < bytes.size) {
            when (val introducer = u8(bytes, pos++)) {
                0x3B -> break // Trailer
                0x21 -> { // Extension
                    if (pos >= bytes.size) break
                    val label = u8(bytes, pos++)
                    if (label == 0xF9 && pos + 5 <= bytes.size) {
                        val blockSize = u8(bytes, pos)
                        if (blockSize == 4 && pos + 5 <= bytes.size) {
                            val delayCs = u16le(bytes, pos + 2)
                            pendingDelayMs = (if (delayCs <= 1) 100L else delayCs * 10L)
                        }
                    } else if (label == 0xFF && pos + 12 <= bytes.size) {
                        val appSize = u8(bytes, pos)
                        if (appSize == 11 && pos + 12 <= bytes.size) {
                            val appId = String(bytes, pos + 1, 11, Charsets.ISO_8859_1)
                            val subPos = pos + 1 + appSize
                            if ((appId == "NETSCAPE2.0" || appId == "ANIMEXTS1.0") &&
                                subPos + 4 <= bytes.size && u8(bytes, subPos) >= 3 && u8(bytes, subPos + 1) == 1
                            ) {
                                loopCount = u16le(bytes, subPos + 2)
                            }
                        }
                    }
                    // Skip extension sub-blocks
                    while (pos < bytes.size) {
                        val subLen = u8(bytes, pos++)
                        if (subLen == 0) break
                        pos += subLen
                    }
                }
                0x2C -> { // Image Descriptor
                    if (pos + 9 > bytes.size) break
                    frames++
                    totalDelayMs += pendingDelayMs
                    pendingDelayMs = 100L
                    val imgPacked = u8(bytes, pos + 8)
                    pos += 9
                    if ((imgPacked and 0x80) != 0) {
                        val lctSize = 3 * (1 shl ((imgPacked and 0x07) + 1))
                        pos += lctSize
                    }
                    if (pos >= bytes.size) break
                    pos++ // LZW minimum code size
                    while (pos < bytes.size) {
                        val subLen = u8(bytes, pos++)
                        if (subLen == 0) break
                        pos += subLen
                    }
                }
                else -> break
            }
        }
        return AnimationStats(frames, totalDelayMs, loopCount)
    }

    private fun parseAnimatedWebpFileStats(file: File): AnimationStats? = runCatching {
        parseAnimatedWebpStats(file.readBytes())
    }.getOrNull()

    private fun parseAnimatedWebpStats(bytes: ByteArray): AnimationStats {
        var pos = 12
        var frames = 0
        var durationMs = 0L
        var loopCount: Int? = null
        while (pos + 8 <= bytes.size) {
            val tag = String(bytes, pos, 4, Charsets.ISO_8859_1)
            val chunkSize = u32le(bytes, pos + 4)
            if (chunkSize < 0) break
            val dataStart = pos + 8
            if (tag == "ANIM" && dataStart + 6 <= bytes.size) {
                loopCount = u16le(bytes, dataStart + 4)
            } else if (tag == "ANMF" && dataStart + 16 <= bytes.size) {
                frames++
                val dur = u8(bytes, dataStart + 12) or (u8(bytes, dataStart + 13) shl 8) or (u8(bytes, dataStart + 14) shl 16)
                durationMs += dur.toLong().coerceAtLeast(10L)
            }
            val padded = chunkSize + (chunkSize and 1)
            if (dataStart.toLong() + padded.toLong() > bytes.size.toLong()) break
            pos = dataStart + padded
        }
        return AnimationStats(frames, durationMs, loopCount)
    }

    private fun parseWebp(bytes: ByteArray, totalSize: Long?): ProbedImageMetadata {
        val chunk = String(bytes, 12, 4, Charsets.ISO_8859_1)
        return when (chunk) {
            "VP8 " -> {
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
                if (bytes.size >= 30) {
                    val flags = u8(bytes, 20)
                    val animated = (flags and 0x02) != 0
                    val w = 1 + (u8(bytes, 24) or (u8(bytes, 25) shl 8) or (u8(bytes, 26) shl 16))
                    val h = 1 + (u8(bytes, 27) or (u8(bytes, 28) shl 8) or (u8(bytes, 29) shl 16))
                    val stats = if (animated) parseAnimatedWebpStats(bytes) else null
                    ProbedImageMetadata(
                        width = w,
                        height = h,
                        format = "webp",
                        mimeType = "image/webp",
                        fileSizeBytes = totalSize,
                        isAnimated = animated,
                        frameCount = stats?.frameCount?.takeIf { it > 0 },
                        durationMs = stats?.durationMs?.takeIf { it > 0L },
                        loopCount = stats?.loopCount,
                        isIntegrityValid = w > 0 && h > 0,
                        integrityDetails = "Valid WebP VP8X (${w}x${h}${if (animated) ", animated" else ""})"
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
        var xmpMotionLength: Long? = null
        var hasMotionPhotoXmp = false

        while (offset + 4 <= bytes.size) {
            if (u8(bytes, offset) != 0xFF) {
                offset++
                continue
            }
            while (offset < bytes.size && u8(bytes, offset) == 0xFF) offset++
            if (offset >= bytes.size) break
            val marker = u8(bytes, offset++)
            if (marker == 0xD8 || marker == 0x01 || (marker in 0xD0..0xD7)) continue
            if (marker == 0xD9 || marker == 0xDA) break

            if (offset + 2 > bytes.size) break
            val segLen = u16be(bytes, offset)
            if (segLen < 2) break

            if (marker == 0xE1 && offset + segLen <= bytes.size) {
                if (segLen > 14 && asciiMatches(bytes, offset + 2, "Exif")) {
                    parseExifOrientation(bytes, offset + 8, offset + segLen)?.let { exifOrientation = it }
                } else if (segLen > 32 && asciiMatches(bytes, offset + 2, "http://ns.adobe.com/xap/1.0/")) {
                    val xmpStr = String(bytes, offset + 2 + 29, (segLen - 2 - 29).coerceAtLeast(0), Charsets.UTF_8)
                    val xmpLen = MotionPhotoPackager.parseMotionPhotoLengthFromXmp(xmpStr)
                    if (xmpLen != null && xmpLen > 0L) {
                        hasMotionPhotoXmp = true
                        xmpMotionLength = xmpLen
                    }
                }
            }

            if (marker in setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)) {
                if (offset + 7 <= bytes.size) {
                    height = u16be(bytes, offset + 3)
                    width = u16be(bytes, offset + 5)
                    break
                }
            }
            offset += segLen
        }

        val (displayW, displayH) = if (exifOrientation in setOf(5, 6, 7, 8) && width != null && height != null) {
            height to width
        } else {
            width to height
        }

        val embeddedOffset = if (hasMotionPhotoXmp && totalSize != null && xmpMotionLength != null && xmpMotionLength < totalSize) {
            totalSize - xmpMotionLength
        } else null

        return ProbedImageMetadata(
            width = displayW?.takeIf { it > 0 },
            height = displayH?.takeIf { it > 0 },
            format = "jpeg",
            mimeType = "image/jpeg",
            fileSizeBytes = totalSize,
            isAnimated = hasMotionPhotoXmp,
            exifOrientation = exifOrientation,
            isMotionPhoto = hasMotionPhotoXmp,
            embeddedVideoOffset = embeddedOffset,
            embeddedVideoLength = xmpMotionLength,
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

        if (header.size >= 12 && asciiMatches(header, 4, "ftyp")) {
            val mp4 = Mp4HeaderParser.parseLocalFile(file)
            return mp4.copy(
                container = mp4.container?.takeIf { it.isNotBlank() } ?: "m4a",
                hasAudioTrack = mp4.hasAudioTrack || mp4.audioCodec != AudioCodec.UNKNOWN,
                isIntegrityValid = mp4.isIntegrityValid && (mp4.hasAudioTrack || mp4.audioCodec != AudioCodec.UNKNOWN)
            )
        }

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
            f == "apng" || m.contains("apng") -> "png"
            f == "png" || m.contains("png") -> "png"
            f == "gif" || m.contains("gif") -> "gif"
            f == "heic" || m.contains("heic") -> "heic"
            f == "avif" || m.contains("avif") -> "avif"
            f == "m4a" || m.contains("audio/mp4") || m.contains("audio/m4a") -> "m4a"
            f == "mp3" || m.contains("audio/mpeg") -> "mp3"
            f == "aac" || m.contains("audio/aac") -> "aac"
            f == "ogg" || m.contains("audio/ogg") -> "ogg"
            f == "flac" || m.contains("audio/flac") -> "flac"
            f == "mp4" || m.contains("video/mp4") -> "mp4"
            f == "mov" || m.contains("quicktime") -> "mov"
            else -> {
                val pathExt = fallbackUrl?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase()
                if (pathExt in setOf("jpg", "jpeg", "webp", "png", "gif", "heic", "avif", "m4a", "mp3", "aac", "ogg", "mp4", "mov")) {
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
        "apng" -> "image/apng"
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
    private fun u32le(b: ByteArray, i: Int): Int =
        u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16) or (u8(b, i + 3) shl 24)

    private fun readU16(b: ByteArray, i: Int, le: Boolean): Int = if (le) u16le(b, i) else u16be(b, i)
    private fun readU32(b: ByteArray, i: Int, le: Boolean): Int = if (le) u32le(b, i) else u32be(b, i)
}
