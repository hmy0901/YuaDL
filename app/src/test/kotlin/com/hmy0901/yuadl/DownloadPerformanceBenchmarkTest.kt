package com.hmy0901.yuadl

import com.hmy0901.yuadl.core.downloader.DownloadEngine
import com.hmy0901.yuadl.core.downloader.DownloadResult
import com.hmy0901.yuadl.core.downloader.ImageDownloadResult
import com.hmy0901.yuadl.core.media.DefaultMediaInspector
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import com.hmy0901.yuadl.extractor.douyin.DouyinExtractor
import com.hmy0901.yuadl.extractor.weibo.WeiboExtractor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DownloadPerformanceBenchmarkTest {

    private class MetricsListener : EventListener() {
        val requests = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val dnsNs = AtomicLong(0)
        val connectNs = AtomicLong(0)
        val tlsNs = AtomicLong(0)
        val ttfbNs = AtomicLong(0)
        val bodyNs = AtomicLong(0)
        val h2Count = AtomicInteger(0)
        val h1Count = AtomicInteger(0)
        val statusCounts = ConcurrentHashMap<Int, AtomicInteger>()
        private val marks = ConcurrentHashMap<Call, ConcurrentHashMap<String, Long>>()

        private fun m(call: Call) = marks.computeIfAbsent(call) { ConcurrentHashMap() }

        override fun callStart(call: Call) {
            requests.incrementAndGet()
            m(call)["callStart"] = System.nanoTime()
        }
        override fun dnsStart(call: Call, domainName: String) { m(call)["dns"] = System.nanoTime() }
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            m(call)["dns"]?.let { dnsNs.addAndGet(System.nanoTime() - it) }
        }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            m(call)["conn"] = System.nanoTime()
        }
        override fun secureConnectStart(call: Call) { m(call)["tls"] = System.nanoTime() }
        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            m(call)["tls"]?.let { tlsNs.addAndGet(System.nanoTime() - it) }
        }
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            m(call)["conn"]?.let { connectNs.addAndGet(System.nanoTime() - it) }
            if (protocol == Protocol.HTTP_2) h2Count.incrementAndGet() else h1Count.incrementAndGet()
        }
        override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
            m(call)["reqEnd"] = System.nanoTime()
        }
        override fun responseHeadersStart(call: Call) {
            val t0 = m(call)["reqEnd"] ?: m(call)["callStart"] ?: return
            ttfbNs.addAndGet(System.nanoTime() - t0)
        }
        override fun responseHeadersEnd(call: Call, response: Response) {
            statusCounts.computeIfAbsent(response.code) { AtomicInteger(0) }.incrementAndGet()
        }
        override fun responseBodyStart(call: Call) { m(call)["body"] = System.nanoTime() }
        override fun responseBodyEnd(call: Call, byteCount: Long) {
            m(call)["body"]?.let { bodyNs.addAndGet(System.nanoTime() - it) }
        }
        override fun callFailed(call: Call, ioe: IOException) {
            failures.incrementAndGet()
            marks.remove(call)
        }
        override fun callEnd(call: Call) { marks.remove(call) }

        fun summary(): String =
            "reqs=${requests.get()} fail=${failures.get()} h2=${h2Count.get()} h1=${h1Count.get()} " +
                "statuses=${statusCounts.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value.get()}" }} " +
                "sumDnsMs=${dnsNs.get() / 1_000_000} sumConnMs=${connectNs.get() / 1_000_000} " +
                "sumTlsMs=${tlsNs.get() / 1_000_000} sumTtfbMs=${ttfbNs.get() / 1_000_000} sumBodyMs=${bodyNs.get() / 1_000_000}"

        fun reset() {
            requests.set(0); failures.set(0); dnsNs.set(0); connectNs.set(0); tlsNs.set(0); ttfbNs.set(0); bodyNs.set(0)
            h2Count.set(0); h1Count.set(0); statusCounts.clear(); marks.clear()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(65536)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun benchmarkBeta7Baseline58PhotosAndLargeSingleFile() = runBlocking {
        assumeTrue("Set -Dyuadl.perfBench=true to run performance benchmark", System.getProperty("yuadl.perfBench") == "true")

        val listener = MetricsListener()
        val baseClient = YuaHttpClientFactory.createDefaultClient().newBuilder()
            .eventListenerFactory { listener }
            .build()
        val noRedir = YuaHttpClientFactory.createNoRedirectClient(baseClient)
        val dlClient = YuaHttpClientFactory.createDownloadClient(baseClient)
        val inspector = DefaultMediaInspector(baseClient)
        val douyin = DouyinExtractor(httpClient = baseClient, noRedirectClient = noRedir, mediaInspector = inspector)
        val weibo = WeiboExtractor(httpClient = baseClient, noRedirectClient = noRedir, mediaInspector = inspector)

        println("=== BETA.7 BASELINE BENCHMARK: 58-PHOTO GALLERY 7725127792552019593 ===")
        val extractTimes = mutableListOf<Long>()
        var extractedItem: com.hmy0901.yuadl.core.model.MediaItem? = null
        for (run in 1..3) {
            listener.reset()
            val t0 = System.nanoTime()
            val res = douyin.extract("https://v.douyin.com/VydVa8AHacg/")
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Extract failed: $res", res is ExtractionResult.Success)
            extractedItem = (res as ExtractionResult.Success).items.single()
            assertEquals(58, extractedItem.photos.size)
            extractTimes += elapsedMs
            println("[BASELINE EXTRACT run=$run] wallMs=$elapsedMs ${listener.summary()}")
        }
        val item = extractedItem!!

        // 1. Beta.7 Slideshow sequential pattern (conc=1, cold cache x 3 runs)
        val seqTimes = mutableListOf<Long>()
        var totalGalleryBytes = 0L
        val baselineHashes = linkedMapOf<Int, String>()
        for (run in 1..3) {
            val dir = Files.createTempDirectory("b7_seq_$run").toFile()
            val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, maxConcurrentDownloads = 1)
            listener.reset()
            val t0 = System.nanoTime()
            var bytes = 0L
            try {
                for (p in item.photos) {
                    val v = p.bestVariant!!
                    val dest = File(dir, "p_${p.index}.jpg")
                    val res = engine.downloadImageAsset(listOf(v.url) + v.backupUrls, v.httpHeaders, dest, dir, verifyIntegrity = true)
                    assertTrue("Photo ${p.index} failed: $res", res is ImageDownloadResult.Completed)
                    val ok = res as ImageDownloadResult.Completed
                    bytes += ok.fileSizeBytes
                    if (run == 1) baselineHashes[p.index] = sha256(ok.outputFile)
                }
                item.audioTrack?.let { a ->
                    val dest = File(dir, "bgm.m4a")
                    val res = engine.downloadAudioAsset(listOf(a.url) + a.backupUrls, a.httpHeaders, dest, dir, verifyIntegrity = true)
                    assertTrue("Audio failed: $res", res is DownloadResult.Completed)
                    bytes += (res as DownloadResult.Completed).fileSizeBytes
                }
            } finally {
                dir.deleteRecursively()
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            seqTimes += elapsedMs
            totalGalleryBytes = bytes
            val mbps = (bytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
            println("[BASELINE 58p SEQUENTIAL (Slideshow pattern) run=$run] wallMs=$elapsedMs bytes=$bytes throughput=${"%.2f".format(mbps)} MiB/s ${listener.summary()}")
        }

        // 2. Beta.7 Batch pattern (conc=3, cold cache x 3 runs)
        val conc3Times = mutableListOf<Long>()
        for (run in 1..3) {
            val dir = Files.createTempDirectory("b7_c3_$run").toFile()
            val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, maxConcurrentDownloads = 3)
            listener.reset()
            val t0 = System.nanoTime()
            var bytes = 0L
            try {
                val results = coroutineScope {
                    item.photos.map { p ->
                        async {
                            val v = p.bestVariant!!
                            val dest = File(dir, "p_${p.index}.jpg")
                            p.index to engine.downloadImageAsset(listOf(v.url) + v.backupUrls, v.httpHeaders, dest, dir, verifyIntegrity = true)
                        }
                    }.awaitAll()
                }
                for ((idx, res) in results) {
                    assertTrue("Photo $idx failed: $res", res is ImageDownloadResult.Completed)
                    val ok = res as ImageDownloadResult.Completed
                    bytes += ok.fileSizeBytes
                    assertEquals("SHA mismatch on photo $idx", baselineHashes[idx], sha256(ok.outputFile))
                }
            } finally {
                dir.deleteRecursively()
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            conc3Times += elapsedMs
            val mbps = (bytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
            println("[BASELINE 58p CONC=3 (Batch pattern) run=$run] wallMs=$elapsedMs bytes=$bytes throughput=${"%.2f".format(mbps)} MiB/s ${listener.summary()}")
        }

        // 3. Large single file baseline: Douyin 16.5MB HEVC (6961737553342991651) single-stream x 3 runs
        val vidRes = douyin.extract("https://www.douyin.com/video/6961737553342991651")
        assertTrue("Video extract failed: $vidRes", vidRes is ExtractionResult.Success)
        val vidItem = (vidRes as ExtractionResult.Success).items.single()
        val bestFmt = MediaFormatSelector().selectBest(vidItem.formats)!!
        val singleFileTimes = mutableListOf<Long>()
        var singleFileSha = ""
        var singleFileBytes = 0L
        for (run in 1..3) {
            val dir = Files.createTempDirectory("b7_vid_$run").toFile()
            val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, maxConcurrentDownloads = 3)
            listener.reset()
            val t0 = System.nanoTime()
            try {
                val dest = File(dir, "video.mp4")
                val res = engine.downloadFormat(bestFmt, dest, dir, verifyIntegrity = true)
                assertTrue("Video dl failed: $res", res is DownloadResult.Completed)
                val ok = res as DownloadResult.Completed
                singleFileBytes = ok.fileSizeBytes
                val h = sha256(ok.outputFile)
                if (run == 1) singleFileSha = h else assertEquals(singleFileSha, h)
            } finally {
                dir.deleteRecursively()
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            singleFileTimes += elapsedMs
            val mbps = (singleFileBytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
            println("[BASELINE SINGLE-FILE 16.5MB run=$run] wallMs=$elapsedMs bytes=$singleFileBytes sha=${singleFileSha.take(16)} throughput=${"%.2f".format(mbps)} MiB/s ${listener.summary()}")
        }

        println("=== BETA.7 BASELINE SUMMARY ===")
        println("Extract median=${extractTimes.sorted()[1]}ms range=${extractTimes.min()}..${extractTimes.max()}ms")
        println("58p+BGM Sequential (Slideshow) median=${seqTimes.sorted()[1]}ms range=${seqTimes.min()}..${seqTimes.max()}ms bytes=$totalGalleryBytes")
        println("58p Batch (conc=3) median=${conc3Times.sorted()[1]}ms range=${conc3Times.min()}..${conc3Times.max()}ms")
        println("Single-file 16.5MB median=${singleFileTimes.sorted()[1]}ms range=${singleFileTimes.min()}..${singleFileTimes.max()}ms bytes=$singleFileBytes sha=${singleFileSha.take(16)}")
    }

    @Test
    fun benchmarkBeta8OptimizedColdWarmSegmentedAndLivePhotos() = runBlocking {
        assumeTrue("Set -Dyuadl.perfBench=true to run performance benchmark", System.getProperty("yuadl.perfBench") == "true")

        YuaHttpClientFactory.defaultHostHealthTracker.reset()
        val listener = MetricsListener()
        val baseClient = YuaHttpClientFactory.createDefaultClient().newBuilder()
            .eventListenerFactory { listener }
            .build()
        val noRedir = YuaHttpClientFactory.createNoRedirectClient(baseClient)
        val dlClient = YuaHttpClientFactory.createDownloadClient(baseClient)
        val inspector = DefaultMediaInspector(baseClient)
        val douyin = DouyinExtractor(httpClient = baseClient, noRedirectClient = noRedir, mediaInspector = inspector)

        println("=== BETA.8 OPTIMIZED BENCHMARK: 58-PHOTO GALLERY 7725127792552019593 ===")
        val extractTimes = mutableListOf<Long>()
        var extractedItem: com.hmy0901.yuadl.core.model.MediaItem? = null
        for (run in 1..3) {
            listener.reset()
            val t0 = System.nanoTime()
            val res = douyin.extract("https://v.douyin.com/VydVa8AHacg/")
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Extract failed: $res", res is ExtractionResult.Success)
            extractedItem = (res as ExtractionResult.Success).items.single()
            assertEquals(58, extractedItem.photos.size)
            extractTimes += elapsedMs
            println("[BETA.8 EXTRACT run=$run] wallMs=$elapsedMs ${listener.summary()}")
        }
        val item = extractedItem!!

        // 1. Beta.8 58p+BGM COLD Cache (bounded conc=4, shared pool + host-health failover, x 3 runs)
        val coldTimes = mutableListOf<Long>()
        val warmTimes = mutableListOf<Long>()
        val verifiedHashes = linkedMapOf<Int, String>()
        var totalGalleryBytes = 0L

        val cacheRoot = Files.createTempDirectory("b8_shared_cache").toFile()
        try {
            val sharedCache = com.hmy0901.yuadl.core.downloader.VerifiedAssetCache(cacheRoot)
            for (run in 1..3) {
                sharedCache.clearAll()
                val dir = Files.createTempDirectory("b8_cold_$run").toFile()
                val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, maxConcurrentDownloads = 4)
                listener.reset()
                val t0 = System.nanoTime()
                var bytes = 0L
                try {
                    val photoResults = coroutineScope {
                        item.photos.map { p ->
                            async {
                                val v = p.bestVariant!!
                                val dest = File(dir, "p_${p.index}.jpg")
                                val res = engine.downloadImageAsset(listOf(v.url) + v.backupUrls, v.httpHeaders, dest, dir, verifyIntegrity = true)
                                assertTrue("Photo ${p.index} failed: $res", res is ImageDownloadResult.Completed)
                                val ok = res as ImageDownloadResult.Completed
                                val key = com.hmy0901.yuadl.core.downloader.VerifiedAssetCache.buildAssetKey("DOUYIN", item.id, p.index, "photo", v.id)
                                sharedCache.putVerified(key, ok.outputFile, "photo", "jpg", width = ok.verifiedImage.width, height = ok.verifiedImage.height)
                                p.index to (ok.fileSizeBytes to sha256(ok.outputFile))
                            }
                        }.awaitAll()
                    }
                    for ((idx, pair) in photoResults) {
                        bytes += pair.first
                        if (run == 1) verifiedHashes[idx] = pair.second else assertEquals("SHA mismatch photo $idx", verifiedHashes[idx], pair.second)
                    }
                    item.audioTrack?.let { a ->
                        val dest = File(dir, "bgm.m4a")
                        val res = engine.downloadAudioAsset(listOf(a.url) + a.backupUrls, a.httpHeaders, dest, dir, verifyIntegrity = true)
                        assertTrue("Audio failed: $res", res is DownloadResult.Completed)
                        val ok = res as DownloadResult.Completed
                        bytes += ok.fileSizeBytes
                        val aKey = com.hmy0901.yuadl.core.downloader.VerifiedAssetCache.buildAssetKey("DOUYIN", item.id, 0, "audio", "bgm")
                        sharedCache.putVerified(aKey, ok.outputFile, "audio", "m4a")
                    }
                } finally {
                    dir.deleteRecursively()
                }
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                coldTimes += elapsedMs
                totalGalleryBytes = bytes
                val mbps = (bytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
                println("[BETA.8 58p+BGM COLD CONC=4 run=$run] wallMs=$elapsedMs bytes=$bytes throughput=${"%.2f".format(mbps)} MiB/s ${listener.summary()}")
            }

            // 2. Beta.8 58p+BGM WARM Shared Cache (slideshow/retry reuse, 0 network requests x 3 runs)
            for (run in 1..3) {
                val dir = Files.createTempDirectory("b8_warm_$run").toFile()
                listener.reset()
                val t0 = System.nanoTime()
                var bytes = 0L
                var hits = 0
                try {
                    for (p in item.photos) {
                        val v = p.bestVariant!!
                        val key = com.hmy0901.yuadl.core.downloader.VerifiedAssetCache.buildAssetKey("DOUYIN", item.id, p.index, "photo", v.id)
                        val hit = sharedCache.lookup(key, verifySha256 = false)
                        assertTrue("Expected cache hit for photo ${p.index}", hit != null)
                        val dest = File(dir, "p_${p.index}.jpg")
                        assertTrue(sharedCache.copyToDestination(hit!!, dest))
                        bytes += dest.length()
                        assertEquals("Warm cache SHA mismatch photo ${p.index}", verifiedHashes[p.index], sha256(dest))
                        hits++
                    }
                    item.audioTrack?.let {
                        val aKey = com.hmy0901.yuadl.core.downloader.VerifiedAssetCache.buildAssetKey("DOUYIN", item.id, 0, "audio", "bgm")
                        val hit = sharedCache.lookup(aKey, verifySha256 = false)
                        assertTrue("Expected cache hit for BGM", hit != null)
                        val dest = File(dir, "bgm.m4a")
                        assertTrue(sharedCache.copyToDestination(hit!!, dest))
                        bytes += dest.length()
                        hits++
                    }
                } finally {
                    dir.deleteRecursively()
                }
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                warmTimes += elapsedMs
                println("[BETA.8 58p+BGM WARM CACHE run=$run] wallMs=$elapsedMs bytes=$bytes cacheHits=$hits ${listener.summary()}")
            }
        } finally {
            cacheRoot.deleteRecursively()
        }

        // 3. Large Single-File 16.5 MiB Douyin HEVC: Single-Stream vs Segmented (2-4) + exact SHA-256 parity
        val vidRes = douyin.extract("https://www.douyin.com/video/6961737553342991651")
        assertTrue("Video extract failed: $vidRes", vidRes is ExtractionResult.Success)
        val vidItem = (vidRes as ExtractionResult.Success).items.single()
        val bestFmt = MediaFormatSelector().selectBest(vidItem.formats)!!
        val singleTimes = mutableListOf<Long>()
        val segTimes = mutableListOf<Long>()
        var refSha = ""
        var refBytes = 0L
        var actualSegUsed = 1

        for (run in 1..3) {
            val dir = Files.createTempDirectory("b8_vid_single_$run").toFile()
            val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, enableSegmentedDownload = false)
            listener.reset()
            val t0 = System.nanoTime()
            try {
                val res = engine.downloadFormat(bestFmt, File(dir, "v.mp4"), dir, verifyIntegrity = true)
                assertTrue("Single-stream video failed: $res", res is DownloadResult.Completed)
                val ok = res as DownloadResult.Completed
                refBytes = ok.fileSizeBytes
                val h = sha256(ok.outputFile)
                if (refSha.isEmpty()) refSha = h else assertEquals(refSha, h)
            } finally {
                dir.deleteRecursively()
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            singleTimes += elapsedMs
            val mbps = (refBytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
            println("[BETA.8 SINGLE-FILE 16.5MB (1-stream) run=$run] wallMs=$elapsedMs bytes=$refBytes sha=${refSha.take(16)} throughput=${"%.2f".format(mbps)} MiB/s ${listener.summary()}")
        }

        for (run in 1..3) {
            val dir = Files.createTempDirectory("b8_vid_seg_$run").toFile()
            val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, enableSegmentedDownload = true, maxSegmentsPerFile = 4)
            listener.reset()
            val t0 = System.nanoTime()
            try {
                val res = engine.downloadFormat(bestFmt, File(dir, "v_seg.mp4"), dir, verifyIntegrity = true)
                assertTrue("Segmented video failed: $res", res is DownloadResult.Completed)
                val ok = res as DownloadResult.Completed
                actualSegUsed = ok.telemetry.segmentCount
                assertEquals("Segmented file size must match single-stream", refBytes, ok.fileSizeBytes)
                assertEquals("Segmented SHA-256 MUST equal single-stream bit-for-bit!", refSha, sha256(ok.outputFile))
            } finally {
                dir.deleteRecursively()
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            segTimes += elapsedMs
            val mbps = (refBytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
            println("[BETA.8 SINGLE-FILE 16.5MB (segmented=$actualSegUsed) run=$run] wallMs=$elapsedMs bytes=$refBytes sha=${refSha.take(16)} throughput=${"%.2f".format(mbps)} MiB/s ${listener.summary()}")
        }

        // 4. P0-A Live Photo Gallery 7725308479224946662: Extract + Paired Download + Lossless Motion Photo Packaging Check
        println("=== BETA.8 P0-A LIVE PHOTO BENCHMARK: 7725308479224946662 ===")
        listener.reset()
        val liveT0 = System.nanoTime()
        val liveRes = douyin.extract("https://www.iesdouyin.com/share/slides/7725308479224946662/")
        val liveExtractMs = (System.nanoTime() - liveT0) / 1_000_000L
        assertTrue("Live photo extract failed: $liveRes", liveRes is ExtractionResult.Success)
        val liveItem = (liveRes as ExtractionResult.Success).items.single()
        println("[BETA.8 LIVE PHOTO EXTRACT] wallMs=$liveExtractMs total=${liveItem.photos.size} live=${liveItem.motionPhotoCount} ${listener.summary()}")

        val liveDir = Files.createTempDirectory("b8_live_dl").toFile()
        try {
            val engine = DownloadEngine(httpClient = dlClient, mediaInspector = inspector, maxConcurrentDownloads = 4)
            val sampleSlots = listOf(0, 1, 29, 99).mapNotNull { idx -> liveItem.photos.getOrNull(idx) }
            listener.reset()
            val dlT0 = System.nanoTime()
            for (slot in sampleSlots) {
                val stillV = slot.bestVariant!!
                val motionV = slot.bestMotionVariant!!
                val stillF = File(liveDir, "slot_${slot.index + 1}.jpg")
                val motionF = File(liveDir, "slot_${slot.index + 1}_motion.mp4")
                val sRes = engine.downloadImageAsset(listOf(stillV.url) + stillV.backupUrls, stillV.httpHeaders, stillF, liveDir, verifyIntegrity = true)
                assertTrue("Still #${slot.index + 1} failed: $sRes", sRes is ImageDownloadResult.Completed)
                val mRes = engine.downloadMotionVideoAsset(listOf(motionV.url) + motionV.backupUrls, motionV.httpHeaders, motionF, liveDir, verifyIntegrity = true)
                assertTrue("Motion #${slot.index + 1} failed: $mRes", mRes is DownloadResult.Completed)
                val mOk = mRes as DownloadResult.Completed
                val mSha = sha256(motionF)

                // Verify lossless Motion Photo 1.0 single-file round-trip on slot #1 if JPEG
                var packInfo = "skipped(non-jpeg)"
                if ((sRes as ImageDownloadResult.Completed).verifiedImage.format == "jpeg") {
                    val packedF = File(liveDir, "slot_${slot.index + 1}_packed.jpg")
                    val pkg = com.hmy0901.yuadl.core.media.MotionPhotoPackager.packageLosslessJpegMotionPhoto(stillF, motionF, packedF)
                    assertTrue("Expected MotionPhotoPackageResult.Success, got $pkg", pkg is com.hmy0901.yuadl.core.media.MotionPhotoPackageResult.Success)
                    val extF = File(liveDir, "slot_${slot.index + 1}_extracted.mp4")
                    assertTrue(com.hmy0901.yuadl.core.media.MotionPhotoPackager.extractEmbeddedMp4(packedF, extF))
                    assertEquals("Extracted Motion Photo MP4 SHA must match source bit-for-bit!", mSha, sha256(extF))
                    packInfo = "MotionPhoto1.0_OK(packed=${packedF.length()}B,mp4ShaExact=true)"
                }
                println("[BETA.8 LIVE SLOT #${slot.index + 1}] still=${sRes.verifiedImage.width}x${sRes.verifiedImage.height}(${sRes.verifiedImage.format},${stillF.length()}B) motion=${mOk.verifiedMetadata.width}x${mOk.verifiedMetadata.height} ${mOk.verifiedMetadata.fps}fps ${mOk.verifiedMetadata.videoCodec} ${mOk.verifiedMetadata.durationMs}ms ${motionF.length()}B sha=${mSha.take(16)} $packInfo")
            }
            val liveDlMs = (System.nanoTime() - dlT0) / 1_000_000L
            println("[BETA.8 LIVE 4-SLOT PAIRED DL] wallMs=$liveDlMs ${listener.summary()}")
        } finally {
            liveDir.deleteRecursively()
        }

        println("=== BETA.8 OPTIMIZED SUMMARY ===")
        println("Extract 7725127792552019593 median=${extractTimes.sorted()[1]}ms range=${extractTimes.min()}..${extractTimes.max()}ms")
        println("58p+BGM COLD (conc=4) median=${coldTimes.sorted()[1]}ms range=${coldTimes.min()}..${coldTimes.max()}ms bytes=$totalGalleryBytes")
        println("58p+BGM WARM (shared cache) median=${warmTimes.sorted()[1]}ms range=${warmTimes.min()}..${warmTimes.max()}ms")
        println("Single-file 16.5MB (1-stream) median=${singleTimes.sorted()[1]}ms range=${singleTimes.min()}..${singleTimes.max()}ms sha=${refSha.take(16)}")
        println("Single-file 16.5MB (segmented=$actualSegUsed) median=${segTimes.sorted()[1]}ms range=${segTimes.min()}..${segTimes.max()}ms sha=${refSha.take(16)}")
    }

    @Test
    fun benchmarkBeta9P1ColdWarmExtractionAndLive7725308479224946662SmartAuto() = runBlocking {
        assumeTrue("Set -Dyuadl.perfBench=true to run Beta.9 P1 benchmark", System.getProperty("yuadl.perfBench") == "true")

        // Uses REAL production YuaHttpClientFactory.createDefaultClient() (InterleavedDualStackDns + TaggedTransferEventListener)
        val coldTimes = mutableListOf<Long>()
        val warmTimes = mutableListOf<Long>()
        for (run in 1..3) {
            YuaHttpClientFactory.defaultHostHealthTracker.reset()
            YuaHttpClientFactory.sharedConnectionPool.evictAll()
            val client = YuaHttpClientFactory.createDefaultClient()
            val noRedir = YuaHttpClientFactory.createNoRedirectClient(client)
            val inspector = DefaultMediaInspector(client)
            val douyin = DouyinExtractor(httpClient = client, noRedirectClient = noRedir, mediaInspector = inspector)

            val tCold0 = System.nanoTime()
            val rCold = douyin.extract("https://v.douyin.com/VydVa8AHacg/")
            val coldMs = (System.nanoTime() - tCold0) / 1_000_000L
            assertTrue("Beta.9 Cold extract run=$run failed: $rCold", rCold is ExtractionResult.Success)
            val itemCold = (rCold as ExtractionResult.Success).items.single()
            assertEquals(58, itemCold.photos.size)
            coldTimes += coldMs
            println("[BETA.9 P1 COLD EXTRACT 7725127792552019593 run=$run] wallMs=$coldMs photos=${itemCold.photos.size} hasAudio=${itemCold.audioTrack != null}")

            val tWarm0 = System.nanoTime()
            val rWarm = douyin.extract("https://v.douyin.com/VydVa8AHacg/")
            val warmMs = (System.nanoTime() - tWarm0) / 1_000_000L
            assertTrue("Beta.9 Warm extract run=$run failed: $rWarm", rWarm is ExtractionResult.Success)
            warmTimes += warmMs
            println("[BETA.9 P1 WARM EXTRACT 7725127792552019593 run=$run] wallMs=$warmMs")
        }

        // Live P0-A Smart Auto vs Legacy plan audit on real 100-item Live Photo post 7725308479224946662
        val client = YuaHttpClientFactory.createDefaultClient()
        val douyin = DouyinExtractor(httpClient = client, noRedirectClient = YuaHttpClientFactory.createNoRedirectClient(client), mediaInspector = DefaultMediaInspector(client))
        val liveRes = douyin.extract("https://www.iesdouyin.com/share/slides/7725308479224946662/")
        assertTrue("Live 7725308479224946662 failed: $liveRes", liveRes is ExtractionResult.Success)
        val liveItem = (liveRes as ExtractionResult.Success).items.single()
        val effectiveDims = liveItem.photos.map { p ->
            val bm = p.bestMotionVariant
            if (bm != null && (bm.width ?: 0) > 0 && (bm.height ?: 0) > 0) {
                com.hmy0901.yuadl.core.media.PhotoDimension(bm.width!!, bm.height!!, sourceKind = com.hmy0901.yuadl.core.media.SlideSourceKind.LIVE_PHOTO_VIDEO)
            } else {
                val v = p.bestVariant
                com.hmy0901.yuadl.core.media.PhotoDimension((v?.width ?: p.effectiveWidth ?: 1080).coerceAtLeast(1), (v?.height ?: p.effectiveHeight ?: 1440).coerceAtLeast(1))
            }
        }
        val flagship8k = com.hmy0901.yuadl.core.media.EncoderConstraint(
            codecName = "c2.qti.hevc.encoder", mimeType = "video/hevc",
            isHardwareAccelerated = true, supportsSurfaceInput = true, supportsYuv420Flexible = true,
            minWidth = 64, maxWidth = 8192, minHeight = 64, maxHeight = 8192, maxSupportedFps = 60.0,
            maxPixelsPerFrame = 8192L * 4320L
        )
        val legacyPlan = com.hmy0901.yuadl.core.media.SlideshowPlanCalculator.buildPlan(
            photoDimensions = effectiveDims,
            options = com.hmy0901.yuadl.core.model.SlideshowComposeOptions(
                canvasFitMode = com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING
            ),
            audioDurationMs = liveItem.audioTrack?.durationMs,
            encoderConstraint = flagship8k
        )
        val smartPlan = com.hmy0901.yuadl.core.media.SlideshowPlanCalculator.buildPlan(
            photoDimensions = effectiveDims,
            options = com.hmy0901.yuadl.core.model.SlideshowComposeOptions(
                canvasFitMode = com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                canvasOrientation = com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS,
                autoAspectStrategy = com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO
            ),
            audioDurationMs = liveItem.audioTrack?.durationMs,
            encoderConstraint = flagship8k
        )
        println("[BETA.9 LIVE 7725308479224946662 LEGACY] canvas=${legacyPlan.canvasWidth}x${legacyPlan.canvasHeight} fullBleed=${legacyPlan.autoAspectAnalysis?.fullBleedSlotCount}/${effectiveDims.size} avgArea=${"%.3f".format(legacyPlan.autoAspectAnalysis?.avgVisibleAreaRatio ?: 0.0)}")
        println("[BETA.9 LIVE 7725308479224946662 SMART]  canvas=${smartPlan.canvasWidth}x${smartPlan.canvasHeight} ratio=${smartPlan.autoAspectAnalysis?.selectedLabel} fullBleed=${smartPlan.autoAspectAnalysis?.fullBleedSlotCount}/${effectiveDims.size} avgArea=${"%.3f".format(smartPlan.autoAspectAnalysis?.avgVisibleAreaRatio ?: 0.0)} clusters=${smartPlan.autoAspectAnalysis?.clusters?.take(4)?.joinToString(",") { "${it.label}:${it.slotCount}" }}")
        assertTrue("Smart Auto must yield higher fullBleed count than Legacy on live 7725308479224946662", (smartPlan.autoAspectAnalysis?.fullBleedSlotCount ?: 0) > (legacyPlan.autoAspectAnalysis?.fullBleedSlotCount ?: 0))
        assertTrue("Smart Auto must preserve 100% original resolution", smartPlan.allOriginalResolutionPreserved)

        println("=== BETA.9 P1 EXTRACTION SUMMARY ===")
        println("COLD 7725127792552019593 median=${coldTimes.sorted()[1]}ms range=${coldTimes.min()}..${coldTimes.max()}ms (Beta.8 baseline: 82839ms)")
        println("WARM 7725127792552019593 median=${warmTimes.sorted()[1]}ms range=${warmTimes.min()}..${warmTimes.max()}ms (Beta.8 baseline: 3915ms)")
    }
}
