package com.hmy0901.yuadl.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.AuthContext
import com.hmy0901.yuadl.core.model.DynamicRange
import com.hmy0901.yuadl.core.model.ExtractionNotice
import com.hmy0901.yuadl.core.model.ExtractionNoticeCode
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.MotionDownloadMode
import com.hmy0901.yuadl.core.model.MotionPhotoOutputMode
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.SafeDirectUrlPolicy
import com.hmy0901.yuadl.core.model.SelectionStrategy
import com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.media.DeviceEncoderCapabilities
import com.hmy0901.yuadl.media.RealEncoderProbeResult
import com.hmy0901.yuadl.ui.HomeUiState
import com.hmy0901.yuadl.ui.MainViewModel
import com.hmy0901.yuadl.ui.components.UiFormatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    selectionStrategy: SelectionStrategy,
    defaultMotionDownloadMode: MotionDownloadMode,
    defaultMotionOutputMode: MotionPhotoOutputMode,
    defaultSlideshowFitMode: SlideshowCanvasFitMode,
    defaultSlideshowAutoAspectStrategy: SlideshowAutoAspectStrategy,
    encoderCapabilities: DeviceEncoderCapabilities?,
    isExpandedScreen: Boolean,
    onInputChange: (String) -> Unit,
    onParseClick: () -> Unit,
    onClearClick: () -> Unit,
    onStrategyChange: (SelectionStrategy) -> Unit,
    onSelectFormat: (MediaItem, String) -> Unit,
    onDownloadItem: (MediaItem, MediaFormat?) -> Unit,
    onDownloadCover: (MediaItem) -> Unit,
    onDirectUrlCopied: (Boolean, String) -> Unit,
    onCopyFullCaption: () -> Unit,
    onDownloadAll: () -> Unit,
    onTogglePhotoSelect: (MediaItem, String) -> Unit,
    onSelectAllPhotos: (MediaItem) -> Unit,
    onClearPhotoSelection: (MediaItem) -> Unit,
    onSelectPhotoVariant: (String, String) -> Unit,
    onDownloadPhotos: (MediaItem, List<PhotoAsset>, MotionDownloadMode?) -> Unit,
    onDownloadAudio: (MediaItem, AudioAsset) -> Unit,
    onComposeSlideshow: (MediaItem, List<PhotoAsset>, AudioAsset?, SlideshowComposeOptions) -> Unit,
    onSlideshowFitModeSelected: (SlideshowCanvasFitMode) -> Unit,
    onSlideshowAutoAspectStrategySelected: (SlideshowAutoAspectStrategy) -> Unit,
    onBuildSlideshowPreviewPlan: (List<PhotoDimension>, SlideshowComposeOptions, Long?, Triple<Int, Int, String>?) -> SlideshowPlan,
    onProbeSlideshowEncoder: suspend (EncoderConstraint, Int, Int, Int, Int) -> RealEncoderProbeResult,
    onConfirmDuplicateDownload: () -> Unit,
    onDismissDuplicate: () -> Unit
) {
    var pickerItem by remember { mutableStateOf<MediaItem?>(null) }
    var lightboxState by remember { mutableStateOf<Pair<MediaItem, Int>?>(null) }
    var composerState by remember { mutableStateOf<Pair<MediaItem, List<PhotoAsset>>?>(null) }
    val clipboard = LocalClipboardManager.current

    val copyDirectUrlSafely: (MediaFormat) -> Unit = { fmt ->
        val safety = SafeDirectUrlPolicy.evaluate(fmt.videoUrl, fmt.httpHeaders)
        if (safety.isSafe) {
            clipboard.setText(AnnotatedString(fmt.videoUrl))
            onDirectUrlCopied(true, "video")
        } else {
            onDirectUrlCopied(false, "video")
        }
    }

    val copyAudioUrlSafely: (AudioAsset) -> Unit = { audio ->
        val safety = SafeDirectUrlPolicy.evaluate(audio.url, audio.httpHeaders)
        if (safety.isSafe) {
            clipboard.setText(AnnotatedString(audio.url))
            onDirectUrlCopied(true, "audio")
        } else {
            onDirectUrlCopied(false, "audio")
        }
    }

    val copyPhotoUrlSafely: (ImageVariant) -> Unit = { variant ->
        val safety = SafeDirectUrlPolicy.evaluate(variant.url, variant.httpHeaders)
        if (safety.isSafe) {
            clipboard.setText(AnnotatedString(variant.url))
            onDirectUrlCopied(true, "photo")
        } else {
            onDirectUrlCopied(false, "photo")
        }
    }

    if (isExpandedScreen) {
        // Two-pane tablet layout (Galaxy Tab S9 / large screens)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight()
            ) {
                InputPanel(
                    state = state,
                    selectionStrategy = selectionStrategy,
                    onInputChange = onInputChange,
                    onParseClick = onParseClick,
                    onClearClick = onClearClick,
                    onStrategyChange = onStrategyChange
                )
            }
            Box(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight()
            ) {
                ResultsPanel(
                    state = state,
                    defaultMotionDownloadMode = defaultMotionDownloadMode,
                    defaultMotionOutputMode = defaultMotionOutputMode,
                    onOpenPicker = { pickerItem = it },
                    onDownloadItem = onDownloadItem,
                    onDownloadCover = onDownloadCover,
                    onCopyDirectUrl = copyDirectUrlSafely,
                    onDownloadAll = onDownloadAll,
                    onTogglePhotoSelect = onTogglePhotoSelect,
                    onSelectAllPhotos = onSelectAllPhotos,
                    onClearPhotoSelection = onClearPhotoSelection,
                    onOpenPhotoPreview = { item, idx -> lightboxState = item to idx },
                    onDownloadPhotos = onDownloadPhotos,
                    onDownloadAudio = onDownloadAudio,
                    onCopyAudioUrl = copyAudioUrlSafely,
                    onOpenSlideshowComposer = { item, photos -> composerState = item to photos },
                    onCopyFullCaption = onCopyFullCaption
                )
            }
        }
    } else {
        // Phone single-column layout (Galaxy S25 Ultra / phones)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                InputPanel(
                    state = state,
                    selectionStrategy = selectionStrategy,
                    onInputChange = onInputChange,
                    onParseClick = onParseClick,
                    onClearClick = onClearClick,
                    onStrategyChange = onStrategyChange
                )
            }
            if (state.parseErrors.isNotEmpty()) {
                items(state.parseErrors) { err ->
                    ErrorNoticeCard(err.sourceUrl, err.message)
                }
            }
            if (state.parsedItems.isNotEmpty()) {
                item {
                    ResultsHeaderRow(
                        count = state.parsedItems.size,
                        onDownloadAll = onDownloadAll
                    )
                }
                items(state.parsedItems, key = { MainViewModel.itemKey(it) }) { item ->
                    val key = MainViewModel.itemKey(item)
                    val selectedId = state.selectedFormatIds[key]
                    val selectedFmt = item.formats.firstOrNull { it.id == selectedId } ?: item.formats.firstOrNull()
                    if (item.photos.isNotEmpty()) {
                        PhotoNoteCard(
                            item = item,
                            selectedPhotoIds = state.selectedPhotoIds[key].orEmpty(),
                            selectedPhotoVariantIds = state.selectedPhotoVariantIds,
                            selectedPlatformVideoFormat = selectedFmt,
                            defaultMotionDownloadMode = defaultMotionDownloadMode,
                            defaultMotionOutputMode = defaultMotionOutputMode,
                            onTogglePhotoSelect = { pid -> onTogglePhotoSelect(item, pid) },
                            onSelectAllPhotos = { onSelectAllPhotos(item) },
                            onClearPhotoSelection = { onClearPhotoSelection(item) },
                            onOpenPhotoPreview = { idx -> lightboxState = item to idx },
                            onDownloadPhotos = { photos, mode -> onDownloadPhotos(item, photos, mode) },
                            onDownloadAudio = { audio -> onDownloadAudio(item, audio) },
                            onCopyAudioUrl = copyAudioUrlSafely,
                            onOpenPlatformVideoPicker = { pickerItem = item },
                            onDownloadPlatformVideo = { onDownloadItem(item, selectedFmt) },
                            onOpenSlideshowComposer = { photos -> composerState = item to photos },
                            onCopyFullCaption = onCopyFullCaption
                        )
                    } else {
                        MediaItemCard(
                            item = item,
                            selectedFormat = selectedFmt,
                            onChooseQuality = { pickerItem = item },
                            onDownloadBest = { onDownloadItem(item, selectedFmt) },
                            onDownloadCover = { onDownloadCover(item) },
                            onCopyDirectUrl = { selectedFmt?.let(copyDirectUrlSafely) },
                            onCopyFullCaption = onCopyFullCaption
                        )
                    }
                }
            } else if (!state.isParsing && state.parseErrors.isEmpty()) {
                item { EmptyHomeHintCard() }
            }
        }
    }

    pickerItem?.let { item ->
        val latestItem = state.parsedItems.firstOrNull { MainViewModel.itemKey(it) == MainViewModel.itemKey(item) } ?: item
        val selectedId = state.selectedFormatIds[MainViewModel.itemKey(latestItem)] ?: latestItem.formats.firstOrNull()?.id
        ModalBottomSheet(onDismissRequest = { pickerItem = null }) {
            FormatPickerSheetContent(
                item = latestItem,
                selectedFormatId = selectedId,
                onSelect = { fmt ->
                    onSelectFormat(latestItem, fmt.id)
                    pickerItem = null
                },
                onSelectAndDownload = { fmt ->
                    onSelectFormat(latestItem, fmt.id)
                    onDownloadItem(latestItem, fmt)
                    pickerItem = null
                },
                onCopyDirectUrl = copyDirectUrlSafely
            )
        }
    }

    lightboxState?.let { (lbItem, initIdx) ->
        val latestItem = state.parsedItems.firstOrNull { MainViewModel.itemKey(it) == MainViewModel.itemKey(lbItem) } ?: lbItem
        val key = MainViewModel.itemKey(latestItem)
        PhotoLightboxDialog(
            item = latestItem,
            initialIndex = initIdx,
            selectedPhotoIds = state.selectedPhotoIds[key].orEmpty(),
            selectedPhotoVariantIds = state.selectedPhotoVariantIds,
            defaultMotionDownloadMode = defaultMotionDownloadMode,
            onToggleSelect = { pid -> onTogglePhotoSelect(latestItem, pid) },
            onSelectVariant = onSelectPhotoVariant,
            onDownloadSingle = { photo, mode -> onDownloadPhotos(latestItem, listOf(photo), mode) },
            onCopyPhotoUrl = copyPhotoUrlSafely,
            onDismiss = { lightboxState = null }
        )
    }

    composerState?.let { (compItem, compPhotos) ->
        val latestItem = state.parsedItems.firstOrNull { MainViewModel.itemKey(it) == MainViewModel.itemKey(compItem) } ?: compItem
        ModalBottomSheet(onDismissRequest = { composerState = null }) {
            SlideshowComposerSheetContent(
                item = latestItem,
                photos = compPhotos,
                selectedPhotoVariantIds = state.selectedPhotoVariantIds,
                initialFitMode = defaultSlideshowFitMode,
                initialAutoAspectStrategy = defaultSlideshowAutoAspectStrategy,
                encoderCapabilities = encoderCapabilities,
                onFitModeSelected = onSlideshowFitModeSelected,
                onAutoAspectStrategySelected = onSlideshowAutoAspectStrategySelected,
                onBuildPreviewPlan = onBuildSlideshowPreviewPlan,
                onProbeRealEncoder = onProbeSlideshowEncoder,
                onStartCompose = { opts ->
                    onComposeSlideshow(latestItem, compPhotos, latestItem.audioTrack, opts)
                    composerState = null
                },
                onDismiss = { composerState = null }
            )
        }
    }

    state.duplicatePrompt?.let { dup ->
        AlertDialog(
            onDismissRequest = onDismissDuplicate,
            title = { Text(stringResource(R.string.home_duplicate_title)) },
            text = { Text(stringResource(R.string.home_duplicate_message, dup.existingFileName)) },
            confirmButton = {
                TextButton(onClick = onConfirmDuplicateDownload) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDuplicate) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InputPanel(
    state: HomeUiState,
    selectionStrategy: SelectionStrategy,
    onInputChange: (String) -> Unit,
    onParseClick: () -> Unit,
    onClearClick: () -> Unit,
    onStrategyChange: (SelectionStrategy) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.home_input_label),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedTextField(
                value = state.inputText,
                onValueChange = onInputChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.home_input_placeholder)) },
                minLines = 3,
                maxLines = 6
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val clip = clipboard.getText()?.text.orEmpty()
                        if (clip.isNotBlank()) {
                            onInputChange(if (state.inputText.isBlank()) clip else "${state.inputText}\n$clip")
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_paste))
                }
                OutlinedButton(
                    onClick = onClearClick,
                    enabled = state.inputText.isNotBlank() || state.parsedItems.isNotEmpty()
                ) {
                    Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_clear))
                }
            }
            Text(
                text = stringResource(R.string.home_strategy_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    SelectionStrategy.HIGHEST_OVERALL to R.string.strategy_overall,
                    SelectionStrategy.HIGHEST_VIDEO_BITRATE to R.string.strategy_video_bitrate,
                    SelectionStrategy.HIGHEST_COMPATIBILITY to R.string.strategy_compatibility
                ).forEach { (strategy, resId) ->
                    FilterChip(
                        selected = selectionStrategy == strategy,
                        onClick = { onStrategyChange(strategy) },
                        label = { Text(stringResource(resId)) }
                    )
                }
            }
            Button(
                onClick = onParseClick,
                enabled = state.inputText.isNotBlank() && !state.isParsing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_parse))
            }
            if (state.isParsing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.home_parsing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = stringResource(R.string.home_supported_platforms),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ResultsPanel(
    state: HomeUiState,
    defaultMotionDownloadMode: MotionDownloadMode,
    defaultMotionOutputMode: MotionPhotoOutputMode,
    onOpenPicker: (MediaItem) -> Unit,
    onDownloadItem: (MediaItem, MediaFormat?) -> Unit,
    onDownloadCover: (MediaItem) -> Unit,
    onCopyDirectUrl: (MediaFormat) -> Unit,
    onDownloadAll: () -> Unit,
    onTogglePhotoSelect: (MediaItem, String) -> Unit,
    onSelectAllPhotos: (MediaItem) -> Unit,
    onClearPhotoSelection: (MediaItem) -> Unit,
    onOpenPhotoPreview: (MediaItem, Int) -> Unit,
    onDownloadPhotos: (MediaItem, List<PhotoAsset>, MotionDownloadMode?) -> Unit,
    onDownloadAudio: (MediaItem, AudioAsset) -> Unit,
    onCopyAudioUrl: (AudioAsset) -> Unit,
    onOpenSlideshowComposer: (MediaItem, List<PhotoAsset>) -> Unit,
    onCopyFullCaption: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        if (state.parseErrors.isNotEmpty()) {
            items(state.parseErrors) { err ->
                ErrorNoticeCard(err.sourceUrl, err.message)
            }
        }
        if (state.parsedItems.isNotEmpty()) {
            item {
                ResultsHeaderRow(count = state.parsedItems.size, onDownloadAll = onDownloadAll)
            }
            items(state.parsedItems, key = { MainViewModel.itemKey(it) }) { item ->
                val key = MainViewModel.itemKey(item)
                val selectedId = state.selectedFormatIds[key]
                val selectedFmt = item.formats.firstOrNull { it.id == selectedId } ?: item.formats.firstOrNull()
                if (item.photos.isNotEmpty()) {
                    PhotoNoteCard(
                        item = item,
                        selectedPhotoIds = state.selectedPhotoIds[key].orEmpty(),
                        selectedPhotoVariantIds = state.selectedPhotoVariantIds,
                        selectedPlatformVideoFormat = selectedFmt,
                        defaultMotionDownloadMode = defaultMotionDownloadMode,
                        defaultMotionOutputMode = defaultMotionOutputMode,
                        onTogglePhotoSelect = { pid -> onTogglePhotoSelect(item, pid) },
                        onSelectAllPhotos = { onSelectAllPhotos(item) },
                        onClearPhotoSelection = { onClearPhotoSelection(item) },
                        onOpenPhotoPreview = { idx -> onOpenPhotoPreview(item, idx) },
                        onDownloadPhotos = { photos, mode -> onDownloadPhotos(item, photos, mode) },
                        onDownloadAudio = { audio -> onDownloadAudio(item, audio) },
                        onCopyAudioUrl = onCopyAudioUrl,
                        onOpenPlatformVideoPicker = { onOpenPicker(item) },
                        onDownloadPlatformVideo = { onDownloadItem(item, selectedFmt) },
                        onOpenSlideshowComposer = { photos -> onOpenSlideshowComposer(item, photos) },
                        onCopyFullCaption = onCopyFullCaption
                    )
                } else {
                    MediaItemCard(
                        item = item,
                        selectedFormat = selectedFmt,
                        onChooseQuality = { onOpenPicker(item) },
                        onDownloadBest = { onDownloadItem(item, selectedFmt) },
                        onDownloadCover = { onDownloadCover(item) },
                        onCopyDirectUrl = { selectedFmt?.let(onCopyDirectUrl) },
                        onCopyFullCaption = onCopyFullCaption
                    )
                }
            }
        } else if (!state.isParsing && state.parseErrors.isEmpty()) {
            item { EmptyHomeHintCard() }
        }
    }
}

@Composable
private fun ResultsHeaderRow(count: Int, onDownloadAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = stringResource(R.string.home_parse_results, count),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        if (count > 1) {
            FilledTonalButton(onClick = onDownloadAll) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_download_all))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaItemCard(
    item: MediaItem,
    selectedFormat: MediaFormat?,
    onChooseQuality: () -> Unit,
    onDownloadBest: () -> Unit,
    onDownloadCover: () -> Unit,
    onCopyDirectUrl: () -> Unit,
    onCopyFullCaption: () -> Unit
) {
    val context = LocalContext.current
    val unknown = stringResource(R.string.meta_unknown)

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                if (!item.coverUrl.isNullOrBlank()) {
                    val referer = when (item.platform) {
                        Platform.WEIBO -> "https://weibo.com/"
                        Platform.DOUYIN -> "https://www.douyin.com/"
                        Platform.UNKNOWN -> ""
                    }
                    val coverModel = remember(item.coverUrl, referer) {
                        ImageRequest.Builder(context)
                            .data(item.coverUrl)
                            .apply { if (referer.isNotBlank()) addHeader("Referer", referer) }
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = coverModel,
                        contentDescription = item.title,
                        modifier = Modifier
                            .size(width = 96.dp, height = 112.dp)
                            .clip(RoundedCornerShape(10.dp)),
                        contentScale = ContentScale.Crop
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TintedPill(
                            text = when (item.platform) {
                                Platform.DOUYIN -> stringResource(R.string.platform_douyin)
                                Platform.WEIBO -> stringResource(R.string.platform_weibo)
                                Platform.UNKNOWN -> stringResource(R.string.platform_unknown)
                            },
                            isPrimary = false
                        )
                        TintedPill(
                            text = when (item.authContext) {
                                AuthContext.ANONYMOUS -> stringResource(R.string.auth_anonymous)
                                AuthContext.AUTHENTICATED -> stringResource(R.string.auth_authenticated)
                            },
                            isPrimary = item.authContext == AuthContext.ANONYMOUS
                        )
                        if (selectedFormat?.isMasterSource == true) {
                            TintedPill(
                                text = stringResource(R.string.meta_master_badge),
                                isPrimary = true
                            )
                        }
                    }
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${item.authorName.ifBlank { unknown }} · ${UiFormatters.formatDuration(item.durationMs, unknown)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Full original post caption (expand/collapse + native partial SelectionContainer + Copy All)
            val fullCopy = item.description.ifBlank { item.title }
            if (fullCopy.isNotBlank()) {
                ExpandableCopySection(
                    copyText = fullCopy,
                    initiallyExpanded = false,
                    onCopied = onCopyFullCaption
                )
            }

            if (selectedFormat != null) {
                HorizontalDivider()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val resSrc = valueSourceLabel(selectedFormat.resolutionSource)
                    val resDisplay = if (selectedFormat.effectiveWidth != null && selectedFormat.effectiveHeight != null) {
                        "${selectedFormat.resolutionText} ($resSrc)"
                    } else {
                        unknown
                    }
                    MetaBadge(resDisplay)
                    MetaBadge(UiFormatters.formatFps(selectedFormat.effectiveFps, unknown))
                    MetaBadge(
                        if (selectedFormat.effectiveVideoCodec.name == "UNKNOWN") unknown
                        else selectedFormat.effectiveVideoCodec.displayName
                    )
                    selectedFormat.effectiveVideoBitDepth?.takeIf { it >= 10 }?.let { depth ->
                        MetaBadge(stringResource(R.string.meta_bit_depth, depth))
                    }
                    dynamicRangeLabel(selectedFormat.effectiveDynamicRange)?.let { dr ->
                        MetaBadge(dr)
                    }
                    // Strictly separate verified video bitrate vs container total bitrate
                    val brText = if (selectedFormat.effectiveVideoBitrateBps != null) {
                        val vSrc = valueSourceLabel(selectedFormat.videoBitrateSource)
                        "${stringResource(R.string.meta_video_bitrate)} ${UiFormatters.formatBitrate(selectedFormat.effectiveVideoBitrateBps, unknown)} ($vSrc)"
                    } else {
                        val tSrc = valueSourceLabel(selectedFormat.bitrateSource)
                        "${stringResource(R.string.meta_bitrate)} ${UiFormatters.formatBitrate(selectedFormat.effectiveTotalBitrateBps, unknown)} ($tSrc)"
                    }
                    MetaBadge(brText)
                    selectedFormat.effectiveAudioBitrateBps?.let { abr ->
                        MetaBadge("${selectedFormat.effectiveAudioCodec.displayName} ${UiFormatters.formatBitrate(abr, unknown)}")
                    }
                    MetaBadge(UiFormatters.formatFileSize(selectedFormat.effectiveFileSizeBytes, unknown))
                    MetaBadge(
                        when (selectedFormat.watermarkStatus) {
                            WatermarkStatus.NO_WATERMARK -> stringResource(R.string.meta_no_watermark)
                            WatermarkStatus.HAS_WATERMARK -> stringResource(R.string.meta_has_watermark)
                            WatermarkStatus.UNKNOWN -> stringResource(R.string.meta_watermark_unknown)
                        }
                    )
                }
            }

            if (item.originTotalBitrateBps != null) {
                Text(
                    text = stringResource(
                        R.string.meta_origin_bitrate,
                        UiFormatters.formatBitrate(item.originTotalBitrateBps, unknown)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item.notices.forEach { notice ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(text = localizeExtractionNotice(notice), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onChooseQuality,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("${stringResource(R.string.action_choose_quality)} (${item.formats.size})")
                }
                Button(
                    onClick = onDownloadBest,
                    enabled = selectedFormat != null,
                    modifier = Modifier.weight(1.2f)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_download_best))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                if (!item.coverUrl.isNullOrBlank()) {
                    TextButton(onClick = onDownloadCover) {
                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_download_cover))
                    }
                }
                if (selectedFormat != null) {
                    TextButton(onClick = onCopyDirectUrl) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_copy_direct_url))
                    }
                }
            }
        }
    }
}

@Composable
private fun TintedPill(text: String, isPrimary: Boolean) {
    Surface(
        color = if (isPrimary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (isPrimary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
private fun MetaBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun valueSourceLabel(source: ValueSource): String = when (source) {
    ValueSource.PROBED -> stringResource(R.string.meta_probed)
    ValueSource.DECLARED -> stringResource(R.string.meta_declared)
    ValueSource.ESTIMATED -> stringResource(R.string.meta_estimated)
    ValueSource.UNKNOWN -> stringResource(R.string.meta_unknown)
}

private fun dynamicRangeLabel(dr: DynamicRange): String? = when (dr) {
    DynamicRange.SDR -> "SDR"
    DynamicRange.HDR10 -> "HDR10"
    DynamicRange.HLG -> "HLG"
    DynamicRange.DOLBY_VISION -> "Dolby Vision"
    DynamicRange.HDR_GENERIC -> "HDR"
    DynamicRange.UNKNOWN -> null
}

@Composable
internal fun localizeExtractionNotice(notice: ExtractionNotice): String = when (notice.code) {
    ExtractionNoticeCode.MASTER_STREAM_DISCOVERED -> {
        if (!notice.detailArg.isNullOrBlank()) {
            stringResource(R.string.notice_master_discovered, notice.detailArg!!)
        } else {
            stringResource(R.string.notice_master_discovered_generic)
        }
    }
    ExtractionNoticeCode.LOGIN_MAY_UNLOCK_HIGHER_QUALITY -> stringResource(R.string.notice_login_may_unlock)
    ExtractionNoticeCode.FALLBACK_SHARE_ENDPOINT_USED -> stringResource(R.string.notice_fallback_share_used)
    ExtractionNoticeCode.WATERMARK_FREE_UNAVAILABLE -> stringResource(R.string.notice_watermark_free_unavailable)
    ExtractionNoticeCode.MULTI_VIDEO_POST_DETECTED ->
        stringResource(R.string.notice_multi_video_detected, notice.detailArg ?: "2+")
    ExtractionNoticeCode.SOME_FORMATS_UNPROBED -> stringResource(R.string.notice_some_unprobed)
    ExtractionNoticeCode.PARTIAL_MOOV_PROBED -> stringResource(R.string.notice_partial_moov)
    ExtractionNoticeCode.PHOTO_POST_NO_PLATFORM_VIDEO -> stringResource(R.string.notice_photo_no_platform_video)
    ExtractionNoticeCode.DOUYIN_PARTIAL_ORIGINAL_IMAGES ->
        stringResource(R.string.notice_douyin_partial_original_images, notice.detailArg ?: "")
    ExtractionNoticeCode.MIXED_MEDIA_POST_DETECTED ->
        stringResource(R.string.notice_mixed_media_detected, notice.detailArg ?: "")
    ExtractionNoticeCode.MOTION_PHOTOS_DETECTED ->
        stringResource(R.string.notice_motion_photos_detected, notice.detailArg ?: "")
    ExtractionNoticeCode.MOTION_PHOTO_SOURCE_UNAVAILABLE ->
        stringResource(R.string.notice_motion_photo_unavailable, notice.detailArg ?: "")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormatPickerSheetContent(
    item: MediaItem,
    selectedFormatId: String?,
    onSelect: (MediaFormat) -> Unit,
    onSelectAndDownload: (MediaFormat) -> Unit,
    onCopyDirectUrl: (MediaFormat) -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.meta_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(item.formats, key = { it.id }) { fmt ->
                val isSelected = fmt.id == selectedFormatId
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(fmt) },
                    border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.HighQuality, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(
                                    text = fmt.formatLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (fmt.isRecommended) {
                                AssistChip(
                                    onClick = { onSelectAndDownload(fmt) },
                                    label = { Text(stringResource(R.string.meta_recommended)) },
                                    leadingIcon = { Icon(Icons.Default.CheckCircle, null, Modifier.size(14.dp)) }
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (fmt.isMasterSource) {
                                TintedPill(stringResource(R.string.meta_master_badge), isPrimary = true)
                            }
                            fmt.effectiveVideoBitDepth?.takeIf { it >= 10 }?.let { depth ->
                                TintedPill(stringResource(R.string.meta_bit_depth, depth), isPrimary = false)
                            }
                        }
                        val resSrc = valueSourceLabel(fmt.resolutionSource)
                        val resText = if (fmt.effectiveWidth != null && fmt.effectiveHeight != null) {
                            "${fmt.resolutionText} ($resSrc)"
                        } else unknown
                        val vCodecText = if (fmt.effectiveVideoCodec.name == "UNKNOWN") unknown else fmt.effectiveVideoCodec.displayName
                        val aCodecText = if (fmt.effectiveAudioCodec.name == "UNKNOWN") unknown else fmt.effectiveAudioCodec.displayName
                        Text(
                            text = "${stringResource(R.string.meta_resolution)}: $resText · ${UiFormatters.formatFps(fmt.effectiveFps, unknown)} · $vCodecText / $aCodecText",
                            style = MaterialTheme.typography.bodySmall
                        )
                        val vBrSrc = valueSourceLabel(fmt.videoBitrateSource)
                        val tBrSrc = valueSourceLabel(fmt.bitrateSource)
                        Text(
                            text = "${stringResource(R.string.meta_video_bitrate)}: ${UiFormatters.formatBitrate(fmt.effectiveVideoBitrateBps, unknown)} ($vBrSrc) · " +
                                "${stringResource(R.string.meta_audio_bitrate)}: ${UiFormatters.formatBitrate(fmt.effectiveAudioBitrateBps, unknown)} · " +
                                "${stringResource(R.string.meta_bitrate)}: ${UiFormatters.formatBitrate(fmt.effectiveTotalBitrateBps, unknown)} ($tBrSrc)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val drText = dynamicRangeLabel(fmt.effectiveDynamicRange) ?: unknown
                        Text(
                            text = "${stringResource(R.string.meta_hdr)}: $drText · ${fmt.effectiveContainer ?: unknown} · ${stringResource(R.string.meta_size)}: ${UiFormatters.formatFileSize(fmt.effectiveFileSizeBytes, unknown)} · ${
                                when (fmt.watermarkStatus) {
                                    WatermarkStatus.NO_WATERMARK -> stringResource(R.string.meta_no_watermark)
                                    WatermarkStatus.HAS_WATERMARK -> stringResource(R.string.meta_has_watermark)
                                    WatermarkStatus.UNKNOWN -> stringResource(R.string.meta_watermark_unknown)
                                }
                            }",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                        ) {
                            TextButton(onClick = { onCopyDirectUrl(fmt) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_copy_direct_url))
                            }
                            TextButton(onClick = { onSelectAndDownload(fmt) }) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_download_this))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorNoticeCard(sourceUrl: String, message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = sourceUrl,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
private fun EmptyHomeHintCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Default.HighQuality,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.home_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
