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
import com.hmy0901.yuadl.service.DownloadForegroundService
import com.hmy0901.yuadl.service.DownloadOrchestrator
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
        verifiedAssetCache = verifiedAssetCache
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
