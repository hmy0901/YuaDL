package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Inspects remote stream headers (via minimal HTTP Range requests) and verifies
 * completed local media files for real codec, resolution, FPS, bitrate, HDR, and integrity.
 */
interface MediaInspector {
    suspend fun probeRemoteMp4(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxMoovFetchBytes: Long = 2L * 1024 * 1024
    ): ProbedMediaMetadata?

    suspend fun inspectLocalFile(file: File): ProbedMediaMetadata
}

open class DefaultMediaInspector(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient()
) : MediaInspector {

    override suspend fun probeRemoteMp4(
        url: String,
        headers: Map<String, String>,
        maxMoovFetchBytes: Long
    ): ProbedMediaMetadata? = withContext(Dispatchers.IO) {
        runCatching {
            val initialRangeSize = 131_072L // 128 KB initial probe
            val initial = fetchRange(url, 0L, initialRangeSize - 1, headers) ?: return@withContext null
            val totalSize = initial.totalSize
            val atoms = Mp4HeaderParser.scanTopLevelAtoms(initial.bytes)
            val ftyp = atoms.firstOrNull { it.type == "ftyp" }
            val brand = if (ftyp != null && ftyp.offset + ftyp.headerSize + 4 <= initial.bytes.size) {
                String(initial.bytes, (ftyp.offset + ftyp.headerSize).toInt(), 4, Charsets.ISO_8859_1)
            } else null

            val moov = atoms.firstOrNull { it.type == "moov" }
            if (moov != null) {
                val moovEndInFile = moov.offset + moov.size
                if (moovEndInFile <= initial.bytes.size) {
                    return@withContext Mp4HeaderParser.parseFromBuffer(initial.bytes, totalSize)
                }
                // moov started at front (faststart) but exceeds 128 KB — fetch exact remaining moov bytes
                if (moov.size <= maxMoovFetchBytes) {
                    val fullMoov = fetchRange(url, moov.offset, moovEndInFile - 1, headers)
                    if (fullMoov != null && fullMoov.bytes.size >= moov.headerSize) {
                        return@withContext Mp4HeaderParser.parseMoovBox(
                            moovBoxBytes = fullMoov.bytes,
                            moovPayloadOffset = moov.headerSize,
                            moovEnd = fullMoov.bytes.size,
                            containerBrand = brand,
                            totalFileSizeBytes = totalSize
                        )
                    }
                }
                // Fallback: parse what we already have in initial buffer (enough for mvhd/tkhd/stsd)
                return@withContext Mp4HeaderParser.parseFromBuffer(initial.bytes, totalSize)
            }

            // If mdat came before moov (tail moov), fetch the tail if totalSize is known
            val mdat = atoms.firstOrNull { it.type == "mdat" }
            if (mdat != null && totalSize != null) {
                val afterMdat = mdat.offset + mdat.size
                val tailLen = totalSize - afterMdat
                if (afterMdat in 1 until totalSize && tailLen in 16..maxMoovFetchBytes) {
                    val tail = fetchRange(url, afterMdat, totalSize - 1, headers)
                    if (tail != null) {
                        val tailAtoms = Mp4HeaderParser.scanTopLevelAtoms(tail.bytes)
                        val tailMoov = tailAtoms.firstOrNull { it.type == "moov" }
                        if (tailMoov != null) {
                            return@withContext Mp4HeaderParser.parseMoovBox(
                                moovBoxBytes = tail.bytes,
                                moovPayloadOffset = (tailMoov.offset + tailMoov.headerSize).toInt(),
                                moovEnd = minOf(tail.bytes.size, (tailMoov.offset + tailMoov.size).toInt()),
                                containerBrand = brand,
                                totalFileSizeBytes = totalSize
                            )
                        }
                    }
                }
            }

            // Last resort: return container size only if known
            totalSize?.let {
                ProbedMediaMetadata(
                    container = brand?.lowercase(),
                    fileSizeBytes = it,
                    isIntegrityValid = false,
                    integrityDetails = "Remote header probe returned file size only (moov not in probe window)"
                )
            }
        }.getOrNull()
    }

    override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = withContext(Dispatchers.IO) {
        Mp4HeaderParser.parseLocalFile(file)
    }

    private data class RangeResponse(val bytes: ByteArray, val totalSize: Long?)

    private fun fetchRange(
        url: String,
        start: Long,
        endInclusive: Long,
        headers: Map<String, String>
    ): RangeResponse? {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$endInclusive")
            .get()
        var hasUa = false
        headers.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
            reqBuilder.header(k, v)
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", YuaHttpClientFactory.MOBILE_SAFARI_UA)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code != 206 && resp.code != 200) return null
            val contentRange = resp.header("Content-Range")
            val totalSize = parseTotalSizeFromContentRange(contentRange)
                ?: resp.header("Content-Length")?.toLongOrNull()
            val body = resp.body ?: return null
            val maxRead = (endInclusive - start + 1).coerceAtMost(2L * 1024 * 1024).toInt()
            val bytes = if (resp.code == 206) {
                body.bytes()
            } else {
                // Server ignored Range and sent 200; read only prefix and cancel stream cleanly
                val stream = body.byteStream()
                val buf = ByteArray(maxRead)
                var totalRead = 0
                while (totalRead < maxRead) {
                    val n = stream.read(buf, totalRead, maxRead - totalRead)
                    if (n <= 0) break
                    totalRead += n
                }
                if (totalRead == buf.size) buf else buf.copyOf(totalRead)
            }
            return RangeResponse(bytes = bytes, totalSize = totalSize)
        }
    }

    companion object {
        private val contentRangeRegex = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

        fun parseTotalSizeFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            return contentRangeRegex.find(header)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }
    }
}
