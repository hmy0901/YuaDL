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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HighQuality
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.model.WatermarkStatus
import com.hmy0901.yuadl.ui.HomeUiState
import com.hmy0901.yuadl.ui.MainViewModel
import com.hmy0901.yuadl.ui.components.UiFormatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    isExpandedScreen: Boolean,
    onInputChange: (String) -> Unit,
    onParseClick: () -> Unit,
    onClearClick: () -> Unit,
    onSelectFormat: (MediaItem, String) -> Unit,
    onDownloadItem: (MediaItem, MediaFormat?) -> Unit,
    onDownloadAll: () -> Unit,
    onConfirmDuplicateDownload: () -> Unit,
    onDismissDuplicate: () -> Unit
) {
    var pickerItem by remember { mutableStateOf<MediaItem?>(null) }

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
                    onInputChange = onInputChange,
                    onParseClick = onParseClick,
                    onClearClick = onClearClick
                )
            }
            Box(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight()
            ) {
                ResultsPanel(
                    state = state,
                    onOpenPicker = { pickerItem = it },
                    onDownloadItem = onDownloadItem,
                    onDownloadAll = onDownloadAll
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
                    onInputChange = onInputChange,
                    onParseClick = onParseClick,
                    onClearClick = onClearClick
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
                    val selectedId = state.selectedFormatIds[MainViewModel.itemKey(item)]
                    val selectedFmt = item.formats.firstOrNull { it.id == selectedId } ?: item.formats.firstOrNull()
                    MediaItemCard(
                        item = item,
                        selectedFormat = selectedFmt,
                        onChooseQuality = { pickerItem = item },
                        onDownloadBest = { onDownloadItem(item, selectedFmt) }
                    )
                }
            } else if (!state.isParsing && state.parseErrors.isEmpty()) {
                item { EmptyHomeHintCard() }
            }
        }
    }

    pickerItem?.let { item ->
        val selectedId = state.selectedFormatIds[MainViewModel.itemKey(item)] ?: item.formats.firstOrNull()?.id
        ModalBottomSheet(onDismissRequest = { pickerItem = null }) {
            FormatPickerSheetContent(
                item = item,
                selectedFormatId = selectedId,
                onSelect = { fmt ->
                    onSelectFormat(item, fmt.id)
                    pickerItem = null
                },
                onSelectAndDownload = { fmt ->
                    onSelectFormat(item, fmt.id)
                    onDownloadItem(item, fmt)
                    pickerItem = null
                }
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

@Composable
private fun InputPanel(
    state: HomeUiState,
    onInputChange: (String) -> Unit,
    onParseClick: () -> Unit,
    onClearClick: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
    onOpenPicker: (MediaItem) -> Unit,
    onDownloadItem: (MediaItem, MediaFormat?) -> Unit,
    onDownloadAll: () -> Unit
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
                val selectedId = state.selectedFormatIds[MainViewModel.itemKey(item)]
                val selectedFmt = item.formats.firstOrNull { it.id == selectedId } ?: item.formats.firstOrNull()
                MediaItemCard(
                    item = item,
                    selectedFormat = selectedFmt,
                    onChooseQuality = { onOpenPicker(item) },
                    onDownloadBest = { onDownloadItem(item, selectedFmt) }
                )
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
    onDownloadBest: () -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val probedLabel = stringResource(R.string.meta_probed)
    val declaredLabel = stringResource(R.string.meta_declared)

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
                    AsyncImage(
                        model = item.coverUrl,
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
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = when (item.platform) {
                                Platform.DOUYIN -> stringResource(R.string.platform_douyin)
                                Platform.WEIBO -> stringResource(R.string.platform_weibo)
                                Platform.UNKNOWN -> stringResource(R.string.platform_unknown)
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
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

            if (selectedFormat != null) {
                HorizontalDivider()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val resSrc = when (selectedFormat.resolutionSource) {
                        ValueSource.PROBED -> probedLabel
                        ValueSource.DECLARED -> declaredLabel
                        ValueSource.UNKNOWN -> unknown
                    }
                    MetaBadge("${selectedFormat.resolutionText} ($resSrc)")
                    MetaBadge(UiFormatters.formatFps(selectedFormat.effectiveFps, unknown))
                    MetaBadge(selectedFormat.effectiveVideoCodec.displayName)
                    if (selectedFormat.effectiveDynamicRange.name != "UNKNOWN") {
                        MetaBadge(selectedFormat.effectiveDynamicRange.name)
                    }
                    MetaBadge(UiFormatters.formatBitrate(selectedFormat.effectiveTotalBitrateBps, unknown))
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
                        Text(text = notice.message, style = MaterialTheme.typography.bodySmall)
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
        }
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
private fun FormatPickerSheetContent(
    item: MediaItem,
    selectedFormatId: String?,
    onSelect: (MediaFormat) -> Unit,
    onSelectAndDownload: (MediaFormat) -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val probedLabel = stringResource(R.string.meta_probed)
    val declaredLabel = stringResource(R.string.meta_declared)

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
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.HighQuality, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(
                                    text = fmt.formatLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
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
                        val srcTag = when (fmt.resolutionSource) {
                            ValueSource.PROBED -> probedLabel
                            ValueSource.DECLARED -> declaredLabel
                            ValueSource.UNKNOWN -> unknown
                        }
                        Text(
                            text = "${stringResource(R.string.meta_resolution)}: ${fmt.resolutionText} ($srcTag) · ${UiFormatters.formatFps(fmt.effectiveFps, unknown)} · ${fmt.effectiveVideoCodec.displayName} / ${fmt.effectiveAudioCodec.displayName}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "${stringResource(R.string.meta_bitrate)}: ${UiFormatters.formatBitrate(fmt.effectiveTotalBitrateBps, unknown)} (V: ${UiFormatters.formatBitrate(fmt.effectiveVideoBitrateBps, unknown)} / A: ${UiFormatters.formatBitrate(fmt.effectiveAudioBitrateBps, unknown)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${stringResource(R.string.meta_hdr)}: ${fmt.effectiveDynamicRange.name} · ${fmt.effectiveContainer ?: unknown} · ${stringResource(R.string.meta_size)}: ${UiFormatters.formatFileSize(fmt.effectiveFileSizeBytes, unknown)} · ${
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
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { onSelectAndDownload(fmt) }) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.nav_downloads))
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
