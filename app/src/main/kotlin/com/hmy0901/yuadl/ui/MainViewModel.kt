package com.hmy0901.yuadl.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.YuaApplication
import com.hmy0901.yuadl.auth.PlatformLoginActivity
import com.hmy0901.yuadl.core.database.DownloadTaskEntity
import com.hmy0901.yuadl.core.database.HistoryEntity
import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.UpdateChannel
import com.hmy0901.yuadl.core.network.ShareTextUrlExtractor
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import com.hmy0901.yuadl.core.updater.ReleaseUpdateInfo
import com.hmy0901.yuadl.core.updater.UpdateCheckResult
import com.hmy0901.yuadl.core.updater.UpdateDownloadResult
import com.hmy0901.yuadl.service.EnqueueOutcome
import com.hmy0901.yuadl.settings.AppLanguage
import com.hmy0901.yuadl.settings.AppSettings
import com.hmy0901.yuadl.settings.ThemeMode
import com.hmy0901.yuadl.updater.InstallDispatchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ParseErrorItem(
    val sourceUrl: String,
    val message: String
)

data class DuplicatePromptState(
    val item: MediaItem,
    val format: MediaFormat,
    val existingFileName: String
)

data class AccountStatusState(
    val douyinSignedIn: Boolean = false,
    val weiboSignedIn: Boolean = false,
    val hasGitHubPat: Boolean = false
)

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class Available(val release: ReleaseUpdateInfo) : UpdateUiState()
    data class Downloading(val release: ReleaseUpdateInfo, val downloadedBytes: Long, val totalBytes: Long) : UpdateUiState()
    data class Verifying(val release: ReleaseUpdateInfo) : UpdateUiState()
    data class ReadyForInstaller(val message: String) : UpdateUiState()
    data class UpToDate(val currentVersion: String, val waitingForNewerStable: Boolean) : UpdateUiState()
    data class AuthRequired(val message: String) : UpdateUiState()
    data class Error(val message: String) : UpdateUiState()
}

data class HomeUiState(
    val inputText: String = "",
    val isParsing: Boolean = false,
    val parsedItems: List<MediaItem> = emptyList(),
    val selectedFormatIds: Map<String, String> = emptyMap(),
    val parseErrors: List<ParseErrorItem> = emptyList(),
    val duplicatePrompt: DuplicatePromptState? = null,
    val snackbarMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as YuaApplication).container

    val settings: StateFlow<AppSettings> = container.settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val downloadTasks: StateFlow<List<DownloadTaskEntity>> = container.downloadOrchestrator.tasksFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _historyQuery = MutableStateFlow("")
    val historyQuery: StateFlow<String> = _historyQuery.asStateFlow()

    val historyItems: StateFlow<List<HistoryEntity>> = combine(
        container.downloadOrchestrator.historyFlow,
        _historyQuery
    ) { all, q ->
        val trimmed = q.trim()
        if (trimmed.isEmpty()) all
        else all.filter {
            it.title.contains(trimmed, ignoreCase = true) ||
                it.authorName.contains(trimmed, ignoreCase = true) ||
                it.sourceUrl.contains(trimmed, ignoreCase = true)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _homeState = MutableStateFlow(HomeUiState())
    val homeState: StateFlow<HomeUiState> = _homeState.asStateFlow()

    private val _accountStatus = MutableStateFlow(AccountStatusState())
    val accountStatus: StateFlow<AccountStatusState> = _accountStatus.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    init {
        refreshAccountStatus()
        viewModelScope.launch {
            val currentSettings = container.settingsRepository.settingsFlow.first()
            if (currentSettings.autoCheckUpdates) {
                checkForUpdates(silentIfUpToDate = true)
            }
        }
    }

    fun updateInputText(text: String) {
        _homeState.value = _homeState.value.copy(inputText = text)
    }

    fun clearInputAndResults() {
        _homeState.value = HomeUiState()
    }

    fun consumeSnackbar() {
        _homeState.value = _homeState.value.copy(snackbarMessage = null)
    }

    fun dismissDuplicatePrompt() {
        _homeState.value = _homeState.value.copy(duplicatePrompt = null)
    }

    fun handleIncomingShareText(sharedText: String) {
        if (sharedText.isBlank()) return
        _homeState.value = _homeState.value.copy(inputText = sharedText)
        parseInput()
    }

    fun parseInput() {
        val raw = _homeState.value.inputText.trim()
        if (raw.isEmpty()) return

        viewModelScope.launch {
            _homeState.value = _homeState.value.copy(
                isParsing = true,
                parseErrors = emptyList(),
                parsedItems = emptyList(),
                selectedFormatIds = emptyMap()
            )

            val parsedUrls = ShareTextUrlExtractor.parseBatch(raw)
            if (parsedUrls.isEmpty()) {
                _homeState.value = _homeState.value.copy(
                    isParsing = false,
                    parseErrors = listOf(ParseErrorItem(raw.take(80), "No valid Douyin or Weibo URL detected."))
                )
                return@launch
            }

            val currentSettings = settings.value
            val selectionConfig = MediaFormatSelector.SelectionConfig(
                qualityPreference = currentSettings.qualityPreference,
                codecPreference = currentSettings.codecPreference
            )

            val results = withContext(Dispatchers.IO) {
                parsedUrls.map { parsed ->
                    async {
                        parsed.rawUrl to when (parsed.platform) {
                            Platform.DOUYIN -> container.douyinExtractor.extract(parsed.rawUrl)
                            Platform.WEIBO -> container.weiboExtractor.extract(parsed.rawUrl)
                            Platform.UNKNOWN -> container.douyinExtractor.extract(parsed.rawUrl)
                        }
                    }
                }.awaitAll()
            }

            val items = mutableListOf<MediaItem>()
            val errors = mutableListOf<ParseErrorItem>()
            val selectedMap = mutableMapOf<String, String>()

            for ((srcUrl, res) in results) {
                when (res) {
                    is ExtractionResult.Success -> {
                        for (item in res.items) {
                            val ranked = container.formatSelector.rankFormats(item.formats, selectionConfig)
                            val updatedItem = item.copy(formats = ranked)
                            items += updatedItem
                            ranked.firstOrNull()?.let { best ->
                                selectedMap[itemKey(updatedItem)] = best.id
                            }
                        }
                    }
                    is ExtractionResult.Failure -> {
                        errors += ParseErrorItem(srcUrl, res.error.message)
                    }
                }
            }

            _homeState.value = _homeState.value.copy(
                isParsing = false,
                parsedItems = items,
                selectedFormatIds = selectedMap,
                parseErrors = errors
            )
        }
    }

    fun selectFormatForItem(item: MediaItem, formatId: String) {
        val updated = _homeState.value.selectedFormatIds.toMutableMap()
        updated[itemKey(item)] = formatId
        _homeState.value = _homeState.value.copy(selectedFormatIds = updated)
    }

    fun downloadItem(item: MediaItem, explicitFormat: MediaFormat? = null, allowDuplicate: Boolean = false) {
        val chosen = explicitFormat
            ?: item.formats.firstOrNull { it.id == _homeState.value.selectedFormatIds[itemKey(item)] }
            ?: item.formats.firstOrNull()
            ?: return

        viewModelScope.launch {
            when (val outcome = container.downloadOrchestrator.enqueue(item, chosen, allowDuplicate)) {
                is EnqueueOutcome.Enqueued -> {
                    _homeState.value = _homeState.value.copy(
                        duplicatePrompt = null,
                        snackbarMessage = "enqueued:${item.title.take(28)}"
                    )
                }
                is EnqueueOutcome.DuplicateInQueue -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "already_in_queue")
                }
                is EnqueueOutcome.DuplicateInHistory -> {
                    _homeState.value = _homeState.value.copy(
                        duplicatePrompt = DuplicatePromptState(item, chosen, outcome.fileName)
                    )
                }
            }
        }
    }

    fun downloadAllParsedItems() {
        val items = _homeState.value.parsedItems
        if (items.isEmpty()) return
        viewModelScope.launch {
            var count = 0
            for (item in items) {
                val chosen = item.formats.firstOrNull { it.id == _homeState.value.selectedFormatIds[itemKey(item)] }
                    ?: item.formats.firstOrNull()
                    ?: continue
                val res = container.downloadOrchestrator.enqueue(item, chosen, allowDuplicateHistory = true)
                if (res is EnqueueOutcome.Enqueued) count++
            }
            if (count > 0) {
                _homeState.value = _homeState.value.copy(snackbarMessage = "batch:$count")
            }
        }
    }

    // Download controls
    fun pauseDownload(taskId: String) = container.downloadOrchestrator.pauseTask(taskId)
    fun resumeDownload(taskId: String) = container.downloadOrchestrator.resumeTask(taskId)
    fun retryDownload(taskId: String) = container.downloadOrchestrator.retryTask(taskId)
    fun cancelDownload(taskId: String) = container.downloadOrchestrator.cancelTask(taskId)
    fun clearFinishedDownloads() {
        viewModelScope.launch { container.downloadOrchestrator.clearCompletedTasks() }
    }

    // History controls
    fun updateHistoryQuery(query: String) {
        _historyQuery.value = query
    }

    fun deleteHistory(id: String, alsoDeleteFile: Boolean) {
        viewModelScope.launch { container.downloadOrchestrator.deleteHistoryItem(id, alsoDeleteFile) }
    }

    // Settings controls
    fun setQualityPreference(pref: QualityPreference) = viewModelScope.launch { container.settingsRepository.setQualityPreference(pref) }
    fun setCodecPreference(pref: CodecPreference) = viewModelScope.launch { container.settingsRepository.setCodecPreference(pref) }
    fun setStorageMediaStore() = viewModelScope.launch { container.settingsRepository.setStorageMediaStore() }
    fun setStorageSafUri(uri: String) = viewModelScope.launch { container.settingsRepository.setStorageSafUri(uri) }
    fun setFilenameTemplate(tpl: String) = viewModelScope.launch { container.settingsRepository.setFilenameTemplate(tpl) }
    fun setMaxConcurrent(count: Int) = viewModelScope.launch { container.settingsRepository.setMaxConcurrentDownloads(count) }
    fun setWifiOnly(enabled: Boolean) = viewModelScope.launch { container.settingsRepository.setWifiOnlyDownloads(enabled) }
    fun setLanguage(lang: AppLanguage) = viewModelScope.launch { container.settingsRepository.setAppLanguage(lang) }
    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { container.settingsRepository.setThemeMode(mode) }
    fun setDynamicColor(enabled: Boolean) = viewModelScope.launch { container.settingsRepository.setDynamicColor(enabled) }
    fun setUpdateChannel(channel: UpdateChannel) = viewModelScope.launch { container.settingsRepository.setUpdateChannel(channel) }
    fun setAutoCheckUpdates(enabled: Boolean) = viewModelScope.launch { container.settingsRepository.setAutoCheckUpdates(enabled) }

    // Accounts & Private PAT
    fun refreshAccountStatus() {
        viewModelScope.launch {
            _accountStatus.value = AccountStatusState(
                douyinSignedIn = container.secureVault.hasCookies(Platform.DOUYIN),
                weiboSignedIn = container.secureVault.hasCookies(Platform.WEIBO),
                hasGitHubPat = container.secureVault.hasToken()
            )
        }
    }

    fun signOutPlatform(platform: Platform) {
        viewModelScope.launch {
            container.secureVault.clearCookies(platform)
            PlatformLoginActivity.clearWebViewCookies()
            refreshAccountStatus()
        }
    }

    fun saveGitHubPat(token: String) {
        viewModelScope.launch {
            container.secureVault.saveReadOnlyToken(token)
            refreshAccountStatus()
        }
    }

    fun clearGitHubPat() {
        viewModelScope.launch {
            container.secureVault.clearToken()
            refreshAccountStatus()
        }
    }

    // In-app updates
    fun checkForUpdates(silentIfUpToDate: Boolean = false) {
        viewModelScope.launch {
            if (!silentIfUpToDate) _updateState.value = UpdateUiState.Checking
            val channel = settings.value.updateChannel
            val res = container.updateManager.checkForUpdate(
                currentVersionName = BuildConfig.VERSION_NAME,
                currentVersionCode = BuildConfig.VERSION_CODE,
                channel = channel
            )
            _updateState.value = when (res) {
                is UpdateCheckResult.UpdateAvailable -> UpdateUiState.Available(res.release)
                is UpdateCheckResult.UpToDate -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.UpToDate(res.currentVersion, res.waitingForNewerStable)
                }
                is UpdateCheckResult.PrivateRepoAuthRequired -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.AuthRequired(res.message)
                }
                is UpdateCheckResult.Error -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.Error(res.message)
                }
            }
        }
    }

    fun downloadAndInstallUpdate(release: ReleaseUpdateInfo) {
        viewModelScope.launch {
            _updateState.value = UpdateUiState.Downloading(release, 0L, release.apkAsset.size)
            val updatesDir = File(getApplication<Application>().cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, release.apkAsset.name)
            val dl = container.updateManager.downloadAndVerifyApk(release, apkFile) { downloaded, total ->
                _updateState.value = UpdateUiState.Downloading(release, downloaded, total)
            }
            when (dl) {
                is UpdateDownloadResult.Verified -> {
                    _updateState.value = UpdateUiState.Verifying(release)
                    when (val install = container.apkInstaller.installVerifiedApk(dl.apkFile)) {
                        is InstallDispatchResult.DispatchedForUserConfirmation -> {
                            _updateState.value = UpdateUiState.ReadyForInstaller(
                                "SHA-256 & signing verified (${dl.sha256Hex.take(12)}…). System installer opened."
                            )
                        }
                        is InstallDispatchResult.Error -> {
                            dl.apkFile.delete()
                            _updateState.value = UpdateUiState.Error(install.reason)
                        }
                    }
                }
                is UpdateDownloadResult.ChecksumMismatch -> {
                    _updateState.value = UpdateUiState.Error(
                        "SHA-256 mismatch! Expected ${dl.expected.take(12)}…, got ${dl.actual.take(12)}…"
                    )
                }
                is UpdateDownloadResult.ChecksumUnavailable -> {
                    _updateState.value = UpdateUiState.Error(dl.message)
                }
                is UpdateDownloadResult.Failed -> {
                    _updateState.value = UpdateUiState.Error(dl.message)
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _updateState.value = UpdateUiState.Idle
    }

    companion object {
        fun itemKey(item: MediaItem): String = "${item.platform.name}:${item.id}"
    }
}
