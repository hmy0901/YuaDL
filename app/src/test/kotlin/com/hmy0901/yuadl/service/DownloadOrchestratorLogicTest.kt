package com.hmy0901.yuadl.service

import com.hmy0901.yuadl.core.database.DownloadTaskEntity
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOrchestratorLogicTest {

    private fun sampleTask(
        platform: String = "DOUYIN",
        mediaType: String = DownloadOrchestrator.MEDIA_TYPE_VIDEO,
        deliveryType: String = StreamDeliveryType.PROGRESSIVE_MP4.name,
        videoUrl: String = "https://v26-web.douyinvod.com/abc/video.mp4",
        canonicalUrl: String = "https://www.douyin.com/video/7371419627584326947",
        qualityTier: String = "4K",
        errorMessage: String? = null
    ) = DownloadTaskEntity(
        taskId = "t1",
        platform = platform,
        itemId = "7725127792552019593",
        formatId = "dy_play_default",
        sourceUrl = "https://v.douyin.com/VydVa8AHacg/",
        canonicalUrl = canonicalUrl,
        title = "Sample",
        authorName = "Author",
        coverUrl = null,
        formatLabel = "1080p",
        qualityTier = qualityTier,
        videoUrl = videoUrl,
        audioUrl = null,
        backupUrlsJson = "[]",
        headersJson = "{}",
        deliveryType = deliveryType,
        watermarkStatus = "NO_WATERMARK",
        targetFileName = "out.mp4",
        tempFilePath = "/tmp/out.mp4",
        outputUriOrPath = null,
        status = "FAILED",
        downloadedBytes = 0L,
        totalBytes = null,
        speedBytesPerSec = 0L,
        etaSeconds = null,
        errorMessage = errorMessage,
        recoverableVideoTempPath = null,
        recoverableAudioTempPath = null,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
        mediaType = mediaType
    )

    @Test
    fun detectsLegacyBeta4MisclassifiedDouyinPhotoNoteVideoTasks() {
        val legacyAudioBucket = sampleTask(
            videoUrl = "https://sf5-hl-cdn-tos.douyinstatic.com/obj/ies-music/tos-cn-ve-2774/audio.m4a"
        )
        assertTrue(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(legacyAudioBucket))

        val legacyHttpPlayWm = sampleTask(
            videoUrl = "https://aweme.snssdk.com/aweme/v1/playwm/?video_id=https://sf3-cdn-tos.douyinstatic.com/obj/audio.mp3"
        )
        assertTrue(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(legacyHttpPlayWm))

        val legacyNoteCanonical = sampleTask(
            canonicalUrl = "https://www.douyin.com/note/7725127792552019593"
        )
        assertTrue(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(legacyNoteCanonical))

        val legacyUnknownIntegrity = sampleTask(
            qualityTier = "Unknown",
            errorMessage = "檔案完整性驗證失敗（容器結構異常，暫存檔已保留）"
        )
        assertTrue(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(legacyUnknownIntegrity))
    }

    @Test
    fun neverMisflagsLegitimateVideosOrLocalSlideshowTasks() {
        val realDouyinVideo = sampleTask()
        assertFalse(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(realDouyinVideo))

        val realWeiboVideo = sampleTask(platform = "WEIBO", canonicalUrl = "https://weibo.com/123/abc")
        assertFalse(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(realWeiboVideo))

        val synthSlideshow = sampleTask(
            mediaType = DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO,
            deliveryType = StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name,
            canonicalUrl = "https://www.douyin.com/note/7725127792552019593"
        )
        assertFalse(DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(synthSlideshow))
    }
}
