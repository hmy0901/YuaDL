package com.hmy0901.yuadl.ui

import android.app.Application
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.YuaApplication
import com.hmy0901.yuadl.auth.PlatformLoginActivity
import com.hmy0901.yuadl.core.database.DownloadTaskEntity
import com.hmy0901.yuadl.core.database.HistoryEntity
import com.hmy0901.yuadl.core.downloader.FilenameFormatter
import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.ExtractionResult
import com.hmy0901.yuadl.core.model.ExtractorError
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.MotionDownloadMode
import com.hmy0901.yuadl.core.model.MotionPhotoOutputMode
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.SelectionStrategy
import com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.UpdateChannel
import com.hmy0901.yuadl.core.network.ShareTextUrlExtractor
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import com.hmy0901.yuadl.core.selector.MediaFormatSelector
import com.hmy0901.yuadl.core.updater.ReleaseUpdateInfo
import com.hmy0901.yuadl.core.updater.UpdateCheckResult
import com.hmy0901.yuadl.core.updater.UpdateDownloadResult
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.media.DeviceEncoderCapabilities
import com.hmy0901.yuadl.media.RealEncoderProbeResult
import com.hmy0901.yuadl.service.BackgroundSystemSnapshot
import com.hmy0901.yuadl.service.EnqueueOutcome
import com.hmy0901.yuadl.service.RetryOutcome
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
import okhttp3.Request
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
    val selectedPhotoIds: Map<String, Set<String>> = emptyMap(),
    val selectedPhotoVariantIds: Map<String, String> = emptyMap(),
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
                it.description.contains(trimmed, ignoreCase = true) ||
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

    private val _encoderCapabilities = MutableStateFlow<DeviceEncoderCapabilities?>(null)
    val encoderCapabilities: StateFlow<DeviceEncoderCapabilities?> = _encoderCapabilities.asStateFlow()

    private val _stagingCacheBytes = MutableStateFlow(0L)
    val stagingCacheBytes: StateFlow<Long> = _stagingCacheBytes.asStateFlow()

    private val _backgroundHealth = MutableStateFlow<BackgroundSystemSnapshot?>(null)
    val backgroundHealth: StateFlow<BackgroundSystemSnapshot?> = _backgroundHealth.asStateFlow()

    init {
        refreshAccountStatus()
        refreshStagingCacheSize()
        refreshBackgroundHealth()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { container.downloadOrchestrator.queryDeviceEncoderCapabilities() }
                .onSuccess { _encoderCapabilities.value = it }
        }
        viewModelScope.launch {
            val currentSettings = container.settingsRepository.settingsFlow.first()
            val now = System.currentTimeMillis()
            val intervalElapsed = (now - currentSettings.lastUpdateCheckEpochMs) >= AUTO_UPDATE_INTERVAL_MS
            if (currentSettings.autoCheckUpdates && intervalElapsed) {
                checkForUpdates(silentIfUpToDate = true, forceRefresh = false)
            }
        }
    }

    private fun appStr(resId: Int, vararg args: Any): String =
        ContextCompat.getContextForLanguage(getApplication()).getString(resId, *args)

    fun updateInputText(text: String) {
        _homeState.value = _homeState.value.copy(inputText = text)
    }

    fun clearInputAndResults() {
        _homeState.value = HomeUiState()
    }

    fun consumeSnackbar() {
        _homeState.value = _homeState.value.copy(snackbarMessage = null)
    }

    fun showSnackbar(messageKey: String) {
        _homeState.value = _homeState.value.copy(snackbarMessage = messageKey)
    }

    fun reparseFromUrl(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        _homeState.value = _homeState.value.copy(inputText = clean)
        parseInput()
    }

    fun dismissDuplicatePrompt() {
        _homeState.value = _homeState.value.copy(duplicatePrompt = null)
    }

    fun showDirectUrlSnackbar(isSafe: Boolean, kind: String = "video") {
        _homeState.value = _homeState.value.copy(
            snackbarMessage = if (isSafe) {
                when (kind) {
                    "audio" -> "audio_url_copied"
                    "photo" -> "photo_url_copied"
                    else -> "direct_url_copied"
                }
            } else {
                "direct_url_blocked"
            }
        )
    }

    fun togglePhotoSelection(item: MediaItem, photoId: String) {
        val key = itemKey(item)
        val currentMap = _homeState.value.selectedPhotoIds.toMutableMap()
        val currentSet = currentMap[key].orEmpty().toMutableSet()
        if (!currentSet.add(photoId)) {
            currentSet.remove(photoId)
        }
        currentMap[key] = currentSet
        _homeState.value = _homeState.value.copy(selectedPhotoIds = currentMap)
    }

    fun selectAllPhotos(item: MediaItem) {
        val key = itemKey(item)
        val currentMap = _homeState.value.selectedPhotoIds.toMutableMap()
        currentMap[key] = item.photos.map { it.id }.toSet()
        _homeState.value = _homeState.value.copy(selectedPhotoIds = currentMap)
    }

    fun clearPhotoSelection(item: MediaItem) {
        val key = itemKey(item)
        val currentMap = _homeState.value.selectedPhotoIds.toMutableMap()
        currentMap.remove(key)
        _homeState.value = _homeState.value.copy(selectedPhotoIds = currentMap)
    }

    fun selectPhotoVariant(photoId: String, variantId: String) {
        val updated = _homeState.value.selectedPhotoVariantIds.toMutableMap()
        updated[photoId] = variantId
        _homeState.value = _homeState.value.copy(selectedPhotoVariantIds = updated)
    }

    fun downloadPhotos(
        item: MediaItem,
        photos: List<PhotoAsset>,
        motionDownloadMode: MotionDownloadMode? = null,
        motionPhotoOutputMode: MotionPhotoOutputMode? = null
    ) {
        if (photos.isEmpty()) return
        val variantOverrides = buildPhotoVariantOverrides(photos)
        viewModelScope.launch {
            val outcome = container.downloadOrchestrator.enqueuePhotoBatch(
                item = item,
                photos = photos,
                variantOverrides = variantOverrides,
                allowDuplicateHistory = true,
                motionDownloadMode = motionDownloadMode,
                motionPhotoOutputMode = motionPhotoOutputMode
            )
            val msg = if (outcome.enqueuedCount > 0) {
                "photo_batch:${outcome.enqueuedCount}"
            } else {
                "photo_batch_dup"
            }
            _homeState.value = _homeState.value.copy(snackbarMessage = msg)
        }
    }

    fun downloadAudio(item: MediaItem, audio: AudioAsset) {
        viewModelScope.launch {
            when (container.downloadOrchestrator.enqueueAudioTrack(item, audio, allowDuplicateHistory = true)) {
                is EnqueueOutcome.Enqueued -> {
                    _homeState.value = _homeState.value.copy(
                        snackbarMessage = "enqueued:${audio.title.ifBlank { item.title }.take(28)}"
                    )
                }
                is EnqueueOutcome.DuplicateInQueue -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "already_in_queue")
                }
                is EnqueueOutcome.DuplicateInHistory -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "already_in_queue")
                }
            }
        }
    }

    fun composeLocalSlideshow(
        item: MediaItem,
        photos: List<PhotoAsset>,
        audio: AudioAsset?,
        options: SlideshowComposeOptions
    ) {
        if (photos.isEmpty()) return
        val variantOverrides = buildPhotoVariantOverrides(photos)
        viewModelScope.launch {
            when (container.downloadOrchestrator.enqueueLocalSlideshow(item, photos, variantOverrides, audio, options)) {
                is EnqueueOutcome.Enqueued -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "slideshow_enqueued")
                }
                is EnqueueOutcome.DuplicateInQueue -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "already_in_queue")
                }
                is EnqueueOutcome.DuplicateInHistory -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "already_in_queue")
                }
            }
        }
    }

    fun buildSlideshowPreviewPlan(
        photoDimensions: List<PhotoDimension>,
        options: SlideshowComposeOptions,
        audioDurationMs: Long?,
        rejectedRealProbeSize: Triple<Int, Int, String>? = null
    ): SlideshowPlan = container.downloadOrchestrator.buildSlideshowPreviewPlan(
        photoDimensions = photoDimensions,
        options = options,
        audioDurationMs = audioDurationMs,
        deviceCaps = _encoderCapabilities.value,
        rejectedRealProbeSize = rejectedRealProbeSize
    )

    suspend fun probeSlideshowEncoderConfigureStart(
        constraint: EncoderConstraint,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int
    ): RealEncoderProbeResult = container.downloadOrchestrator.probeSlideshowEncoderConfigureStart(
        constraint = constraint,
        width = width,
        height = height,
        fps = fps,
        bitrateBps = bitrateBps
    )

    private fun buildPhotoVariantOverrides(photos: List<PhotoAsset>): Map<String, ImageVariant> {
        val selections = _homeState.value.selectedPhotoVariantIds
        return photos.mapNotNull { p ->
            val chosenId = selections[p.id] ?: return@mapNotNull null
            val chosen = p.variants.firstOrNull { it.id == chosenId } ?: return@mapNotNull null
            p.id to chosen
        }.toMap()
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
                selectedFormatIds = emptyMap(),
                selectedPhotoIds = emptyMap(),
                selectedPhotoVariantIds = emptyMap()
            )

            val parsedUrls = ShareTextUrlExtractor.parseBatch(raw)
            if (parsedUrls.isEmpty()) {
                _homeState.value = _homeState.value.copy(
                    isParsing = false,
                    parseErrors = listOf(ParseErrorItem(raw.take(80), appStr(R.string.error_no_valid_url)))
                )
                return@launch
            }

            val currentSettings = settings.value
            val selectionConfig = buildSelectionConfig(currentSettings)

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
                            if (item.description.isNotBlank()) {
                                container.downloadOrchestrator.backfillCopyForParsedItem(
                                    platform = item.platform.name,
                                    itemId = item.id,
                                    fullDescription = item.description
                                )
                            }
                        }
                    }
                    is ExtractionResult.Failure -> {
                        errors += ParseErrorItem(srcUrl, localizeExtractorError(res.error))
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

    private fun buildSelectionConfig(s: AppSettings) = MediaFormatSelector.SelectionConfig(
        strategy = s.selectionStrategy,
        qualityPreference = s.qualityPreference,
        codecPreference = s.codecPreference
    )

    private fun rerankParsedItems(updatedSettings: AppSettings) {
        val currentItems = _homeState.value.parsedItems
        if (currentItems.isEmpty()) return
        val config = buildSelectionConfig(updatedSettings)
        val newSelected = mutableMapOf<String, String>()
        val reranked = currentItems.map { item ->
            val ranked = container.formatSelector.rankFormats(item.formats, config)
            ranked.firstOrNull()?.let { newSelected[itemKey(item)] = it.id }
            item.copy(formats = ranked)
        }
        _homeState.value = _homeState.value.copy(
            parsedItems = reranked,
            selectedFormatIds = newSelected
        )
    }

    fun selectFormatForItem(item: MediaItem, formatId: String) {
        val updated = _homeState.value.selectedFormatIds.toMutableMap()
        updated[itemKey(item)] = formatId
        _homeState.value = _homeState.value.copy(selectedFormatIds = updated)
    }

    fun downloadCover(item: MediaItem) {
        val coverUrl = item.coverUrl?.takeIf { it.startsWith("http", ignoreCase = true) } ?: return
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val referer = when (item.platform) {
                        Platform.WEIBO -> "https://weibo.com/"
                        Platform.DOUYIN -> "https://www.douyin.com/"
                        Platform.UNKNOWN -> ""
                    }
                    val reqBuilder = Request.Builder()
                        .url(coverUrl)
                        .header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
                        .get()
                    if (referer.isNotBlank()) reqBuilder.header("Referer", referer)

                    val (bytes, contentType) = container.httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val ct = resp.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                        val data = resp.body?.bytes() ?: error("Empty image body")
                        if (data.isEmpty()) error("Empty image body")
                        data to ct
                    }

                    val (mime, ext) = when {
                        contentType.contains("png", true) || coverUrl.contains(".png", true) -> "image/png" to "png"
                        contentType.contains("webp", true) || coverUrl.contains(".webp", true) -> "image/webp" to "webp"
                        else -> "image/jpeg" to "jpg"
                    }
                    val safeTitle = FilenameFormatter.sanitizePart(item.title, 48).ifBlank { item.id }
                    val platformTag = item.platform.name.lowercase()
                    val fileName = "${platformTag}_${safeTitle}_${item.id}_cover.$ext"
                    container.storageExporter.exportCoverImage(bytes, mime, fileName, settings.value)
                }
            }
            outcome.onSuccess { exported ->
                _homeState.value = _homeState.value.copy(
                    snackbarMessage = "cover_saved:${exported.finalFileName}"
                )
            }.onFailure { err ->
                _homeState.value = _homeState.value.copy(
                    snackbarMessage = "cover_failed:${err.message ?: "IO"}"
                )
            }
        }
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
                if (item.formats.isNotEmpty()) {
                    val chosen = item.formats.firstOrNull { it.id == _homeState.value.selectedFormatIds[itemKey(item)] }
                        ?: item.formats.firstOrNull()
                    if (chosen != null) {
                        val res = container.downloadOrchestrator.enqueue(item, chosen, allowDuplicateHistory = true)
                        if (res is EnqueueOutcome.Enqueued) count++
                    }
                }
                if (item.photos.isNotEmpty()) {
                    val selectedIds = _homeState.value.selectedPhotoIds[itemKey(item)].orEmpty()
                    val photosToDownload = if (selectedIds.isNotEmpty()) {
                        item.photos.filter { it.id in selectedIds }
                    } else {
                        item.photos
                    }
                    val batch = container.downloadOrchestrator.enqueuePhotoBatch(
                        item = item,
                        photos = photosToDownload,
                        variantOverrides = buildPhotoVariantOverrides(photosToDownload),
                        allowDuplicateHistory = true
                    )
                    count += batch.enqueuedCount
                }
            }
            if (count > 0) {
                _homeState.value = _homeState.value.copy(snackbarMessage = "batch:$count")
            }
        }
    }

    // Download controls
    fun pauseDownload(taskId: String) = container.downloadOrchestrator.pauseTask(taskId)
    fun resumeDownload(taskId: String) = container.downloadOrchestrator.resumeTask(taskId)
    fun retryDownload(taskId: String, onNeedsReparse: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            when (val outcome = container.downloadOrchestrator.retryTaskSafely(taskId)) {
                is RetryOutcome.RequiresReparse -> {
                    _homeState.value = _homeState.value.copy(snackbarMessage = "legacy_reparse_required")
                    onNeedsReparse?.invoke(outcome.url)
                }
                else -> Unit
            }
        }
    }
    fun cancelDownload(taskId: String) = container.downloadOrchestrator.cancelTask(taskId)
    fun cancelBatch(batchId: String) = container.downloadOrchestrator.cancelBatch(batchId)
    fun retryFailedBatch(batchId: String) = container.downloadOrchestrator.retryFailedInBatch(batchId)
    fun clearFinishedDownloads() {
        viewModelScope.launch {
            container.downloadOrchestrator.clearCompletedTasks()
            refreshStagingCacheSize()
        }
    }
    fun clearFailedDownloads() {
        viewModelScope.launch {
            val count = container.downloadOrchestrator.clearFailedTasks()
            refreshStagingCacheSize()
            if (count > 0) {
                _homeState.value = _homeState.value.copy(snackbarMessage = "cleared_failed:$count")
            }
        }
    }
    fun deleteDownloadTasks(taskIds: List<String>) {
        if (taskIds.isEmpty()) return
        viewModelScope.launch {
            container.downloadOrchestrator.deleteTasks(taskIds)
            refreshStagingCacheSize()
            _homeState.value = _homeState.value.copy(snackbarMessage = "deleted_tasks:${taskIds.size}")
        }
    }

    // Staging cache management (internal staging ONLY; never touches exported media!)
    fun refreshStagingCacheSize() {
        viewModelScope.launch {
            _stagingCacheBytes.value = container.downloadOrchestrator.getStagingCacheSizeBytes()
        }
    }

    fun refreshBackgroundHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { container.downloadOrchestrator.collectBackgroundHealthSnapshot() }
                .onSuccess { _backgroundHealth.value = it }
        }
    }

    fun onAppForegrounded() {
        container.downloadOrchestrator.onAppForegrounded()
        refreshBackgroundHealth()
        refreshStagingCacheSize()
    }

    fun clearStagingCache() {
        viewModelScope.launch {
            val freed = container.downloadOrchestrator.cleanupStagingCache()
            _stagingCacheBytes.value = container.downloadOrchestrator.getStagingCacheSizeBytes()
            _homeState.value = _homeState.value.copy(snackbarMessage = "staging_cleared:$freed")
        }
    }

    fun checkMediaExists(contentUri: String?, filePath: String?, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val exists = container.downloadOrchestrator.existsExportedMedia(contentUri, filePath)
            onResult(exists)
        }
    }

    // History controls
    fun updateHistoryQuery(query: String) {
        _historyQuery.value = query
    }

    fun deleteHistory(id: String, alsoDeleteFile: Boolean) {
        deleteHistoryItems(listOf(id), alsoDeleteFile)
    }

    fun deleteHistoryItems(ids: List<String>, alsoDeleteFiles: Boolean) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val report = container.downloadOrchestrator.deleteHistoryItems(ids, alsoDeleteFiles)
            val msg = when {
                !alsoDeleteFiles -> "history_deleted_records:${report.deletedRecords}"
                report.skippedSharedFiles > 0 -> "history_deleted_shared_kept:${report.deletedRecords}:${report.deletedFiles}:${report.skippedSharedFiles}"
                else -> "history_deleted_with_files:${report.deletedRecords}:${report.deletedFiles}"
            }
            _homeState.value = _homeState.value.copy(snackbarMessage = msg)
        }
    }

    // Settings controls
    fun setSelectionStrategy(strategy: SelectionStrategy) {
        viewModelScope.launch { container.settingsRepository.setSelectionStrategy(strategy) }
        rerankParsedItems(settings.value.copy(selectionStrategy = strategy))
    }

    fun setQualityPreference(pref: QualityPreference) {
        viewModelScope.launch { container.settingsRepository.setQualityPreference(pref) }
        rerankParsedItems(settings.value.copy(qualityPreference = pref))
    }

    fun setCodecPreference(pref: CodecPreference) {
        viewModelScope.launch { container.settingsRepository.setCodecPreference(pref) }
        rerankParsedItems(settings.value.copy(codecPreference = pref))
    }

    fun setStorageMediaStore() = viewModelScope.launch { container.settingsRepository.setStorageMediaStore() }
    fun setStorageSafUri(uri: String) = viewModelScope.launch { container.settingsRepository.setStorageSafUri(uri) }
    fun setFilenameTemplate(tpl: String) = viewModelScope.launch { container.settingsRepository.setFilenameTemplate(tpl) }
    fun setMaxConcurrent(count: Int) = viewModelScope.launch { container.settingsRepository.setMaxConcurrentDownloads(count) }
    fun setEnableSegmentedDownload(enabled: Boolean) = viewModelScope.launch { container.settingsRepository.setEnableSegmentedDownload(enabled) }
    fun setMotionDownloadMode(mode: MotionDownloadMode) = viewModelScope.launch { container.settingsRepository.setMotionDownloadMode(mode) }
    fun setMotionPhotoOutputMode(mode: MotionPhotoOutputMode) = viewModelScope.launch { container.settingsRepository.setMotionPhotoOutputMode(mode) }
    fun setPreferredSlideshowFitMode(mode: SlideshowCanvasFitMode) = viewModelScope.launch { container.settingsRepository.setPreferredSlideshowFitMode(mode) }
    fun setPreferredAutoAspectStrategy(strategy: SlideshowAutoAspectStrategy) = viewModelScope.launch { container.settingsRepository.setPreferredAutoAspectStrategy(strategy) }
    fun setWifiOnly(enabled: Boolean) = viewModelScope.launch { container.settingsRepository.setWifiOnlyDownloads(enabled) }
    fun setLanguage(lang: AppLanguage) = viewModelScope.launch { container.settingsRepository.setAppLanguage(lang) }
    fun syncLanguageFromSystem(lang: AppLanguage) {
        if (settings.value.appLanguage != lang) {
            viewModelScope.launch { container.settingsRepository.setAppLanguage(lang) }
        }
    }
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

    // In-app updates (Public GitHub Releases API by default; optional PAT fallback only on rate-limit/auth)
    fun checkForUpdates(silentIfUpToDate: Boolean = false, forceRefresh: Boolean = !silentIfUpToDate) {
        viewModelScope.launch {
            if (!silentIfUpToDate) _updateState.value = UpdateUiState.Checking
            val channel = settings.value.updateChannel
            val res = container.updateManager.checkForUpdate(
                currentVersionName = BuildConfig.VERSION_NAME,
                currentVersionCode = BuildConfig.VERSION_CODE,
                channel = channel,
                forceRefresh = forceRefresh
            )
            if (res is UpdateCheckResult.UpdateAvailable || res is UpdateCheckResult.UpToDate) {
                container.settingsRepository.setLastUpdateCheckEpochMs(System.currentTimeMillis())
            }
            _updateState.value = when (res) {
                is UpdateCheckResult.UpdateAvailable -> UpdateUiState.Available(res.release)
                is UpdateCheckResult.UpToDate -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.UpToDate(res.currentVersion, res.waitingForNewerStable)
                }
                is UpdateCheckResult.RateLimited -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.Error(appStr(R.string.update_rate_limited))
                }
                is UpdateCheckResult.PrivateRepoAuthRequired -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.AuthRequired(localizePrivateRepoAuth(res.message))
                }
                is UpdateCheckResult.Error -> {
                    if (silentIfUpToDate) UpdateUiState.Idle
                    else UpdateUiState.Error(appStr(R.string.update_error_generic, res.message))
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
                                appStr(R.string.update_installer_launched)
                            )
                        }
                        is InstallDispatchResult.Error -> {
                            dl.apkFile.delete()
                            _updateState.value = UpdateUiState.Error(install.reason)
                        }
                    }
                }
                is UpdateDownloadResult.ChecksumMismatch -> {
                    _updateState.value = UpdateUiState.Error(appStr(R.string.update_error_checksum_mismatch))
                }
                is UpdateDownloadResult.ChecksumUnavailable -> {
                    _updateState.value = UpdateUiState.Error(appStr(R.string.update_error_checksum_missing))
                }
                is UpdateDownloadResult.Failed -> {
                    _updateState.value = UpdateUiState.Error(appStr(R.string.update_error_generic, dl.message))
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _updateState.value = UpdateUiState.Idle
    }

    private fun localizeExtractorError(error: ExtractorError): String = when (error) {
        is ExtractorError.InvalidInput -> appStr(R.string.error_no_valid_url)
        is ExtractorError.UnsupportedUrl -> {
            if (error.message.contains("tiktok", ignoreCase = true)) {
                appStr(R.string.error_unsupported_tiktok)
            } else {
                appStr(R.string.error_unsupported_url)
            }
        }
        is ExtractorError.LoginRequired -> {
            val platformName = when (error.platform) {
                Platform.DOUYIN -> appStr(R.string.platform_douyin)
                Platform.WEIBO -> appStr(R.string.platform_weibo)
                Platform.UNKNOWN -> appStr(R.string.platform_unknown)
            }
            appStr(R.string.error_login_required, platformName)
        }
        is ExtractorError.ContentUnavailable -> appStr(R.string.error_content_unavailable)
        is ExtractorError.AccessRestricted -> appStr(R.string.error_access_restricted)
        is ExtractorError.RateLimited -> appStr(R.string.error_rate_limited)
        is ExtractorError.NetworkError -> appStr(R.string.error_network)
        is ExtractorError.ParseError -> appStr(R.string.error_parse_failed)
    }

    private fun localizePrivateRepoAuth(raw: String): String = when {
        raw.startsWith("PRIVATE_REPO_NO_TOKEN:") ->
            appStr(R.string.update_private_auth_missing, raw.substringAfter(':'))
        raw.startsWith("PRIVATE_REPO_INVALID_TOKEN:") ->
            appStr(R.string.update_private_auth_invalid, raw.substringAfter(':'))
        else -> raw
    }

    companion object {
        const val AUTO_UPDATE_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
        fun itemKey(item: MediaItem): String = "${item.platform.name}:${item.id}"
    }
}
