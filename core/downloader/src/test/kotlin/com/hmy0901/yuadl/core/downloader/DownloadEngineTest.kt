package com.hmy0901.yuadl.core.downloader

import com.hmy0901.yuadl.core.media.LosslessStreamMuxer
import com.hmy0901.yuadl.core.media.MuxResult
import com.hmy0901.yuadl.core.model.DeclaredMediaMetadata
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.core.model.VideoCodec
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DownloadEngineTest {

    @Test
    fun formatsFilenameAndSanitizesIllegalCharacters() {
        val item = MediaItem(
            id = "4967273022359838",
            platform = Platform.WEIBO,
            sourceUrl = "https://weibo.com/0/4967273022359838",
            canonicalUrl = "https://weibo.com/0/4967273022359838",
            title = "City/Walk: 4K*Test? <Video>",
            authorName = "Studio:Test",
            extractedAtEpochMs = 1735100000000L
        )
        val fmt = MediaFormat(
            id = "f1",
            formatLabel = "4K",
            videoUrl = "https://cdn/v.mp4",
            declared = DeclaredMediaMetadata(3840, 2160, 60.0, VideoCodec.HEVC, container = "mp4")
        )
        val name = FilenameFormatter.formatFilename(item, fmt, "{platform}_{author}_{title}_{quality}_{codec}_{fps}")
        assertFalse(name.contains("/"))
        assertFalse(name.contains(":"))
        assertFalse(name.contains("*"))
        assertFalse(name.contains("?"))
        assertTrue(name.endsWith(".mp4"))
        assertTrue(name.contains("weibo"))
        assertTrue(name.contains("4K"))
        assertTrue(name.contains("hevc"))
        assertTrue(name.contains("60fps"))
    }

    @Test
    fun resumesViaHttp206EvenWithoutAcceptRangesHeader() = runBlocking {
        val payload = ByteArray(256 * 1024) { (it % 251).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                    val slice = payload.copyOfRange(start, payload.size)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(payload))
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_dl_resume").toFile()
        try {
            val dest = File(tempDir, "video.mp4")
            val part = File(tempDir, "video.mp4.yuadl.part")
            // Pre-populate first 64 KB simulating a paused/interrupted download
            part.writeBytes(payload.copyOfRange(0, 65_536))

            val engine = DownloadEngine()
            val fmt = MediaFormat(
                id = "t1",
                formatLabel = "Test",
                videoUrl = server.url("/video.mp4").toString(),
                declared = DeclaredMediaMetadata(fileSizeBytes = payload.size.toLong())
            )
            val res = engine.downloadFormat(fmt, dest, tempDir, verifyIntegrity = false)
            assertTrue("Expected Completed, got $res", res is DownloadResult.Completed)
            assertArrayEquals(payload, dest.readBytes())
            assertFalse(part.exists())
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun failsOverToBackupUrlWhenPrimaryReturns500() = runBlocking {
        val payload = "backup-video-bytes-0123456789".repeat(1000).toByteArray()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path == "/primary.mp4") {
                    MockResponse().setResponseCode(500)
                } else {
                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                }
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_dl_backup").toFile()
        try {
            val dest = File(tempDir, "backup.mp4")
            val engine = DownloadEngine(maxRetries = 1)
            val fmt = MediaFormat(
                id = "t2",
                formatLabel = "Failover",
                videoUrl = server.url("/primary.mp4").toString(),
                backupUrls = listOf(server.url("/backup.mp4").toString())
            )
            val res = engine.downloadFormat(fmt, dest, tempDir, verifyIntegrity = false)
            assertTrue(res is DownloadResult.Completed)
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun preservesTempFilesForRecoveryWhenSeparateAvMuxFails() = runBlocking {
        val videoBytes = ByteArray(16_384) { 0x11 }
        val audioBytes = ByteArray(8_192) { 0x22 }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v.mp4" -> MockResponse().setResponseCode(200).setBody(Buffer().write(videoBytes))
                "/a.m4a" -> MockResponse().setResponseCode(200).setBody(Buffer().write(audioBytes))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_dl_muxfail").toFile()
        try {
            val failingMuxer = object : LosslessStreamMuxer {
                override suspend fun remuxLossless(videoInput: File, audioInput: File, outputFile: File): MuxResult =
                    MuxResult.Failure("Simulated MediaMuxer error")
            }
            val engine = DownloadEngine(muxer = failingMuxer)
            val dest = File(tempDir, "muxed.mp4")
            val fmt = MediaFormat(
                id = "sep1",
                formatLabel = "Separate AV",
                videoUrl = server.url("/v.mp4").toString(),
                audioUrl = server.url("/a.m4a").toString(),
                deliveryType = StreamDeliveryType.SEPARATE_AV
            )
            val res = engine.downloadFormat(fmt, dest, tempDir, verifyIntegrity = false)
            assertTrue("Expected MuxFailedRecoverable, got $res", res is DownloadResult.MuxFailedRecoverable)
            val muxFail = res as DownloadResult.MuxFailedRecoverable
            assertTrue("Video temp file must remain intact", muxFail.videoTempFile.exists())
            assertTrue("Audio temp file must remain intact", muxFail.audioTempFile.exists())
            assertEquals(videoBytes.size.toLong(), muxFail.videoTempFile.length())
            assertEquals(audioBytes.size.toLong(), muxFail.audioTempFile.length())
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun detectsQualityMismatchWhenDownloadedFileResolutionIsDowngraded() = runBlocking {
        val payload = ByteArray(16_384) { 0x33 }
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_dl_mismatch").toFile()
        try {
            val fakeInspector = object : com.hmy0901.yuadl.core.media.MediaInspector {
                override suspend fun probeRemoteMp4(url: String, headers: Map<String, String>, maxMoovFetchBytes: Long) = null
                override suspend fun probeRemoteImage(url: String, headers: Map<String, String>) = null
                override suspend fun probeRemoteAudio(url: String, headers: Map<String, String>) = null
                override suspend fun inspectLocalFile(file: File) = com.hmy0901.yuadl.core.model.ProbedMediaMetadata(
                    width = 576,
                    height = 1024,
                    videoCodec = VideoCodec.H264,
                    fileSizeBytes = file.length(),
                    hasVideoTrack = true,
                    isIntegrityValid = true
                )
                override suspend fun inspectLocalImage(file: File) = com.hmy0901.yuadl.core.media.ProbedImageMetadata()
                override suspend fun inspectLocalAudio(file: File) = com.hmy0901.yuadl.core.model.ProbedMediaMetadata()
            }
            val engine = DownloadEngine(mediaInspector = fakeInspector)
            val dest = File(tempDir, "mismatch.mp4")
            val requested4k = MediaFormat(
                id = "req_4k",
                formatLabel = "4K",
                videoUrl = server.url("/video.mp4").toString(),
                probed = com.hmy0901.yuadl.core.model.ProbedMediaMetadata(
                    width = 2160,
                    height = 3840,
                    videoCodec = VideoCodec.HEVC
                )
            )
            val res = engine.downloadFormat(requested4k, dest, tempDir, verifyIntegrity = true)
            assertTrue("Expected QualityMismatchDetected, got $res", res is DownloadResult.QualityMismatchDetected)
            val mismatch = res as DownloadResult.QualityMismatchDetected
            assertEquals("2160x3840", mismatch.expectedResolution)
            assertEquals("576x1024", mismatch.actualResolution)
            assertTrue("File should still be preserved for user inspection", mismatch.outputFile.exists())
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun photoAndAudioFilenamesAreSortableNonCollidingAndAssetsVerifyIntegrity() = runBlocking {
        val item1 = MediaItem(
            id = "7725127792552019593",
            platform = Platform.DOUYIN,
            sourceUrl = "https://v.douyin.com/VydVa8AHacg/",
            canonicalUrl = "https://www.douyin.com/note/7725127792552019593",
            title = "Same Title",
            authorName = "Author/Name*"
        )
        val item2 = item1.copy(id = "7725127792552019999")
        val p1 = com.hmy0901.yuadl.core.model.PhotoAsset(index = 0, id = "p1")
        val p12 = com.hmy0901.yuadl.core.model.PhotoAsset(index = 11, id = "p12")

        val f1 = FilenameFormatter.formatPhotoFilename(item1, p1, totalPhotos = 58, extension = "jpeg")
        val f12 = FilenameFormatter.formatPhotoFilename(item1, p12, totalPhotos = 58, extension = "webp")
        val fOtherPost = FilenameFormatter.formatPhotoFilename(item2, p1, totalPhotos = 58, extension = "jpeg")
        assertTrue("Expected zero-padded _p01.jpg, got $f1", f1.endsWith("_p01.jpg"))
        assertTrue("Expected _p12.webp, got $f12", f12.endsWith("_p12.webp"))
        assertTrue("Sortable order p01 < p12", f1 < f12)
        assertTrue("Distinct posts with same title must not collide", f1 != fOtherPost)

        val audioName = FilenameFormatter.formatAudioFilename(
            item1,
            com.hmy0901.yuadl.core.model.AudioAsset(id = "a1", title = "Song:Title", author = "Singer", url = "https://x/a.m4a"),
            extension = "m4a"
        )
        assertTrue(audioName.endsWith("_audio.m4a"))
        val slideName = FilenameFormatter.formatSlideshowFilename(item1, photoCount = 5, durationSeconds = 15)
        assertTrue(slideName.endsWith("_slideshow_5p_15s.mp4"))

        // Authoritative post-mux slideshow filename never truncates duration/canvas suffix even on long titles
        val longTitleActualName = FilenameFormatter.formatSlideshowFilenameFromActual(
            platformName = "DOUYIN",
            authorName = "VeryLongCreatorNicknameForTestingTruncation",
            title = "A Very Long Post Title That Exceeds Normal Filename Budget With Hashtags #travel #4k #photo",
            itemId = "7725127792552019593",
            photoCount = 58,
            actualDurationMs = 56_999L,
            canvasWidth = 3240,
            canvasHeight = 5760
        )
        assertTrue("Expected _slideshow_58p_57s_3240x5760.mp4, got $longTitleActualName", longTitleActualName.endsWith("_slideshow_58p_57s_3240x5760.mp4"))
        val roundedDownName = FilenameFormatter.formatSlideshowFilenameFromActual(
            platformName = "DOUYIN",
            authorName = "Author",
            title = "Title",
            itemId = "7725127792552019593",
            photoCount = 58,
            actualDurationMs = 56_499L
        )
        assertTrue("Expected 56s rounding, got $roundedDownName", roundedDownName.endsWith("_slideshow_58p_56s.mp4"))

        // DownloadEngine.downloadImageAsset with failover + integrity check
        val server = MockWebServer()
        val validGif = byteArrayOf(
            'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
            '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
            0x20, 0x00, 0x20, 0x00, 0x00, 0x00, 0x00, 0x3B
        )
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                "/bad_cdn.gif" -> MockResponse().setResponseCode(503)
                "/good_cdn.gif" -> MockResponse().setResponseCode(200).setBody(okio.Buffer().write(validGif))
                "/html_error.jpg" -> MockResponse().setResponseCode(200).setBody("<html>Not an image</html>")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("yuadl_img_dl").toFile()
        try {
            val engine = DownloadEngine(maxRetries = 0)
            val okRes = engine.downloadImageAsset(
                urls = listOf(server.url("/bad_cdn.gif").toString(), server.url("/good_cdn.gif").toString()),
                headers = emptyMap(),
                destinationFile = File(tempDir, "ok.gif"),
                tempDir = tempDir,
                verifyIntegrity = true
            )
            assertTrue("Expected image failover success, got $okRes", okRes is ImageDownloadResult.Completed)
            val completed = okRes as ImageDownloadResult.Completed
            assertEquals("gif", completed.verifiedImage.format)
            assertEquals(32, completed.verifiedImage.width)

            val badRes = engine.downloadImageAsset(
                urls = listOf(server.url("/html_error.jpg").toString()),
                headers = emptyMap(),
                destinationFile = File(tempDir, "bad.jpg"),
                tempDir = tempDir,
                verifyIntegrity = true
            )
            assertTrue("HTML error must fail image integrity check, got $badRes", badRes is ImageDownloadResult.Failed)
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }
}
