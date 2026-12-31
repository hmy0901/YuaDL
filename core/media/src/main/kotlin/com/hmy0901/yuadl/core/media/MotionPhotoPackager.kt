package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

sealed class MotionPhotoPackageResult {
    data class Success(
        val outputFile: File,
        val jpegByteLength: Long,
        val videoOffset: Long,
        val videoLength: Long,
        val embeddedVideoSha256: String,
        val outputFileSha256: String,
        val isExperimentalPendingSamsungGalleryVerification: Boolean = true
    ) : MotionPhotoPackageResult()

    data class Incompatible(val reason: String) : MotionPhotoPackageResult()
    data class Failed(val reason: String, val cause: Throwable? = null) : MotionPhotoPackageResult()
}

data class MotionPhotoInspection(
    val isValidMotionPhoto: Boolean,
    val jpegEndOffset: Long? = null,
    val videoOffset: Long? = null,
    val videoLength: Long? = null,
    val embeddedVideoSha256: String? = null,
    val embeddedVideoMetadata: ProbedMediaMetadata? = null,
    val xmpDeclaredLength: Long? = null,
    val detail: String = ""
)

/**
 * Pure-Kotlin lossless Android Motion Photo 1.0 (XMP Container:Directory + GCamera:MotionPhoto)
 * packager, inspector, and extractor.
 *
 * Guarantees:
 * - Zero re-encoding of either the primary JPEG image or the embedded MP4 video stream.
 * - Preserves existing EXIF APP1 metadata untouched; inserts/replaces standard APP1 XMP packet
 *   referencing exact Primary (`image/jpeg`) and MotionPhoto (`video/mp4`, `Item:Length=<mp4Len>`).
 * - Rejects non-JPEG images, corrupt/non-MP4 videos, or oversized payloads (> 256 MiB) instead of
 *   producing a fake/broken Motion Photo; callers fall back cleanly to paired still + video files.
 * - Honest compatibility status: standards-compliant Motion Photo 1.0 XMP layout, marked
 *   experimental / pending real-device Samsung Gallery verification (Galaxy S25 Ultra / Tab S9).
 */
object MotionPhotoPackager {

    const val MAX_EMBEDDED_VIDEO_BYTES: Long = 256L * 1024L * 1024L
    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private val itemLengthRegex = Regex(
        """Item:Semantic\s*=\s*["']MotionPhoto["'][^>]*?Item:Length\s*=\s*["'](\d+)["']|Item:Length\s*=\s*["'](\d+)["'][^>]*?Item:Semantic\s*=\s*["']MotionPhoto["']""",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )
    private val microVideoOffsetRegex = Regex("""GCamera:MicroVideoOffset\s*=\s*["'](\d+)["']""")

    fun packageLosslessJpegMotionPhoto(
        jpegFile: File,
        mp4File: File,
        outputFile: File,
        presentationTimestampUs: Long = -1L
    ): MotionPhotoPackageResult {
        if (!jpegFile.exists() || !jpegFile.isFile || jpegFile.length() < 16L) {
            return MotionPhotoPackageResult.Incompatible("Source JPEG missing or too small")
        }
        if (!mp4File.exists() || !mp4File.isFile || mp4File.length() < 32L) {
            return MotionPhotoPackageResult.Incompatible("Source MP4 missing or too small")
        }
        val mp4Len = mp4File.length()
        if (mp4Len > MAX_EMBEDDED_VIDEO_BYTES) {
            return MotionPhotoPackageResult.Incompatible(
                "Video size ($mp4Len B) exceeds safe Motion Photo single-file limit ($MAX_EMBEDDED_VIDEO_BYTES B)"
            )
        }

        val imgMeta = ImageHeaderParser.parseImageFile(jpegFile)
        if (!imgMeta.isIntegrityValid || imgMeta.format != "jpeg") {
            return MotionPhotoPackageResult.Incompatible(
                "Lossless Motion Photo packaging requires a valid JPEG still (got ${imgMeta.format ?: "unknown"})"
            )
        }
        val mp4Meta = Mp4HeaderParser.parseLocalFile(mp4File)
        if (!mp4Meta.isIntegrityValid || !mp4Meta.hasVideoTrack) {
            return MotionPhotoPackageResult.Incompatible(
                "Source motion video is not a valid MP4 with video track (${mp4Meta.integrityDetails})"
            )
        }

        return try {
            val rawJpeg = jpegFile.readBytes()
            val eoiEnd = findJpegEoiEnd(rawJpeg)
                ?: return MotionPhotoPackageResult.Incompatible("Source JPEG missing valid EOI marker (0xFF 0xD9)")
            val cleanJpeg = if (eoiEnd == rawJpeg.size) rawJpeg else rawJpeg.copyOf(eoiEnd)

            val xmpXml = buildMotionPhotoXmpPacket(
                videoLengthBytes = mp4Len,
                presentationTimestampUs = presentationTimestampUs
            )
            val jpegWithXmp = injectOrReplaceXmpApp1(cleanJpeg, xmpXml)
                ?: return MotionPhotoPackageResult.Failed("Failed to insert Motion Photo XMP APP1 segment into JPEG")

            outputFile.parentFile?.mkdirs()
            val tempOut = File(outputFile.parentFile, "${outputFile.name}.mp.tmp")
            val outDigest = MessageDigest.getInstance("SHA-256")
            val vidDigest = MessageDigest.getInstance("SHA-256")

            FileOutputStream(tempOut).use { fos ->
                fos.write(jpegWithXmp)
                outDigest.update(jpegWithXmp)

                FileInputStream(mp4File).use { fis ->
                    val buf = ByteArray(131_072)
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        outDigest.update(buf, 0, n)
                        vidDigest.update(buf, 0, n)
                    }
                }
                fos.flush()
            }

            // Self-verify packaged output before atomic commit!
            val verification = inspectMotionPhoto(tempOut)
            val expectedVidSha = vidDigest.digest().toHex()
            if (!verification.isValidMotionPhoto ||
                verification.videoOffset != jpegWithXmp.size.toLong() ||
                verification.videoLength != mp4Len ||
                verification.embeddedVideoSha256 != expectedVidSha
            ) {
                tempOut.delete()
                return MotionPhotoPackageResult.Failed(
                    "Post-package Motion Photo self-verification failed: ${verification.detail}"
                )
            }

            if (outputFile.exists()) outputFile.delete()
            if (!tempOut.renameTo(outputFile)) {
                tempOut.copyTo(outputFile, overwrite = true)
                tempOut.delete()
            }

            MotionPhotoPackageResult.Success(
                outputFile = outputFile,
                jpegByteLength = jpegWithXmp.size.toLong(),
                videoOffset = jpegWithXmp.size.toLong(),
                videoLength = mp4Len,
                embeddedVideoSha256 = expectedVidSha,
                outputFileSha256 = outDigest.digest().toHex(),
                isExperimentalPendingSamsungGalleryVerification = true
            )
        } catch (e: Exception) {
            MotionPhotoPackageResult.Failed("Motion Photo packaging error: ${e.message}", e)
        }
    }

    fun inspectMotionPhoto(file: File): MotionPhotoInspection {
        if (!file.exists() || !file.isFile || file.length() < 64L) {
            return MotionPhotoInspection(isValidMotionPhoto = false, detail = "File missing or too small")
        }
        val totalSize = file.length()
        val headerLen = minOf(totalSize, 131_072L).toInt()
        val header = ByteArray(headerLen)
        RandomAccessFile(file, "r").use { it.readFully(header) }
        if ((header[0].toInt() and 0xFF) != 0xFF || (header[1].toInt() and 0xFF) != 0xD8) {
            return MotionPhotoInspection(isValidMotionPhoto = false, detail = "Not a JPEG container")
        }

        val xmpString = extractXmpStringFromJpegHeader(header)
        val declaredVideoLen = xmpString?.let { parseMotionPhotoLengthFromXmp(it) }
            ?: return MotionPhotoInspection(isValidMotionPhoto = false, detail = "No Motion Photo XMP Container:Directory length found")

        if (declaredVideoLen <= 32L || declaredVideoLen >= totalSize - 16L) {
            return MotionPhotoInspection(
                isValidMotionPhoto = false,
                xmpDeclaredLength = declaredVideoLen,
                detail = "Declared video length $declaredVideoLen out of range for file size $totalSize"
            )
        }

        val videoOffset = totalSize - declaredVideoLen
        // Verify JPEG EOI immediately precedes videoOffset AND MP4 `ftyp` starts right at videoOffset
        val boundary = ByteArray(minOf(16L, declaredVideoLen).toInt())
        val eoiCheck = ByteArray(2)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(videoOffset - 2L)
            raf.readFully(eoiCheck)
            raf.seek(videoOffset)
            raf.readFully(boundary)
        }
        val hasEoi = (eoiCheck[0].toInt() and 0xFF) == 0xFF && (eoiCheck[1].toInt() and 0xFF) == 0xD9
        val hasFtyp = boundary.size >= 8 &&
            boundary[4] == 'f'.code.toByte() &&
            boundary[5] == 't'.code.toByte() &&
            boundary[6] == 'y'.code.toByte() &&
            boundary[7] == 'p'.code.toByte()

        if (!hasFtyp) {
            return MotionPhotoInspection(
                isValidMotionPhoto = false,
                jpegEndOffset = videoOffset,
                videoOffset = videoOffset,
                videoLength = declaredVideoLen,
                xmpDeclaredLength = declaredVideoLen,
                detail = "Expected ISO BMFF ftyp box at offset $videoOffset, not found"
            )
        }

        // Extract embedded MP4 slice to a temporary verification stream/file or parse in-memory when <= 32 MiB
        val tmpMp4 = File.createTempFile("yuadl_mp_verify_", ".mp4")
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(videoOffset)
                FileOutputStream(tmpMp4).use { fos ->
                    val buf = ByteArray(131_072)
                    var remaining = declaredVideoLen
                    while (remaining > 0L) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        md.update(buf, 0, n)
                        remaining -= n
                    }
                    fos.flush()
                }
            }
            val mp4Meta = Mp4HeaderParser.parseLocalFile(tmpMp4)
            val sha = md.digest().toHex()
            val valid = mp4Meta.isIntegrityValid && mp4Meta.hasVideoTrack
            MotionPhotoInspection(
                isValidMotionPhoto = valid,
                jpegEndOffset = videoOffset,
                videoOffset = videoOffset,
                videoLength = declaredVideoLen,
                embeddedVideoSha256 = sha,
                embeddedVideoMetadata = mp4Meta,
                xmpDeclaredLength = declaredVideoLen,
                detail = if (valid) {
                    "Valid Motion Photo 1.0 (eoiBeforeVideo=$hasEoi, offset=$videoOffset, len=$declaredVideoLen, ${mp4Meta.width}x${mp4Meta.height} ${mp4Meta.videoCodec})"
                } else {
                    "Embedded MP4 failed integrity check: ${mp4Meta.integrityDetails}"
                }
            )
        } finally {
            tmpMp4.delete()
        }
    }

    fun extractEmbeddedMp4(motionPhotoFile: File, outputMp4File: File): Boolean {
        val info = inspectMotionPhoto(motionPhotoFile)
        val offset = info.videoOffset ?: return false
        val len = info.videoLength ?: return false
        if (!info.isValidMotionPhoto) return false
        outputMp4File.parentFile?.mkdirs()
        RandomAccessFile(motionPhotoFile, "r").use { raf ->
            raf.seek(offset)
            FileOutputStream(outputMp4File).use { fos ->
                val buf = ByteArray(131_072)
                var rem = len
                while (rem > 0L) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                    rem -= n
                }
                fos.flush()
            }
        }
        return outputMp4File.length() == len
    }

    fun buildMotionPhotoXmpPacket(
        videoLengthBytes: Long,
        presentationTimestampUs: Long = -1L
    ): String = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="YuaDL MotionPhoto 1.0">
         <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
          <rdf:Description rdf:about=""
            xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
            xmlns:Container="http://ns.google.com/photos/1.0/container/"
            xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
            GCamera:MotionPhoto="1"
            GCamera:MotionPhotoVersion="1"
            GCamera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs"
            GCamera:MicroVideo="1"
            GCamera:MicroVideoVersion="1"
            GCamera:MicroVideoOffset="$videoLengthBytes"
            GCamera:MicroVideoPresentationTimestampUs="$presentationTimestampUs">
           <Container:Directory>
            <rdf:Seq>
             <rdf:li rdf:parseType="Resource">
              <Container:Item
                Item:Mime="image/jpeg"
                Item:Semantic="Primary"
                Item:Length="0"
                Item:Padding="0"/>
             </rdf:li>
             <rdf:li rdf:parseType="Resource">
              <Container:Item
                Item:Mime="video/mp4"
                Item:Semantic="MotionPhoto"
                Item:Length="$videoLengthBytes"
                Item:Padding="0"/>
             </rdf:li>
            </rdf:Seq>
           </Container:Directory>
          </rdf:Description>
         </rdf:RDF>
        </x:xmpmeta>
    """.trimIndent()

    fun parseMotionPhotoLengthFromXmp(xmp: String): Long? {
        itemLengthRegex.find(xmp)?.let { m ->
            val v = m.groupValues[1].ifBlank { m.groupValues[2] }.toLongOrNull()
            if (v != null && v > 0L) return v
        }
        microVideoOffsetRegex.find(xmp)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        return null
    }

    private fun extractXmpStringFromJpegHeader(bytes: ByteArray): String? {
        var pos = 2
        while (pos + 4 <= bytes.size) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) {
                pos++
                continue
            }
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= bytes.size) break
            val marker = bytes[pos++].toInt() and 0xFF
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (marker == 0xDA || marker == 0xD9) break
            if (pos + 2 > bytes.size) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > bytes.size) break
            if (marker == 0xE1 && segLen > 2 + XMP_HEADER.length) {
                val hdr = String(bytes, pos + 2, XMP_HEADER.length, Charsets.ISO_8859_1)
                if (hdr == XMP_HEADER) {
                    return String(bytes, pos + 2 + XMP_HEADER.length, segLen - 2 - XMP_HEADER.length, Charsets.UTF_8)
                }
            }
            pos += segLen
        }
        return null
    }

    private fun injectOrReplaceXmpApp1(jpeg: ByteArray, xmpXml: String): ByteArray? {
        if (jpeg.size < 4 || (jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8) return null
        val xmpPayload = XMP_HEADER.toByteArray(Charsets.ISO_8859_1) + xmpXml.toByteArray(Charsets.UTF_8)
        val app1Len = xmpPayload.size + 2
        if (app1Len > 65_535) return null

        val out = ByteArrayOutputStream(jpeg.size + app1Len + 4)
        out.write(0xFF); out.write(0xD8) // SOI

        var pos = 2
        var xmpInserted = false

        fun writeXmpSegment() {
            if (xmpInserted) return
            out.write(0xFF); out.write(0xE1)
            out.write((app1Len shr 8) and 0xFF)
            out.write(app1Len and 0xFF)
            out.write(xmpPayload)
            xmpInserted = true
        }

        while (pos < jpeg.size) {
            if ((jpeg[pos].toInt() and 0xFF) != 0xFF) {
                writeXmpSegment()
                out.write(jpeg, pos, jpeg.size - pos)
                return out.toByteArray()
            }
            val markerStart = pos
            while (pos < jpeg.size && (jpeg[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpeg.size) {
                writeXmpSegment()
                out.write(jpeg, markerStart, jpeg.size - markerStart)
                return out.toByteArray()
            }
            val marker = jpeg[pos++].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) {
                // Start of Scan or EOI: ensure XMP is inserted right before scan data, then copy remaining verbatim
                writeXmpSegment()
                out.write(jpeg, markerStart, jpeg.size - markerStart)
                return out.toByteArray()
            }
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(jpeg, markerStart, pos - markerStart)
                continue
            }
            if (pos + 2 > jpeg.size) {
                writeXmpSegment()
                out.write(jpeg, markerStart, jpeg.size - markerStart)
                return out.toByteArray()
            }
            val segLen = ((jpeg[pos].toInt() and 0xFF) shl 8) or (jpeg[pos + 1].toInt() and 0xFF)
            val segEnd = pos + segLen
            if (segLen < 2 || segEnd > jpeg.size) {
                writeXmpSegment()
                out.write(jpeg, markerStart, jpeg.size - markerStart)
                return out.toByteArray()
            }

            val isExistingXmp = marker == 0xE1 && segLen > 2 + XMP_HEADER.length &&
                String(jpeg, pos + 2, XMP_HEADER.length, Charsets.ISO_8859_1) == XMP_HEADER

            if (isExistingXmp) {
                // Replace existing XMP APP1 with our Motion Photo XMP (preserving all EXIF APP1 segments!)
                writeXmpSegment()
            } else {
                // Preserve APP0 (JFIF) and APP1 (EXIF) verbatim before inserting XMP
                out.write(jpeg, markerStart, segEnd - markerStart)
                val isExif = marker == 0xE1 && segLen > 8 &&
                    String(jpeg, pos + 2, 4, Charsets.ISO_8859_1) == "Exif"
                if (isExif && !xmpInserted) {
                    writeXmpSegment()
                }
            }
            pos = segEnd
        }

        if (!xmpInserted) writeXmpSegment()
        return out.toByteArray()
    }

    private fun findJpegEoiEnd(bytes: ByteArray): Int? {
        for (i in bytes.size - 2 downTo 2) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xFF) == 0xD9) {
                return i + 2
            }
        }
        return null
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
