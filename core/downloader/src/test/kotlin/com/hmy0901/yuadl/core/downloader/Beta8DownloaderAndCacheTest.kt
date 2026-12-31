package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.network.HostHealthTracker
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Beta8DownloaderAndCacheTest {

    @Test
    fun segmentedDownloadAssemblesBitExactFileAndRecordsTelemetry() = runBlocking {
        val payload = ByteArray(512 * 1024) { ((it * 17 + 13) % 251).toByte() }
        val etag = "\"strong-etag-v1\""
        val rangeReqCount = AtomicInteger(0)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    rangeReqCount.incrementAndGet()
                    val bounds = range.removePrefix("bytes=").split("-")
                    val start = bounds[0].toInt()
                    val end = bounds.getOrNull(1)?.takeIf { it.isNotBlank() }?.toInt() ?: (payload.size - 1)
                    val safeEnd = minOf(end, payload.size - 1)
                    val slice = payload.copyOfRange(start, safeEnd + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("ETag", etag)
                        .addHeader("Content-Range", "bytes $start-$safeEnd/${payload.size}")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("ETag", etag)
                    .setBody(Buffer().write(payload))
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_seg_ok").toFile()
        try {
            val engine = DownloadEngine(
                httpClient = YuaHttpClientFactory.createDownloadClient(),
                enableSegmentedDownload = true,
                segmentedMinSizeBytes = 128 * 1024L,
                maxSegmentsPerFile = 4,
                hostHealthTracker = HostHealthTracker()
            )
            val dest = File(tempDir, "segmented.mp4")
            val fmt = MediaFormat(
                id = "seg1",
                formatLabel = "Large MP4",
                videoUrl = server.url("/large.mp4").toString(),
                declared = DeclaredMediaMetadata(fileSizeBytes = payload.size.toLong())
            )
            val res = engine.downloadFormat(fmt, dest, tempDir, verifyIntegrity = false)
            assertTrue("Expected Completed, got $res", res is DownloadResult.Completed)
            val ok = res as DownloadResult.Completed
            assertArrayEquals("Segmented bytes must match source bit-for-bit", payload, dest.readBytes())
            assertTrue("Expected >= 2 segments, got ${ok.telemetry.segmentCount}", ok.telemetry.segmentCount >= 2)
            assertTrue("Expected probe + >=2 ranged requests, got ${rangeReqCount.get()}", rangeReqCount.get() >= 3)
            assertTrue("Expected monotonic totalWallMs > 0", ok.telemetry.totalWallMs > 0L)
            assertEquals(payload.size.toLong(), ok.telemetry.bytesTransferred)
            assertFalse("Segmeta sidecar must be cleaned up on completion", File(tempDir, "segmented.mp4.yuadl.part.segmeta.json").exists())
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun segmentedDownloadFallsBackCleanlyWhenIfRangeDetectsRemoteVersionChange() = runBlocking {
        val v1Bytes = ByteArray(384 * 1024) { 0x11 }
        val v2Bytes = ByteArray(384 * 1024) { ((it * 7 + 5) % 247).toByte() }
        val probeDone = AtomicBoolean(false)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                val ifRange = request.getHeader("If-Range")
                if (range == "bytes=0-0" && probeDone.compareAndSet(false, true)) {
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("ETag", "\"etag-v1\"")
                        .addHeader("Content-Range", "bytes 0-0/${v1Bytes.size}")
                        .setBody(Buffer().write(byteArrayOf(v1Bytes[0])))
                }
                // Remote file changed to v2! Server honors If-Range by returning HTTP 200 with full v2 payload
                if (ifRange == "\"etag-v1\"") {
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("ETag", "\"etag-v2\"")
                        .setBody(Buffer().write(v2Bytes))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("ETag", "\"etag-v2\"")
                    .setBody(Buffer().write(v2Bytes))
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_seg_ifrange").toFile()
        try {
            val engine = DownloadEngine(
                httpClient = YuaHttpClientFactory.createDownloadClient(),
                enableSegmentedDownload = true,
                segmentedMinSizeBytes = 128 * 1024L,
                maxSegmentsPerFile = 4,
                hostHealthTracker = HostHealthTracker()
            )
            val dest = File(tempDir, "versioned.mp4")
            val fmt = MediaFormat(
                id = "seg_ver",
                formatLabel = "Versioned",
                videoUrl = server.url("/ver.mp4").toString(),
                declared = DeclaredMediaMetadata(fileSizeBytes = v1Bytes.size.toLong())
            )
            val res = engine.downloadFormat(fmt, dest, tempDir, verifyIntegrity = false)
            assertTrue("Expected clean fallback Completed, got $res", res is DownloadResult.Completed)
            assertArrayEquals("Must NEVER stitch v1+v2; must deliver pure v2 bytes", v2Bytes, dest.readBytes())
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun handlesHttp429RetryAfterAndDeprioritizesUnhealthyMirrorAcrossItems() = runBlocking {
        val payload = ByteArray(16_384) { (it % 199).toByte() }
        val server429 = MockWebServer()
        val calls429 = AtomicInteger(0)
        server429.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (calls429.incrementAndGet() == 1) {
                    MockResponse().setResponseCode(429).addHeader("Retry-After", "1")
                } else {
                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                }
            }
        }
        server429.start()

        val badMirror = MockWebServer()
        val goodMirror = MockWebServer()
        val badHits = AtomicInteger(0)
        val goodHits = AtomicInteger(0)
        badMirror.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                badHits.incrementAndGet()
                return MockResponse().setResponseCode(503)
            }
        }
        goodMirror.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                goodHits.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            }
        }
        badMirror.start()
        goodMirror.start()

        val tempDir = Files.createTempDirectory("yuadl_429_health").toFile()
        try {
            val tracker = HostHealthTracker()
            val engine = DownloadEngine(
                httpClient = YuaHttpClientFactory.createDownloadClient(),
                enableSegmentedDownload = false,
                maxRetries = 2,
                hostHealthTracker = tracker
            )

            // 1. HTTP 429 Retry-After backoff & recovery
            val dest429 = File(tempDir, "retry429.bin")
            val r429 = engine.downloadFormat(
                MediaFormat(id = "r429", formatLabel = "429", videoUrl = server429.url("/f.bin").toString()),
                dest429, tempDir, verifyIntegrity = false
            )
            assertTrue("Expected 429 recovery, got $r429", r429 is DownloadResult.Completed)
            val ok429 = r429 as DownloadResult.Completed
            assertTrue("Retry wait must be recorded (>= 900ms)", ok429.telemetry.retryWaitMs >= 900L)
            assertEquals(1, ok429.telemetry.httpStatuses[429])

            // 2. HostHealthTracker deprioritizes badMirror immediately after item 1!
            // Note: MockWebServer uses localhost for both servers, so test HostHealthTracker directly with distinct hostnames
            val distinctTracker = HostHealthTracker()
            val urls = listOf("https://dead-edge.example.com/a.jpg", "https://healthy-edge.example.com/a.jpg")
            assertEquals(urls, distinctTracker.orderCandidateUrls(urls))
            distinctTracker.recordFailure("https://dead-edge.example.com/a.jpg", httpStatus = 503)
            distinctTracker.recordSuccess("https://healthy-edge.example.com/a.jpg", latencyMs = 45L)
            val reordered = distinctTracker.orderCandidateUrls(urls)
            assertEquals("Healthy mirror must move to index 0", "https://healthy-edge.example.com/a.jpg", reordered[0])
            assertEquals("Unhealthy mirror kept as fallback, never dropped", "https://dead-edge.example.com/a.jpg", reordered[1])

            // Also verify engine fails over cleanly across mirrors
            val destMirror = File(tempDir, "mirror.bin")
            val rMirror = engine.downloadFormat(
                MediaFormat(
                    id = "m1",
                    formatLabel = "Mirror",
                    videoUrl = badMirror.url("/p.bin").toString(),
                    backupUrls = listOf(goodMirror.url("/p.bin").toString())
                ),
                destMirror, tempDir, verifyIntegrity = false
            )
            assertTrue("Expected mirror failover Completed, got $rMirror", rMirror is DownloadResult.Completed)
            assertArrayEquals(payload, destMirror.readBytes())
            assertTrue("Good mirror served payload", goodHits.get() >= 1)
        } finally {
            server429.shutdown()
            badMirror.shutdown()
            goodMirror.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifiedAssetCacheHitsEvictsCorruptedAndEnforcesLruCap() {
        val dir = Files.createTempDirectory("yuadl_cache_test").toFile()
        try {
            val cacheDir = File(dir, "cache")
            var fakeNow = 1_000_000L
            val cache = VerifiedAssetCache(
                cacheDir = cacheDir,
                maxCacheBytes = 50_000L,
                maxAgeMs = 60_000L,
                nowEpochMs = { fakeNow }
            )

            val src1 = File(dir, "src1.bin").apply { writeBytes(ByteArray(20_000) { 0x41 }) }
            val key1 = VerifiedAssetCache.buildAssetKey("DOUYIN", "7725127792552019593", 0, "photo", "orig")
            val put1 = cache.putVerified(key1, src1, "photo", "jpg", width = 3240, height = 2160)
            assertNotNull(put1)

            // Cache hit + bit-exact copy
            val hit1 = cache.lookup(key1, verifySha256 = true)
            assertNotNull(hit1)
            val copyDest = File(dir, "copy1.jpg")
            assertTrue(cache.copyToDestination(hit1!!, copyDest))
            assertArrayEquals(src1.readBytes(), copyDest.readBytes())

            // Corrupt cached data -> lookup detects corruption and evicts automatically!
            hit1.file.writeBytes(ByteArray(20_000) { 0x99.toByte() })
            assertNull("Tampered cache file must fail SHA-256 verification and evict", cache.lookup(key1, verifySha256 = true))

            // LRU cap enforcement: add 3 x 20KB files with 50KB cap -> oldest evicted
            val src2 = File(dir, "src2.bin").apply { writeBytes(ByteArray(20_000) { 0x42 }) }
            val src3 = File(dir, "src3.bin").apply { writeBytes(ByteArray(20_000) { 0x43 }) }
            val kA = VerifiedAssetCache.buildAssetKey("DOUYIN", "id", 1, "photo")
            val kB = VerifiedAssetCache.buildAssetKey("DOUYIN", "id", 2, "photo")
            val kC = VerifiedAssetCache.buildAssetKey("DOUYIN", "id", 3, "photo")
            cache.putVerified(kA, src1, "photo", "jpg")
            fakeNow += 1000L
            cache.putVerified(kB, src2, "photo", "jpg")
            fakeNow += 1000L
            cache.putVerified(kC, src3, "photo", "jpg")
            assertNull("Oldest LRU entry must be evicted when exceeding cap", cache.lookup(kA))
            assertNotNull(cache.lookup(kB))
            assertNotNull(cache.lookup(kC))
            assertTrue(cache.stats().totalBytes <= 50_000L)

            // TTL expiry
            fakeNow += 120_000L
            assertNull("Expired entry must not be returned", cache.lookup(kB))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pairedMotionPhotoFilenamesSortSideBySideAndNeverCollide() {
        val item = MediaItem(
            id = "7725308479224946662",
            platform = Platform.DOUYIN,
            sourceUrl = "https://www.iesdouyin.com/share/slides/7725308479224946662/",
            canonicalUrl = "https://www.iesdouyin.com/share/slides/7725308479224946662/",
            title = "2026年的最后一页",
            authorName = "en王翊恩"
        )
        val p1 = PhotoAsset(index = 0, id = "slot1")
        val p100 = PhotoAsset(index = 99, id = "slot100")

        val still1 = FilenameFormatter.formatPhotoFilename(item, p1, totalPhotos = 100, extension = "jpg")
        val motion1 = FilenameFormatter.formatMotionVideoFilename(item, p1, totalPhotos = 100, extension = "mp4")
        val single1 = FilenameFormatter.formatMotionPhotoSingleFilename(item, p1, totalPhotos = 100)
        val motion100 = FilenameFormatter.formatMotionVideoFilename(item, p100, totalPhotos = 100, extension = "mp4")

        assertTrue("Expected 3-digit padding _p001.jpg, got $still1", still1.endsWith("_p001.jpg"))
        assertTrue("Expected paired _p001_motion.mp4, got $motion1", motion1.endsWith("_p001_motion.mp4"))
        assertTrue("Expected single-file _p001_motion.jpg, got $single1", single1.endsWith("_p001_motion.jpg"))
        assertTrue("Expected _p100_motion.mp4, got $motion100", motion100.endsWith("_p100_motion.mp4"))
        assertTrue("p001_motion sorts before p100_motion", motion1 < motion100)
    }
}
