package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.media.MediaInspector
import com.hmy0901.yuadl.core.media.ProbedImageMetadata
import com.hmy0901.yuadl.core.model.AudioCodec
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.ProbedMediaMetadata
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.VideoCodec
import com.hmy0901.yuadl.core.network.HostHealthTracker
import com.hmy0901.yuadl.core.network.InterleavedDualStackDns
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Beta.9 P0-B & P1 offline verification suite (deterministic MockWebServer + fake monotonic clock):
 * 1. Mid-transfer disconnect -> version-safe If-Range + 206 single-stream resume with exact SHA-256 parity
 * 2. Resource ETag change mid-sleep -> If-Range mismatch -> 200 OK clean restart (ZERO corrupt stitching!)
 * 3. HTTP status & exception recoverability classification (403/410 expired URL vs 429/503/IO vs 404/integrity)
 * 4. P1 RFC 8305 InterleavedDualStackDns + per-IP failure cooldown & healthy-IP promotion (IPv6 NEVER dropped!)
 */
class Beta9BackgroundRecoveryTest {

    private class PassThroughInspector : MediaInspector {
        override suspend fun probeRemoteMp4(url: String, headers: Map<String, String>, maxMoovFetchBytes: Long) = ProbedMediaMetadata()
        override suspend fun probeRemoteAudio(url: String, headers: Map<String, String>) = ProbedMediaMetadata()
        override suspend fun probeRemoteImage(url: String, headers: Map<String, String>) = ProbedImageMetadata()
        override suspend fun inspectLocalImage(file: File) = ProbedImageMetadata(width = 100, height = 100, format = "jpeg", isIntegrityValid = true)
        override suspend fun inspectLocalAudio(file: File) = ProbedMediaMetadata(audioCodec = AudioCodec.AAC, isIntegrityValid = true)
        override suspend fun inspectLocalFile(file: File) = ProbedMediaMetadata(
            width = 1080,
            height = 1920,
            videoCodec = VideoCodec.H264,
            audioCodec = AudioCodec.AAC,
            isIntegrityValid = file.exists() && file.length() > 0L
        )
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    @Test
    fun singleStreamMidTransferDisconnectResumesWithIfRangeAndExactSha256() = runBlocking {
        val payload = ByteArray(256 * 1024) { i -> ((i * 31 + 17) and 0xFF).toByte() }
        val etag = "\"beta9-etag-v1\""
        val splitPoint = 96 * 1024
        val reqCount = AtomicInteger(0)
        var observedRangeHeader: String? = null
        var observedIfRangeHeader: String? = null

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = reqCount.incrementAndGet()
                val range = request.getHeader("Range")
                if (n == 1 && range == null) {
                    // Simulate screen-off socket drop after sending first 96 KiB
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("ETag", etag)
                        .setHeader("Accept-Ranges", "bytes")
                        .setHeader("Content-Length", payload.size)
                        .setBody(Buffer().write(payload, 0, splitPoint))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                observedRangeHeader = range
                observedIfRangeHeader = request.getHeader("If-Range")
                val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("ETag", etag)
                    .setHeader("Accept-Ranges", "bytes")
                    .setHeader("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    .setHeader("Content-Length", payload.size - start)
                    .setBody(Buffer().write(payload, start, payload.size - start))
            }
        }
        server.start()
        val tmpDir = Files.createTempDirectory("yuadl_b9_resume").toFile()
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            val engine = DownloadEngine(
                httpClient = client,
                mediaInspector = PassThroughInspector(),
                enableSegmentedDownload = false // Force single-stream path to test If-Range + .partmeta.json
            )
            val dest = File(tmpDir, "video.mp4")
            val fmt = MediaFormat(
                id = "f1",
                formatLabel = "1080p",
                videoUrl = server.url("/clip.mp4").toString(),
                deliveryType = StreamDeliveryType.PROGRESSIVE_MP4
            )
            val res = engine.downloadFormat(fmt, dest, tmpDir, verifyIntegrity = true)
            assertTrue("Expected Completed after automatic If-Range resume, got $res", res is DownloadResult.Completed)
            assertEquals("Must send If-Range matching prior ETag", etag, observedIfRangeHeader)
            assertTrue("Must send Range resuming from partial bytes ($observedRangeHeader)", observedRangeHeader?.startsWith("bytes=") == true)
            assertArrayEquals("Resumed file SHA-256 must match source 100%", sha256(payload), sha256(dest.readBytes()))
        } finally {
            server.shutdown()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun singleStreamValidatorChangeMidSleepRestartsCleanlyWithoutCorruptStitching() = runBlocking {
        val payloadOld = ByteArray(128 * 1024) { 0x41.toByte() }
        val payloadNew = ByteArray(128 * 1024) { i -> ((i * 13 + 7) and 0xFF).toByte() }
        val etagOld = "\"etag-old-before-sleep\""
        val etagNew = "\"etag-new-after-sleep\""
        val attempt = AtomicInteger(0)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = attempt.incrementAndGet()
                if (n == 1) {
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("ETag", etagOld)
                        .setHeader("Content-Length", payloadOld.size)
                        .setBody(Buffer().write(payloadOld, 0, 40 * 1024))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                // Server notices If-Range != etagNew -> per RFC 9110 responds 200 OK with full new entity!
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("ETag", etagNew)
                    .setHeader("Content-Length", payloadNew.size)
                    .setBody(Buffer().write(payloadNew))
            }
        }
        server.start()
        val tmpDir = Files.createTempDirectory("yuadl_b9_etag").toFile()
        try {
            val client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
            val engine = DownloadEngine(client, PassThroughInspector(), enableSegmentedDownload = false)
            val dest = File(tmpDir, "rotated.mp4")
            val fmt = MediaFormat(
                id = "f2",
                formatLabel = "1080p",
                videoUrl = server.url("/rotated.mp4").toString(),
                deliveryType = StreamDeliveryType.PROGRESSIVE_MP4
            )
            val res = engine.downloadFormat(fmt, dest, tmpDir, verifyIntegrity = true)
            assertTrue("Expected Completed with clean restart on ETag change, got $res", res is DownloadResult.Completed)
            assertArrayEquals(
                "Output MUST equal payloadNew 100% with ZERO stitched bytes from payloadOld!",
                sha256(payloadNew),
                sha256(dest.readBytes())
            )
        } finally {
            server.shutdown()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun httpStatusAndExceptionClassificationAccuratelySeparatesExpiredTransientAndTerminalErrors() {
        assertTrue(DownloadEngine.isExpiredMediaUrlHttpStatus(403))
        assertTrue(DownloadEngine.isExpiredMediaUrlHttpStatus(410))
        assertFalse(DownloadEngine.isExpiredMediaUrlHttpStatus(404))
        assertFalse(DownloadEngine.isExpiredMediaUrlHttpStatus(503))

        assertTrue(DownloadEngine.classifyRecoverability(null, SocketTimeoutException("timeout"), "SocketTimeoutException"))
        assertTrue(DownloadEngine.classifyRecoverability(429, IOException("HTTP 429"), "HTTP_429"))
        assertTrue(DownloadEngine.classifyRecoverability(503, IOException("HTTP 503"), "HTTP_503"))
        assertTrue(DownloadEngine.classifyRecoverability(408, IOException("HTTP 408"), "HTTP_408"))
        assertTrue(DownloadEngine.classifyRecoverability(null, IOException("reset"), "TRUNCATED_STREAM"))
        assertFalse(DownloadEngine.classifyRecoverability(404, IOException("HTTP 404"), "HTTP_404"))
        assertFalse(DownloadEngine.classifyRecoverability(null, null, "INTEGRITY_FAILED"))
        assertFalse(DownloadEngine.classifyRecoverability(null, null, "INSUFFICIENT_STORAGE"))
    }

    @Test
    fun interleavedDualStackDnsPreservesIpv6InterleavesAndCoolsFailedAddressTemporarily() {
        var fakeNowNs = TimeUnit.SECONDS.toNanos(1_000L)
        val tracker = HostHealthTracker(clockNanos = { fakeNowNs })
        val v6a = InetAddress.getByName("2409:8c00:1::1")
        val v6b = InetAddress.getByName("2409:8c00:1::2")
        val v4a = InetAddress.getByName("111.13.100.1")
        val v4b = InetAddress.getByName("111.13.100.2")
        val fakeOsDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(v6a, v6b, v4a, v4b)
        }
        val dns = InterleavedDualStackDns(delegate = fakeOsDns, tracker = tracker)

        // 1. Cold lookup interleaves RFC 8305 (IPv6 first, alternating with IPv4, zero addresses dropped!)
        val cold = dns.lookup("p3-sign.douyinpic.com")
        assertEquals(listOf(v6a, v4a, v6b, v4b), cold)

        // 2. Dead IPv6 edge fails connect -> cooled to tail for 120s, healthy IPv6 #2 still tried first!
        tracker.recordAddressFailure("p3-sign.douyinpic.com", v6a.hostAddress!!)
        val afterFail = dns.lookup("p3-sign.douyinpic.com")
        assertEquals(listOf(v6b, v4a, v4b, v6a), afterFail)
        assertTrue("IPv6 addresses must NEVER be removed", afterFail.containsAll(listOf(v6a, v6b)))

        // 3. Successful connect on v4a promotes it first for 3-minute session TTL while retaining all v6/v4 fallbacks
        tracker.recordAddressSuccess("p3-sign.douyinpic.com", v4a.hostAddress!!)
        val afterSuccess = dns.lookup("p3-sign.douyinpic.com")
        assertEquals(v4a, afterSuccess.first())
        assertEquals(4, afterSuccess.size)

        // 4. Advance clock past 3 minutes -> both cooldown & promotion expire cleanly, restoring RFC 8305 order
        fakeNowNs += TimeUnit.MINUTES.toNanos(4)
        val afterExpiry = dns.lookup("p3-sign.douyinpic.com")
        assertEquals(listOf(v6a, v4a, v6b, v4b), afterExpiry)
    }
}
