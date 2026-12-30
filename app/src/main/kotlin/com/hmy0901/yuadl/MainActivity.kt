package com.hmy0901.yuadl

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hmy0901.yuadl.auth.PlatformLoginActivity
import com.hmy0901.yuadl.core.database.HistoryEntity
import com.hmy0901.yuadl.core.model.DownloadStatus
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.service.DownloadOrchestrator
import com.hmy0901.yuadl.settings.AppLanguage
import com.hmy0901.yuadl.ui.MainViewModel
import com.hmy0901.yuadl.ui.screens.DownloadsScreen
import com.hmy0901.yuadl.ui.screens.HistoryScreen
import com.hmy0901.yuadl.ui.screens.HomeScreen
import com.hmy0901.yuadl.ui.screens.SettingsScreen
import com.hmy0901.yuadl.ui.theme.YuaDLTheme

enum class AppTab(val labelRes: Int, val icon: ImageVector) {
    HOME(R.string.nav_home, Icons.Default.Home),
    DOWNLOADS(R.string.nav_downloads, Icons.Default.Download),
    HISTORY(R.string.nav_history, Icons.Default.History),
    SETTINGS(R.string.nav_settings, Icons.Default.Settings)
}

class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* User choice respected */ }

    private val loginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshAccountStatus()
    }

    private val safTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
            viewModel.setStorageSafUri(uri.toString())
        }
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (savedInstanceState == null) {
            handleShareIntent(intent)
        }

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val windowSizeClass = calculateWindowSizeClass(this)
            val useNavRail = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            val isExpanded = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded

            YuaDLTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor
            ) {
                YuaMainApp(
                    viewModel = viewModel,
                    useNavRail = useNavRail,
                    isExpanded = isExpanded,
                    onPickSafDirectory = { safTreeLauncher.launch(null) },
                    onLaunchPlatformLogin = { platform ->
                        loginLauncher.launch(PlatformLoginActivity.createIntent(this, platform))
                    },
                    onApplyLanguage = { lang ->
                        viewModel.setLanguage(lang)
                        applyAppLanguage(lang)
                    },
                    onPlayVideo = { entity -> playHistoryVideo(entity) },
                    onShareVideo = { entity -> shareHistoryVideo(entity) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Keep in-app preference synchronized when user changes language in Android System Settings
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val activeTag = if (appLocales.isEmpty) "" else appLocales.toLanguageTags().substringBefore(',')
        viewModel.syncLanguageFromSystem(AppLanguage.fromLanguageTag(activeTag))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                if (intent.type == "text/plain") {
                    val shared = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    if (shared.isNotBlank()) {
                        viewModel.handleIncomingShareText(shared)
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                if (intent.type == "text/plain") {
                    val texts = intent.getStringArrayListExtra(Intent.EXTRA_TEXT).orEmpty()
                    if (texts.isNotEmpty()) {
                        viewModel.handleIncomingShareText(texts.joinToString("\n"))
                    }
                }
            }
        }
    }

    private fun applyAppLanguage(lang: AppLanguage) {
        val localeList = if (lang.tag.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(lang.tag)
        }
        AppCompatDelegate.setApplicationLocales(localeList)
    }

    private fun resolveHistoryMime(entity: HistoryEntity): String =
        entity.mimeType?.takeIf { it.isNotBlank() } ?: when (entity.mediaType.uppercase()) {
            DownloadOrchestrator.MEDIA_TYPE_IMAGE -> "image/*"
            DownloadOrchestrator.MEDIA_TYPE_AUDIO -> "audio/*"
            else -> "video/*"
        }

    private fun playHistoryVideo(entity: HistoryEntity) {
        val uriStr = entity.contentUri ?: return
        val mime = resolveHistoryMime(entity)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriStr), mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val title = if (mime.startsWith("image/")) getString(R.string.action_view_media) else getString(R.string.action_play)
        runCatching { startActivity(Intent.createChooser(intent, title)) }
    }

    private fun shareHistoryVideo(entity: HistoryEntity) {
        val uriStr = entity.contentUri ?: return
        val mime = resolveHistoryMime(entity)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.action_share))) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YuaMainApp(
    viewModel: MainViewModel,
    useNavRail: Boolean,
    isExpanded: Boolean,
    onPickSafDirectory: () -> Unit,
    onLaunchPlatformLogin: (Platform) -> Unit,
    onApplyLanguage: (AppLanguage) -> Unit,
    onPlayVideo: (HistoryEntity) -> Unit,
    onShareVideo: (HistoryEntity) -> Unit
) {
    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
    val homeState by viewModel.homeState.collectAsStateWithLifecycle()
    val downloadTasks by viewModel.downloadTasks.collectAsStateWithLifecycle()
    val historyItems by viewModel.historyItems.collectAsStateWithLifecycle()
    val historyQuery by viewModel.historyQuery.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val accountStatus by viewModel.accountStatus.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val enqueuedMsg = stringResource(R.string.home_enqueued_snackbar)
    val alreadyQueuedMsg = stringResource(R.string.home_already_in_queue)
    val directUrlCopiedMsg = stringResource(R.string.home_direct_url_copied)
    val audioUrlCopiedMsg = stringResource(R.string.audio_url_copied)
    val photoUrlCopiedMsg = stringResource(R.string.photo_url_copied)
    val directUrlBlockedMsg = stringResource(R.string.home_direct_url_blocked)
    val coverSavedPattern = stringResource(R.string.home_cover_saved, "%s")
    val coverFailedPattern = stringResource(R.string.home_cover_failed, "%s")
    val photoBatchPattern = stringResource(R.string.photo_batch_enqueued, 0)
    val photoBatchDupMsg = stringResource(R.string.photo_batch_all_duplicate)
    val slideshowEnqueuedMsg = stringResource(R.string.slideshow_enqueued)

    LaunchedEffect(homeState.snackbarMessage) {
        val msg = homeState.snackbarMessage ?: return@LaunchedEffect
        val display = when {
            msg.startsWith("enqueued:") -> "$enqueuedMsg · ${msg.removePrefix("enqueued:")}"
            msg.startsWith("batch:") -> "$enqueuedMsg (${msg.removePrefix("batch:")})"
            msg.startsWith("photo_batch:") -> photoBatchPattern.replace("0", msg.removePrefix("photo_batch:"))
            msg == "photo_batch_dup" -> photoBatchDupMsg
            msg == "slideshow_enqueued" -> slideshowEnqueuedMsg
            msg == "already_in_queue" -> alreadyQueuedMsg
            msg == "direct_url_copied" -> directUrlCopiedMsg
            msg == "audio_url_copied" -> audioUrlCopiedMsg
            msg == "photo_url_copied" -> photoUrlCopiedMsg
            msg == "direct_url_blocked" -> directUrlBlockedMsg
            msg.startsWith("cover_saved:") -> coverSavedPattern.replace("%s", msg.removePrefix("cover_saved:"))
            msg.startsWith("cover_failed:") -> coverFailedPattern.replace("%s", msg.removePrefix("cover_failed:"))
            else -> msg
        }
        snackbarHostState.showSnackbar(display)
        viewModel.consumeSnackbar()
    }

    val activeDownloadCount = downloadTasks.count {
        it.status == DownloadStatus.DOWNLOADING.name ||
            it.status == DownloadStatus.QUEUED.name ||
            it.status == DownloadStatus.MUXING.name ||
            it.status == DownloadStatus.COMPOSING.name ||
            it.status == DownloadStatus.VERIFYING.name
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (currentTab) {
                            AppTab.HOME -> stringResource(R.string.app_name)
                            AppTab.DOWNLOADS -> stringResource(R.string.nav_downloads)
                            AppTab.HISTORY -> stringResource(R.string.nav_history)
                            AppTab.SETTINGS -> stringResource(R.string.nav_settings)
                        }
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!useNavRail) {
                NavigationBar {
                    AppTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            label = { Text(stringResource(tab.labelRes)) },
                            icon = {
                                TabIconWithBadge(tab, activeDownloadCount)
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (useNavRail) {
                NavigationRail {
                    AppTab.entries.forEach { tab ->
                        NavigationRailItem(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            label = { Text(stringResource(tab.labelRes)) },
                            icon = { TabIconWithBadge(tab, activeDownloadCount) }
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                when (currentTab) {
                    AppTab.HOME -> HomeScreen(
                        state = homeState,
                        selectionStrategy = settings.selectionStrategy,
                        isExpandedScreen = isExpanded || useNavRail,
                        onInputChange = viewModel::updateInputText,
                        onParseClick = viewModel::parseInput,
                        onClearClick = viewModel::clearInputAndResults,
                        onStrategyChange = viewModel::setSelectionStrategy,
                        onSelectFormat = viewModel::selectFormatForItem,
                        onDownloadItem = { item, fmt -> viewModel.downloadItem(item, fmt) },
                        onDownloadCover = viewModel::downloadCover,
                        onDirectUrlCopied = { safe, kind -> viewModel.showDirectUrlSnackbar(safe, kind) },
                        onDownloadAll = viewModel::downloadAllParsedItems,
                        onTogglePhotoSelect = viewModel::togglePhotoSelection,
                        onSelectAllPhotos = viewModel::selectAllPhotos,
                        onClearPhotoSelection = viewModel::clearPhotoSelection,
                        onSelectPhotoVariant = viewModel::selectPhotoVariant,
                        onDownloadPhotos = viewModel::downloadPhotos,
                        onDownloadAudio = viewModel::downloadAudio,
                        onComposeSlideshow = viewModel::composeLocalSlideshow,
                        onConfirmDuplicateDownload = {
                            homeState.duplicatePrompt?.let { dup ->
                                viewModel.downloadItem(dup.item, dup.format, allowDuplicate = true)
                            }
                        },
                        onDismissDuplicate = viewModel::dismissDuplicatePrompt
                    )
                    AppTab.DOWNLOADS -> DownloadsScreen(
                        tasks = downloadTasks,
                        onPause = viewModel::pauseDownload,
                        onResume = viewModel::resumeDownload,
                        onRetry = viewModel::retryDownload,
                        onCancel = viewModel::cancelDownload,
                        onCancelBatch = viewModel::cancelBatch,
                        onRetryFailedBatch = viewModel::retryFailedBatch,
                        onClearFinished = viewModel::clearFinishedDownloads
                    )
                    AppTab.HISTORY -> HistoryScreen(
                        query = historyQuery,
                        items = historyItems,
                        onQueryChange = viewModel::updateHistoryQuery,
                        onPlay = onPlayVideo,
                        onShare = onShareVideo,
                        onDelete = viewModel::deleteHistory
                    )
                    AppTab.SETTINGS -> SettingsScreen(
                        settings = settings,
                        accountStatus = accountStatus,
                        updateState = updateState,
                        onSelectionStrategyChange = viewModel::setSelectionStrategy,
                        onQualityChange = viewModel::setQualityPreference,
                        onCodecChange = viewModel::setCodecPreference,
                        onSelectMediaStore = viewModel::setStorageMediaStore,
                        onPickSafDirectory = onPickSafDirectory,
                        onFilenameTemplateChange = viewModel::setFilenameTemplate,
                        onConcurrentChange = viewModel::setMaxConcurrent,
                        onWifiOnlyChange = viewModel::setWifiOnly,
                        onSignInPlatform = onLaunchPlatformLogin,
                        onSignOutPlatform = viewModel::signOutPlatform,
                        onLanguageChange = onApplyLanguage,
                        onThemeChange = viewModel::setThemeMode,
                        onDynamicColorChange = viewModel::setDynamicColor,
                        onUpdateChannelChange = viewModel::setUpdateChannel,
                        onAutoCheckUpdateChange = viewModel::setAutoCheckUpdates,
                        onSaveGitHubPat = viewModel::saveGitHubPat,
                        onClearGitHubPat = viewModel::clearGitHubPat,
                        onCheckUpdatesNow = { viewModel.checkForUpdates(silentIfUpToDate = false, forceRefresh = true) },
                        onInstallUpdate = viewModel::downloadAndInstallUpdate,
                        onDismissUpdateDialog = viewModel::dismissUpdateDialog
                    )
                }
            }
        }
    }
}

@Composable
private fun TabIconWithBadge(tab: AppTab, activeDownloads: Int) {
    if (tab == AppTab.DOWNLOADS && activeDownloads > 0) {
        BadgedBox(badge = { Badge { Text("$activeDownloads") } }) {
            Icon(tab.icon, contentDescription = stringResource(tab.labelRes))
        }
    } else {
        Icon(tab.icon, contentDescription = stringResource(tab.labelRes))
    }
}
