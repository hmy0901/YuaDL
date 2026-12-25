package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.VideoCodec
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.round

/**
 * Pure-Kotlin ISO BMFF (MP4/MOV) box parser for fast remote Range probing
 * and local file inspection without external native dependencies.
 */
object Mp4HeaderParser {

    data class TopLevelAtom(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    )

    private data class TrackParseResult(
        var handlerType: String? = null,
        var tkhdWidth: Int? = null,
        var tkhdHeight: Int? = null,
        var isRotated90Or270: Boolean = false,
        var stsdWidth: Int? = null,
        var stsdHeight: Int? = null,
        var codecFourCc: String? = null,
        var mdhdTimescale: Long = 0,
        var mdhdDuration: Long = 0,
        var totalSamples: Long = 0,
        var totalSampleDelta: Long = 0,
        var totalTrackBytes: Long = 0,
        var btrtAvgBitrate: Long? = null,
        var esdsAvgBitrate: Long? = null,
        var audioChannels: Int? = null,
        var audioSampleRateHz: Int? = null,
        var colorPrimaries: Int? = null,
        var colorTransfer: Int? = null,
        var colorMatrix: Int? = null,
        var hasDolbyVision: Boolean = false
    )

    fun scanTopLevelAtoms(bytes: ByteArray, baseOffset: Long = 0L): List<TopLevelAtom> {
        val result = mutableListOf<TopLevelAtom>()
        var pos = 0
        while (pos + 8 <= bytes.size) {
            val rawSize = readUInt32(bytes, pos)
            val type = readFourCc(bytes, pos + 4)
            var headerSize = 8
            val atomSize = when {
                rawSize == 1L && pos + 16 <= bytes.size -> {
                    headerSize = 16
                    readUInt64(bytes, pos + 8)
                }
                rawSize == 0L -> (bytes.size - pos).toLong()
                else -> rawSize
            }
            if (atomSize < headerSize) break
            result.add(TopLevelAtom(type = type, offset = baseOffset + pos, size = atomSize, headerSize = headerSize))
            if (atomSize > bytes.size - pos) break
            pos += atomSize.toInt()
        }
        return result
    }

    fun parseLocalFile(file: File): ProbedMediaMetadata {
        if (!file.exists() || !file.isFile || file.length() < 32L) {
            return ProbedMediaMetadata(
                fileSizeBytes = if (file.exists()) file.length() else null,
                isIntegrityValid = false,
                integrityDetails = "File missing or smaller than minimal MP4 header"
            )
        }
        val fileLen = file.length()
        var ftypBrand: String? = null
        var hasFtyp = false
        var hasMdat = false
        var moovBytes: ByteArray? = null

        RandomAccessFile(file, "r").use { raf ->
            var offset = 0L
            val header = ByteArray(16)
            while (offset + 8 <= fileLen) {
                raf.seek(offset)
                val read = raf.read(header, 0, minOf(16, (fileLen - offset).toInt()))
                if (read < 8) break
                val rawSize = readUInt32(header, 0)
                val type = readFourCc(header, 4)
                var headerSize = 8
                val atomSize = when {
                    rawSize == 1L && read >= 16 -> {
                        headerSize = 16
                        readUInt64(header, 8)
                    }
                    rawSize == 0L -> fileLen - offset
                    else -> rawSize
                }
                if (atomSize < headerSize || offset + atomSize > fileLen + 16) {
                    // Truncated top-level atom
                    if (type == "mdat" && offset + atomSize > fileLen) {
                        return ProbedMediaMetadata(
                            container = ftypBrand ?: "mp4",
                            fileSizeBytes = fileLen,
                            isIntegrityValid = false,
                            integrityDetails = "Truncated mdat atom: expected ${offset + atomSize} bytes, actual $fileLen bytes"
                        )
                    }
                    break
                }
                when (type) {
                    "ftyp" -> {
                        hasFtyp = true
                        if (atomSize >= 12) {
                            val b = ByteArray(minOf(atomSize, 64).toInt())
                            raf.seek(offset)
                            raf.readFully(b)
                            ftypBrand = readFourCc(b, headerSize)
                        }
                    }
                    "mdat" -> {
                        if (atomSize > headerSize) hasMdat = true
                    }
                    "moov" -> {
                        // Cap moov read to 32 MB to keep memory bounded
                        if (atomSize <= 32L * 1024 * 1024) {
                            val buf = ByteArray(atomSize.toInt())
                            raf.seek(offset)
                            raf.readFully(buf)
                            moovBytes = buf
                        }
                    }
                }
                offset += atomSize
            }
        }

        val moov = moovBytes ?: return ProbedMediaMetadata(
            container = ftypBrand,
            fileSizeBytes = fileLen,
            isIntegrityValid = false,
            integrityDetails = "Missing moov atom (incomplete or non-MP4 file)"
        )

        val parsed = parseMoovBox(
            moovBoxBytes = moov,
            moovPayloadOffset = if (readUInt32(moov, 0) == 1L) 16 else 8,
            moovEnd = moov.size,
            containerBrand = ftypBrand,
            totalFileSizeBytes = fileLen
        )

        val valid = hasFtyp && hasMdat && (parsed.hasVideoTrack || parsed.hasAudioTrack) && (parsed.durationMs ?: 0L) > 0L
        val detail = when {
            valid -> "Valid ISO BMFF container (ftyp + moov + mdat)"
            !hasFtyp -> "Missing ftyp box"
            !hasMdat -> "Missing or empty mdat box"
            !parsed.hasVideoTrack && !parsed.hasAudioTrack -> "No video or audio tracks found in moov"
            else -> "Duration is zero or unreadable"
        }
        return parsed.copy(isIntegrityValid = valid, integrityDetails = detail)
    }

    /**
     * Parses from an in-memory buffer that contains `ftyp` and a full or partial `moov` box.
     */
    fun parseFromBuffer(
        buffer: ByteArray,
        totalFileSizeBytes: Long?
    ): ProbedMediaMetadata? {
        val atoms = scanTopLevelAtoms(buffer)
        val ftyp = atoms.firstOrNull { it.type == "ftyp" }
        val brand = if (ftyp != null && ftyp.offset + ftyp.headerSize + 4 <= buffer.size) {
            readFourCc(buffer, (ftyp.offset + ftyp.headerSize).toInt())
        } else null

        val moov = atoms.firstOrNull { it.type == "moov" } ?: return null
        val start = (moov.offset + moov.headerSize).toInt()
        val end = minOf(buffer.size, (moov.offset + moov.size).toInt())
        if (start >= end) return null

        return parseMoovBox(
            moovBoxBytes = buffer,
            moovPayloadOffset = start,
            moovEnd = end,
            containerBrand = brand,
            totalFileSizeBytes = totalFileSizeBytes
        )
    }

    fun parseMoovBox(
        moovBoxBytes: ByteArray,
        moovPayloadOffset: Int,
        moovEnd: Int,
        containerBrand: String?,
        totalFileSizeBytes: Long?
    ): ProbedMediaMetadata {
        var mvhdDurationMs: Long? = null
        val tracks = mutableListOf<TrackParseResult>()

        iterateChildBoxes(moovBoxBytes, moovPayloadOffset, moovEnd) { type, payloadStart, boxEnd ->
            when (type) {
                "mvhd" -> {
                    mvhdDurationMs = parseMvhdDurationMs(moovBoxBytes, payloadStart, boxEnd)
                }
                "trak" -> {
                    val tr = TrackParseResult()
                    parseTrak(moovBoxBytes, payloadStart, boxEnd, tr)
                    tracks.add(tr)
                }
            }
        }

        val videoTrack = tracks.firstOrNull { it.handlerType == "vide" }
        val audioTrack = tracks.firstOrNull { it.handlerType == "soun" }

        val durationMs = mvhdDurationMs
            ?: videoTrack?.let { computeDurationMs(it.mdhdDuration, it.mdhdTimescale) }
            ?: audioTrack?.let { computeDurationMs(it.mdhdDuration, it.mdhdTimescale) }

        val rawWidth = videoTrack?.stsdWidth?.takeIf { it > 0 } ?: videoTrack?.tkhdWidth?.takeIf { it > 0 }
        val rawHeight = videoTrack?.stsdHeight?.takeIf { it > 0 } ?: videoTrack?.tkhdHeight?.takeIf { it > 0 }
        val (displayWidth, displayHeight) = if (videoTrack?.isRotated90Or270 == true && rawWidth != null && rawHeight != null) {
            rawHeight to rawWidth
        } else {
            rawWidth to rawHeight
        }

        val fps = videoTrack?.let { vt ->
            when {
                vt.totalSamples > 0 && vt.totalSampleDelta > 0 && vt.mdhdTimescale > 0 -> {
                    val computed = vt.totalSamples.toDouble() * vt.mdhdTimescale.toDouble() / vt.totalSampleDelta.toDouble()
                    if (computed in 1.0..240.0) round(computed * 100.0) / 100.0 else null
                }
                else -> null
            }
        }

        val videoDurMs = videoTrack?.let { computeDurationMs(it.mdhdDuration, it.mdhdTimescale) } ?: durationMs
        val audioDurMs = audioTrack?.let { computeDurationMs(it.mdhdDuration, it.mdhdTimescale) } ?: durationMs

        val videoBitrateBps = when {
            videoTrack != null && videoTrack.totalTrackBytes > 0 && videoDurMs != null && videoDurMs > 0 ->
                (videoTrack.totalTrackBytes * 8L * 1000L) / videoDurMs
            videoTrack?.btrtAvgBitrate != null && videoTrack.btrtAvgBitrate!! > 0 -> videoTrack.btrtAvgBitrate
            else -> null
        }

        val audioBitrateBps = when {
            audioTrack != null && audioTrack.totalTrackBytes > 0 && audioDurMs != null && audioDurMs > 0 ->
                (audioTrack.totalTrackBytes * 8L * 1000L) / audioDurMs
            audioTrack?.esdsAvgBitrate != null && audioTrack.esdsAvgBitrate!! > 0 -> audioTrack.esdsAvgBitrate
            audioTrack?.btrtAvgBitrate != null && audioTrack.btrtAvgBitrate!! > 0 -> audioTrack.btrtAvgBitrate
            else -> null
        }

        val totalBitrateBps = when {
            totalFileSizeBytes != null && totalFileSizeBytes > 0 && durationMs != null && durationMs > 0 ->
                (totalFileSizeBytes * 8L * 1000L) / durationMs
            videoBitrateBps != null || audioBitrateBps != null ->
                (videoBitrateBps ?: 0L) + (audioBitrateBps ?: 0L)
            else -> null
        }

        val dynamicRange = inferDynamicRange(
            hasDolbyVision = videoTrack?.hasDolbyVision == true,
            primaries = videoTrack?.colorPrimaries,
            transfer = videoTrack?.colorTransfer
        )

        val container = when (containerBrand?.lowercase()) {
            "isom", "iso2", "iso5", "iso6", "mp41", "mp42", "avc1", "dash" -> "mp4"
            "qt  " -> "mov"
            null -> "mp4"
            else -> containerBrand.trim().lowercase()
        }

        return ProbedMediaMetadata(
            width = displayWidth,
            height = displayHeight,
            fps = fps,
            videoCodec = VideoCodec.fromString(videoTrack?.codecFourCc),
            rawVideoCodec = videoTrack?.codecFourCc,
            audioCodec = AudioCodec.fromString(audioTrack?.codecFourCc),
            rawAudioCodec = audioTrack?.codecFourCc,
            videoBitrateBps = videoBitrateBps,
            audioBitrateBps = audioBitrateBps,
            totalBitrateBps = totalBitrateBps,
            dynamicRange = dynamicRange,
            colorPrimaries = videoTrack?.colorPrimaries,
            colorTransfer = videoTrack?.colorTransfer,
            colorMatrix = videoTrack?.colorMatrix,
            container = container,
            fileSizeBytes = totalFileSizeBytes,
            durationMs = durationMs,
            audioSampleRateHz = audioTrack?.audioSampleRateHz,
            audioChannels = audioTrack?.audioChannels,
            hasVideoTrack = videoTrack != null,
            hasAudioTrack = audioTrack != null,
            isIntegrityValid = videoTrack != null || audioTrack != null,
            integrityDetails = if (videoTrack != null) "Header probed successfully" else "No video track in moov"
        )
    }

    private fun parseMvhdDurationMs(buf: ByteArray, start: Int, end: Int): Long? {
        if (start + 20 > end) return null
        val version = buf[start].toInt() and 0xFF
        return if (version == 1) {
            if (start + 32 > end) return null
            val timescale = readUInt32(buf, start + 20)
            val duration = readUInt64(buf, start + 24)
            computeDurationMs(duration, timescale)
        } else {
            val timescale = readUInt32(buf, start + 12)
            val duration = readUInt32(buf, start + 16)
            computeDurationMs(duration, timescale)
        }
    }

    private fun parseTrak(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        iterateChildBoxes(buf, start, end) { type, pStart, bEnd ->
            when (type) {
                "tkhd" -> parseTkhd(buf, pStart, bEnd, tr)
                "mdia" -> parseMdia(buf, pStart, bEnd, tr)
            }
        }
    }

    private fun parseTkhd(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        if (start + 4 > end) return
        val version = buf[start].toInt() and 0xFF
        val matrixOffset = if (version == 1) start + 52 else start + 40
        val dimsOffset = if (version == 1) start + 88 else start + 76
        if (matrixOffset + 16 <= end) {
            // 3x3 matrix: [a, b, u, c, d, v, x, y, w] in 16.16 fixed point
            val a = readInt32(buf, matrixOffset)
            val b = readInt32(buf, matrixOffset + 4)
            val c = readInt32(buf, matrixOffset + 12)
            val d = readInt32(buf, matrixOffset + 16)
            // 90 deg: a=0, b=65536, c=-65536, d=0; 270 deg: a=0, b=-65536, c=65536, d=0
            if (a == 0 && d == 0 && abs(b) > 0 && abs(c) > 0) {
                tr.isRotated90Or270 = true
            }
        }
        if (dimsOffset + 8 <= end) {
            val w = (readUInt32(buf, dimsOffset) shr 16).toInt()
            val h = (readUInt32(buf, dimsOffset + 4) shr 16).toInt()
            if (w > 0 && h > 0) {
                tr.tkhdWidth = w
                tr.tkhdHeight = h
            }
        }
    }

    private fun parseMdia(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        iterateChildBoxes(buf, start, end) { type, pStart, bEnd ->
            when (type) {
                "mdhd" -> {
                    if (pStart + 20 <= bEnd) {
                        val version = buf[pStart].toInt() and 0xFF
                        if (version == 1 && pStart + 32 <= bEnd) {
                            tr.mdhdTimescale = readUInt32(buf, pStart + 20)
                            tr.mdhdDuration = readUInt64(buf, pStart + 24)
                        } else if (version == 0) {
                            tr.mdhdTimescale = readUInt32(buf, pStart + 12)
                            tr.mdhdDuration = readUInt32(buf, pStart + 16)
                        }
                    }
                }
                "hdlr" -> {
                    if (pStart + 12 <= bEnd) {
                        tr.handlerType = readFourCc(buf, pStart + 8)
                    }
                }
                "minf" -> parseMinf(buf, pStart, bEnd, tr)
            }
        }
    }

    private fun parseMinf(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        iterateChildBoxes(buf, start, end) { type, pStart, bEnd ->
            if (type == "stbl") {
                parseStbl(buf, pStart, bEnd, tr)
            }
        }
    }

    private fun parseStbl(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        iterateChildBoxes(buf, start, end) { type, pStart, bEnd ->
            when (type) {
                "stsd" -> parseStsd(buf, pStart, bEnd, tr)
                "stts" -> parseStts(buf, pStart, bEnd, tr)
                "stsz" -> parseStsz(buf, pStart, bEnd, tr)
            }
        }
    }

    private fun parseStsd(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        if (start + 16 > end) return
        val entryStart = start + 8
        val entrySize = readUInt32(buf, entryStart).toInt()
        val fourCc = readFourCc(buf, entryStart + 4)
        tr.codecFourCc = fourCc
        val entryEnd = minOf(end, entryStart + entrySize)

        when (tr.handlerType) {
            "vide" -> {
                // VisualSampleEntry: header(8) + reserved(6) + data_ref(2) + pre_def/res(16) + w(2) + h(2)
                if (entryStart + 36 <= entryEnd) {
                    val w = readUInt16(buf, entryStart + 32)
                    val h = readUInt16(buf, entryStart + 34)
                    if (w > 0 && h > 0) {
                        tr.stsdWidth = w
                        tr.stsdHeight = h
                    }
                }
                val subBoxesStart = entryStart + 86
                if (subBoxesStart < entryEnd) {
                    iterateChildBoxes(buf, subBoxesStart, entryEnd) { subType, spStart, sbEnd ->
                        when (subType) {
                            "colr" -> {
                                if (spStart + 10 <= sbEnd) {
                                    val colType = readFourCc(buf, spStart)
                                    if (colType == "nclx" || colType == "nclc") {
                                        tr.colorPrimaries = readUInt16(buf, spStart + 4)
                                        tr.colorTransfer = readUInt16(buf, spStart + 6)
                                        tr.colorMatrix = readUInt16(buf, spStart + 8)
                                    }
                                }
                            }
                            "dvcC", "dvvC" -> tr.hasDolbyVision = true
                            "btrt" -> {
                                if (spStart + 12 <= sbEnd) {
                                    val avg = readUInt32(buf, spStart + 8)
                                    if (avg > 0) tr.btrtAvgBitrate = avg
                                }
                            }
                        }
                    }
                }
            }
            "soun" -> {
                // AudioSampleEntry v0: header(8) + res(6) + data_ref(2) + version(2) + rev(2) + vendor(4) + channels(2) + sampleSize(2) + pre(2) + res(2) + sampleRate(4)
                if (entryStart + 36 <= entryEnd) {
                    val version = readUInt16(buf, entryStart + 16)
                    val ch = readUInt16(buf, entryStart + 24)
                    val sr = (readUInt32(buf, entryStart + 32) shr 16).toInt()
                    if (ch in 1..16) tr.audioChannels = ch
                    if (sr in 8000..192000) tr.audioSampleRateHz = sr
                    val subStart = when (version) {
                        1 -> entryStart + 52
                        2 -> entryStart + 72
                        else -> entryStart + 36
                    }
                    if (subStart < entryEnd) {
                        iterateChildBoxes(buf, subStart, entryEnd) { subType, spStart, sbEnd ->
                            when (subType) {
                                "esds" -> parseEsdsAvgBitrate(buf, spStart, sbEnd)?.let { tr.esdsAvgBitrate = it }
                                "btrt" -> {
                                    if (spStart + 12 <= sbEnd) {
                                        val avg = readUInt32(buf, spStart + 8)
                                        if (avg > 0) tr.btrtAvgBitrate = avg
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun parseEsdsAvgBitrate(buf: ByteArray, start: Int, end: Int): Long? {
        // Scan inside esds payload (skip 4 bytes version/flags) for DecoderConfigDescriptor tag 0x04
        var i = start + 4
        while (i + 15 < end) {
            if ((buf[i].toInt() and 0xFF) == 0x04) {
                var p = i + 1
                // Skip variable-length size bytes (up to 4 bytes with MSB continuation)
                var count = 0
                while (p < end && count < 4) {
                    val b = buf[p].toInt() and 0xFF
                    p++
                    count++
                    if ((b and 0x80) == 0) break
                }
                // DecoderConfigDescriptor payload: objectType(1) + streamType(1) + bufferSizeDB(3) + maxBitrate(4) + avgBitrate(4)
                if (p + 13 <= end) {
                    val avg = readUInt32(buf, p + 9)
                    if (avg in 8_000L..5_000_000L) return avg
                }
            }
            i++
        }
        return null
    }

    private fun parseStts(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        if (start + 8 > end) return
        val entryCount = readUInt32(buf, start + 4).toInt()
        var pos = start + 8
        var samples = 0L
        var delta = 0L
        var i = 0
        while (i < entryCount && pos + 8 <= end) {
            val sc = readUInt32(buf, pos)
            val sd = readUInt32(buf, pos + 4)
            samples += sc
            delta += sc * sd
            pos += 8
            i++
        }
        tr.totalSamples = samples
        tr.totalSampleDelta = delta
    }

    private fun parseStsz(buf: ByteArray, start: Int, end: Int, tr: TrackParseResult) {
        if (start + 12 > end) return
        val uniformSize = readUInt32(buf, start + 4)
        val sampleCount = readUInt32(buf, start + 8)
        if (uniformSize > 0) {
            tr.totalTrackBytes = uniformSize * sampleCount
            return
        }
        // Only compute exact track bytes if the full table fits inside our buffer
        val neededEnd = start + 12 + sampleCount * 4L
        if (neededEnd > end) return
        var sum = 0L
        var pos = start + 12
        var i = 0L
        while (i < sampleCount) {
            sum += readUInt32(buf, pos)
            pos += 4
            i++
        }
        tr.totalTrackBytes = sum
    }

    private fun inferDynamicRange(hasDolbyVision: Boolean, primaries: Int?, transfer: Int?): DynamicRange {
        if (hasDolbyVision) return DynamicRange.DOLBY_VISION
        return when (transfer) {
            16 -> DynamicRange.HDR10 // SMPTE ST 2084 (PQ)
            18 -> DynamicRange.HLG   // ARIB STD-B67 (HLG)
            1, 6, 13, 14, 15 -> DynamicRange.SDR
            else -> if (primaries == 9) DynamicRange.HDR_GENERIC else DynamicRange.UNKNOWN
        }
    }

    private fun computeDurationMs(duration: Long, timescale: Long): Long? {
        if (duration <= 0 || timescale <= 0) return null
        return (duration * 1000L) / timescale
    }

    private inline fun iterateChildBoxes(
        buf: ByteArray,
        start: Int,
        end: Int,
        onBox: (type: String, payloadStart: Int, boxEnd: Int) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            val rawSize = readUInt32(buf, pos)
            val type = readFourCc(buf, pos + 4)
            var headerSize = 8
            val boxSize = when {
                rawSize == 1L && pos + 16 <= end -> {
                    headerSize = 16
                    readUInt64(buf, pos + 8)
                }
                rawSize == 0L -> (end - pos).toLong()
                else -> rawSize
            }
            if (boxSize < headerSize) break
            val next = minOf(end.toLong(), pos.toLong() + boxSize).toInt()
            onBox(type, pos + headerSize, next)
            if (pos + boxSize > end) break
            pos = next
        }
    }

    private fun readFourCc(buf: ByteArray, offset: Int): String =
        String(buf, offset, 4, Charsets.ISO_8859_1)

    private fun readUInt16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)

    private fun readInt32(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)

    private fun readUInt32(buf: ByteArray, offset: Int): Long =
        readInt32(buf, offset).toLong() and 0xFFFFFFFFL

    private fun readUInt64(buf: ByteArray, offset: Int): Long {
        val hi = readUInt32(buf, offset)
        val lo = readUInt32(buf, offset + 4)
        return (hi shl 32) or lo
    }
}
