package com.hmy0901.yuadl

import android.app.Application
import com.hmy0901.yuadl.core.database.YuaDatabase
import com.hmy0901.yuadl.core.downloader.DownloadEngine
import com.hmy0901.yuadl.core.downloader.VerifiedAssetCache
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import java.io.File
import com.hmy0901.yuadl.core.security.AndroidKeystoreVault
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import com.hmy0901.yuadl.core.updater.UpdateManager
import com.hmy0901.yuadl.extractor.douyin.DouyinExtractor
import com.hmy0901.yuadl.extractor.weibo.WeiboExtractor
import com.hmy0901.yuadl.media.AndroidLosslessMuxer
import com.hmy0901.yuadl.media.AndroidMediaInspector
import com.hmy0901.yuadl.media.AndroidSlideshowComposer
import com.hmy0901.yuadl.media.StorageExporter
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.service.DownloadForegroundService
import com.hmy0901.yuadl.service.DownloadOrchestrator
import com.hmy0901.yuadl.service.RefreshedTaskUrls
import com.hmy0901.yuadl.settings.SettingsRepository
import com.hmy0901.yuadl.updater.AndroidApkInstaller

class AppContainer(application: Application) {
    val httpClient = YuaHttpClientFactory.createDefaultClient()
    val noRedirectClient = YuaHttpClientFactory.createNoRedirectClient(httpClient)
    val downloadHttpClient = YuaHttpClientFactory.createDownloadClient(httpClient)

    val secureVault = AndroidKeystoreVault(application)
    val database = YuaDatabase.getInstance(application)
    val settingsRepository = SettingsRepository(application)

    val mediaInspector = AndroidMediaInspector(httpClient)
    val losslessMuxer = AndroidLosslessMuxer()
    val formatSelector = MediaFormatSelector()

    val douyinExtractor = DouyinExtractor(
        httpClient = httpClient,
        noRedirectClient = noRedirectClient,
        cookieProvider = secureVault,
        mediaInspector = mediaInspector,
        formatSelector = formatSelector,
        enableRemoteHeaderProbe = true
    )

    val weiboExtractor = WeiboExtractor(
        httpClient = httpClient,
        noRedirectClient = noRedirectClient,
        cookieProvider = secureVault,
        mediaInspector = mediaInspector,
        formatSelector = formatSelector,
        enableRemoteHeaderProbe = true
    )

    val downloadEngine = DownloadEngine(
        httpClient = downloadHttpClient,
        mediaInspector = mediaInspector,
        muxer = losslessMuxer
    )

    val storageExporter = StorageExporter(application)
    val slideshowComposer = AndroidSlideshowComposer()
    val verifiedAssetCache = VerifiedAssetCache(File(application.filesDir, "verified_asset_cache"))

    val downloadOrchestrator = DownloadOrchestrator(
        context = application,
        taskDao = database.downloadTaskDao(),
        historyDao = database.historyDao(),
        settingsRepository = settingsRepository,
        downloadEngine = downloadEngine,
        storageExporter = storageExporter,
        mediaInspector = mediaInspector,
        slideshowComposer = slideshowComposer,
        verifiedAssetCache = verifiedAssetCache,
        assetRefresher = { task ->
            val url = task.canonicalUrl.ifBlank { task.sourceUrl }.trim()
            if (url.isBlank()) return@DownloadOrchestrator null
            val res = when (runCatching { Platform.valueOf(task.platform) }.getOrDefault(Platform.UNKNOWN)) {
                Platform.DOUYIN -> douyinExtractor.extract(url)
                Platform.WEIBO -> weiboExtractor.extract(url)
                Platform.UNKNOWN -> return@DownloadOrchestrator null
            }
            val items = (res as? ExtractionResult.Success)?.items.orEmpty()
            val matchedItem = items.firstOrNull { it.id == task.itemId } ?: items.firstOrNull() ?: return@DownloadOrchestrator null
            when (task.mediaType) {
                DownloadOrchestrator.MEDIA_TYPE_AUDIO -> {
                    val audio = matchedItem.audioTrack ?: return@DownloadOrchestrator null
                    RefreshedTaskUrls(videoUrl = audio.url, backupUrls = audio.backupUrls)
                }
                DownloadOrchestrator.MEDIA_TYPE_IMAGE,
                DownloadOrchestrator.MEDIA_TYPE_MOTION_PHOTO -> {
                    val slotIdx = ((task.batchIndex ?: 1) - 1).coerceAtLeast(0)
                    val photo = matchedItem.photos.firstOrNull { it.pairId != null && it.pairId == task.pairId }
                        ?: matchedItem.photos.firstOrNull { it.index == slotIdx }
                        ?: matchedItem.photos.firstOrNull()
                        ?: return@DownloadOrchestrator null
                    val still = photo.bestVariant ?: return@DownloadOrchestrator null
                    val motion = photo.bestMotionVariant
                    RefreshedTaskUrls(
                        videoUrl = still.url,
                        backupUrls = still.backupUrls,
                        motionVideoUrl = motion?.url ?: photo.effectiveMotionVideoUrl,
                        motionBackupUrls = motion?.backupUrls.orEmpty()
                    )
                }
                else -> {
                    // Match exact formatId if present, else highest-quality matching stream for same itemId
                    val fmt = matchedItem.formats.firstOrNull { it.id == task.formatId }
                        ?: matchedItem.formats.firstOrNull()
                        ?: return@DownloadOrchestrator null
                    RefreshedTaskUrls(videoUrl = fmt.videoUrl, backupUrls = fmt.backupUrls)
                }
            }
        }
    )

    val updateManager = UpdateManager(
        owner = BuildConfig.GITHUB_OWNER,
        repo = BuildConfig.GITHUB_REPO,
        httpClient = httpClient,
        authProvider = secureVault
    )

    val apkInstaller = AndroidApkInstaller(application)
}

class YuaApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DownloadForegroundService.ensureNotificationChannel(this)
        container.downloadOrchestrator.recoverInterruptedTasksOnStartup()
    }
}
