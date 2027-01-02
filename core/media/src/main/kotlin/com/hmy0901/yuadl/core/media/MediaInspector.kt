package com.hmy0901.yuadl.core.media

import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Inspects remote stream headers via bounded HTTP Range requests (handling both front faststart
 * `moov` and tail `moov` after 32-bit or >4GB `mdat`) and verifies local files for integrity.
 */
interface MediaInspector {
    suspend fun probeRemoteMp4(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxMoovFetchBytes: Long = 2L * 1024 * 1024
    ): ProbedMediaMetadata?

    suspend fun probeRemoteImage(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): ProbedImageMetadata?

    suspend fun probeRemoteAudio(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): ProbedMediaMetadata?

    suspend fun inspectLocalFile(file: File): ProbedMediaMetadata

    suspend fun inspectLocalImage(file: File): ProbedImageMetadata

    suspend fun inspectLocalAudio(file: File): ProbedMediaMetadata
}

open class DefaultMediaInspector(
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient(),
    maxConcurrentProbes: Int = 4
) : MediaInspector {

    private val probeSemaphore = Semaphore(maxConcurrentProbes.coerceIn(1, 8))

    override suspend fun probeRemoteMp4(
        url: String,
        headers: Map<String, String>,
        maxMoovFetchBytes: Long
    ): ProbedMediaMetadata? = probeSemaphore.withPermit {
        withContext(Dispatchers.IO) {
            runCatching {
                val initialRangeSize = 65_536L // 64 KB initial probe (low bandwidth)
                val initial = fetchRange(url, 0L, initialRangeSize - 1, headers) ?: return@withContext null
                val totalSize = initial.totalSize
                val supportsRange = initial.supportsRange
                val etag = initial.etag

                val atoms = Mp4HeaderParser.scanTopLevelAtoms(initial.bytes)
                val ftyp = atoms.firstOrNull { it.type == "ftyp" }
                val brand = if (ftyp != null && ftyp.offset + ftyp.headerSize + 4 <= initial.bytes.size) {
                    String(initial.bytes, (ftyp.offset + ftyp.headerSize).toInt(), 4, Charsets.ISO_8859_1)
                } else null

                // Case 1: Faststart `moov` near beginning of file
                val moov = atoms.firstOrNull { it.type == "moov" }
                if (moov != null) {
                    val moovEndInFile = moov.offset + moov.size
                    if (moovEndInFile <= initial.bytes.size) {
                        return@withContext Mp4HeaderParser.parseFromBuffer(
                            buffer = initial.bytes,
                            totalFileSizeBytes = totalSize,
                            supportsRangeResume = supportsRange,
                            resourceEtag = etag
                        )
                    }
                    if (supportsRange) {
                        val fetchLen = minOf(moov.size, maxMoovFetchBytes)
                        val partial = moov.size > maxMoovFetchBytes
                        val moovResp = fetchRange(url, moov.offset, moov.offset + fetchLen - 1, headers)
                        if (moovResp != null && moovResp.bytes.size >= moov.headerSize && isConsistentResource(initial, moovResp)) {
                            return@withContext Mp4HeaderParser.parseMoovBox(
                                moovBoxBytes = moovResp.bytes,
                                moovPayloadOffset = moov.headerSize,
                                moovEnd = moovResp.bytes.size,
                                containerBrand = brand,
                                totalFileSizeBytes = totalSize,
                                isPartialBuffer = partial,
                                supportsRangeResume = supportsRange,
                                resourceEtag = etag
                            )
                        }
                    }
                    return@withContext Mp4HeaderParser.parseFromBuffer(
                        buffer = initial.bytes,
                        totalFileSizeBytes = totalSize,
                        supportsRangeResume = supportsRange,
                        resourceEtag = etag
                    )
                }

                // Case 2: Tail `moov` after `mdat` (standard for Douyin `tos-cn-v-` 2K/4K/HEVC masters!)
                val mdat = atoms.firstOrNull { it.type == "mdat" }
                if (mdat != null && totalSize != null && supportsRange) {
                    val afterMdat = mdat.offset + mdat.size
                    if (afterMdat in 1L until totalSize) {
                        val remaining = totalSize - afterMdat
                        val fetchLen = minOf(remaining, maxMoovFetchBytes)
                        val tail = fetchRange(url, afterMdat, afterMdat + fetchLen - 1, headers)
                        if (tail != null && isConsistentResource(initial, tail)) {
                            val tailAtoms = Mp4HeaderParser.scanTopLevelAtoms(tail.bytes)
                            val tailMoov = tailAtoms.firstOrNull { it.type == "moov" }
                            if (tailMoov != null) {
                                val moovPartial = tailMoov.offset + tailMoov.size > tail.bytes.size
                                return@withContext Mp4HeaderParser.parseMoovBox(
                                    moovBoxBytes = tail.bytes,
                                    moovPayloadOffset = (tailMoov.offset + tailMoov.headerSize).toInt(),
                                    moovEnd = minOf(tail.bytes.size.toLong(), tailMoov.offset + tailMoov.size).toInt(),
                                    containerBrand = brand,
                                    totalFileSizeBytes = totalSize,
                                    isPartialBuffer = moovPartial,
                                    supportsRangeResume = supportsRange,
                                    resourceEtag = etag
                                )
                            }
                        }
                    }
                }

                // Fallback: return verified size & container only without guessing codecs/resolution
                totalSize?.let {
                    ProbedMediaMetadata(
                        container = brand?.lowercase(),
                        fileSizeBytes = it,
                        supportsRangeResume = supportsRange,
                        resourceEtag = etag,
                        isIntegrityValid = false,
                        integrityDetails = "Remote header probe returned file size only (moov outside bounded window)"
                    )
                }
            }.getOrNull()
        }
    }

    override suspend fun probeRemoteImage(
        url: String,
        headers: Map<String, String>
    ): ProbedImageMetadata? = probeSemaphore.withPermit {
        withContext(Dispatchers.IO) {
            runCatching {
                val resp = fetchRange(url, 0L, 65_535L, headers) ?: return@withContext null
                val parsed = ImageHeaderParser.parseImageBytes(resp.bytes, totalFileSizeBytes = resp.totalSize)
                if (parsed.isIntegrityValid) parsed else null
            }.getOrNull()
        }
    }

    override suspend fun probeRemoteAudio(
        url: String,
        headers: Map<String, String>
    ): ProbedMediaMetadata? = probeSemaphore.withPermit {
        withContext(Dispatchers.IO) {
            runCatching {
                val initial = fetchRange(url, 0L, 65_535L, headers) ?: return@withContext null
                // Parse ISO BMFF (M4A/MP4) directly from the already-fetched 64 KB buffer without
                // re-acquiring probeSemaphore or sending a duplicate initial HTTP Range request!
                if (initial.bytes.size >= 12 &&
                    initial.bytes[4] == 'f'.code.toByte() &&
                    initial.bytes[5] == 't'.code.toByte() &&
                    initial.bytes[6] == 'y'.code.toByte() &&
                    initial.bytes[7] == 'p'.code.toByte()
                ) {
                    val parsed = parseMp4FromInitialProbe(
                        url = url,
                        headers = headers,
                        initial = initial,
                        maxMoovFetchBytes = 512L * 1024L
                    )
                    if (parsed != null) {
                        return@withContext parsed.copy(container = "m4a")
                    }
                }
                ImageHeaderParser.inspectAudioHeaderBytes(initial.bytes, initial.contentType, initial.totalSize)
            }.getOrNull()
        }
    }

    private fun parseMp4FromInitialProbe(
        url: String,
        headers: Map<String, String>,
        initial: RangeResponse,
        maxMoovFetchBytes: Long
    ): ProbedMediaMetadata? {
        val totalSize = initial.totalSize
        val supportsRange = initial.supportsRange
        val etag = initial.etag
        val atoms = Mp4HeaderParser.scanTopLevelAtoms(initial.bytes)
        val ftyp = atoms.firstOrNull { it.type == "ftyp" }
        val brand = if (ftyp != null && ftyp.offset + ftyp.headerSize + 4 <= initial.bytes.size) {
            String(initial.bytes, (ftyp.offset + ftyp.headerSize).toInt(), 4, Charsets.ISO_8859_1)
        } else null

        val moov = atoms.firstOrNull { it.type == "moov" }
        if (moov != null) {
            val moovEndInFile = moov.offset + moov.size
            if (moovEndInFile <= initial.bytes.size) {
                return Mp4HeaderParser.parseFromBuffer(
                    buffer = initial.bytes,
                    totalFileSizeBytes = totalSize,
                    supportsRangeResume = supportsRange,
                    resourceEtag = etag
                )
            }
            if (supportsRange) {
                val fetchLen = minOf(moov.size, maxMoovFetchBytes)
                val partial = moov.size > maxMoovFetchBytes
                val moovResp = fetchRange(url, moov.offset, moov.offset + fetchLen - 1, headers)
                if (moovResp != null && moovResp.bytes.size >= moov.headerSize && isConsistentResource(initial, moovResp)) {
                    return Mp4HeaderParser.parseMoovBox(
                        moovBoxBytes = moovResp.bytes,
                        moovPayloadOffset = moov.headerSize,
                        moovEnd = moovResp.bytes.size,
                        containerBrand = brand,
                        totalFileSizeBytes = totalSize,
                        isPartialBuffer = partial,
                        supportsRangeResume = supportsRange,
                        resourceEtag = etag
                    )
                }
            }
        }
        val mdat = atoms.firstOrNull { it.type == "mdat" }
        if (mdat != null && totalSize != null && supportsRange) {
            val afterMdat = mdat.offset + mdat.size
            if (afterMdat in 1L until totalSize) {
                val fetchLen = minOf(totalSize - afterMdat, maxMoovFetchBytes)
                val tail = fetchRange(url, afterMdat, afterMdat + fetchLen - 1, headers)
                if (tail != null && isConsistentResource(initial, tail)) {
                    val tailAtoms = Mp4HeaderParser.scanTopLevelAtoms(tail.bytes)
                    val tailMoov = tailAtoms.firstOrNull { it.type == "moov" }
                    if (tailMoov != null) {
                        val moovPartial = tailMoov.offset + tailMoov.size > tail.bytes.size
                        return Mp4HeaderParser.parseMoovBox(
                            moovBoxBytes = tail.bytes,
                            moovPayloadOffset = (tailMoov.offset + tailMoov.headerSize).toInt(),
                            moovEnd = minOf(tail.bytes.size.toLong(), tailMoov.offset + tailMoov.size).toInt(),
                            containerBrand = brand,
                            totalFileSizeBytes = totalSize,
                            isPartialBuffer = moovPartial,
                            supportsRangeResume = supportsRange,
                            resourceEtag = etag
                        )
                    }
                }
            }
        }
        return null
    }

    override suspend fun inspectLocalFile(file: File): ProbedMediaMetadata = withContext(Dispatchers.IO) {
        Mp4HeaderParser.parseLocalFile(file)
    }

    override suspend fun inspectLocalImage(file: File): ProbedImageMetadata = withContext(Dispatchers.IO) {
        ImageHeaderParser.parseImageFile(file)
    }

    override suspend fun inspectLocalAudio(file: File): ProbedMediaMetadata = withContext(Dispatchers.IO) {
        ImageHeaderParser.inspectAudioFile(file)
    }

    private data class RangeResponse(
        val bytes: ByteArray,
        val totalSize: Long?,
        val supportsRange: Boolean,
        val etag: String?,
        val contentType: String?
    )

    private fun isConsistentResource(a: RangeResponse, b: RangeResponse): Boolean {
        if (a.totalSize != null && b.totalSize != null && a.totalSize != b.totalSize) return false
        if (!a.etag.isNullOrBlank() && !b.etag.isNullOrBlank() && a.etag != b.etag) return false
        return true
    }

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
        val t0 = System.nanoTime()
        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val latMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
                if (resp.code != 206 && resp.code != 200) {
                    if (resp.code == 429 || resp.code >= 500) {
                        YuaHttpClientFactory.defaultHostHealthTracker.recordFailure(url, resp.code)
                    }
                    return null
                }
                YuaHttpClientFactory.defaultHostHealthTracker.recordSuccess(url, latMs)
                val contentRange = resp.header("Content-Range")
                val parsedTotal = parseTotalSizeFromContentRange(contentRange)
                val supportsRange = resp.code == 206 && parsedTotal != null
                val totalSize = parsedTotal ?: resp.header("Content-Length")?.toLongOrNull()
                val etag = resp.header("ETag")
                val body = resp.body ?: return null
                val maxRead = (endInclusive - start + 1).coerceAtMost(2L * 1024 * 1024).toInt()
                val bytes = if (resp.code == 206) {
                    // Bounded read even on 206 so a misbehaving server can never force full-file buffering
                    readBounded(body.byteStream(), maxRead)
                } else {
                    readBounded(body.byteStream(), minOf(maxRead, 131_072))
                }
                RangeResponse(
                    bytes = bytes,
                    totalSize = totalSize,
                    supportsRange = supportsRange,
                    etag = etag,
                    contentType = resp.header("Content-Type")
                )
            }
        } catch (e: Exception) {
            YuaHttpClientFactory.defaultHostHealthTracker.recordFailure(url)
            throw e
        }
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 65_536))
        val buf = ByteArray(16_384)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = stream.read(buf, 0, minOf(buf.size, remaining))
            if (n <= 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    companion object {
        private val contentRangeRegex = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

        fun parseTotalSizeFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            return contentRangeRegex.find(header)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }
    }
}
