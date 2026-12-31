package com.hmy0901.yuadl.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.database.HistoryEntity
import com.hmy0901.yuadl.service.DownloadOrchestrator
import com.hmy0901.yuadl.ui.components.UiFormatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    query: String,
    items: List<HistoryEntity>,
    onQueryChange: (String) -> Unit,
    onPlay: (HistoryEntity) -> Unit,
    onOpenCompanionVideo: (String) -> Unit = {},
    onShare: (HistoryEntity) -> Unit,
    onOpenOriginalUrl: (String) -> Unit,
    onReparseAndDownload: (String) -> Unit,
    onDeleteItems: (ids: List<String>, alsoDeleteFiles: Boolean) -> Unit,
    onCopyTextFeedback: () -> Unit,
    onCopyDiagnostics: (String) -> Unit,
    onExportDiagnostics: (suggestedName: String, sanitizedReport: String) -> Unit
) {
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var detailEntityId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteIds by remember { mutableStateOf<List<String>?>(null) }
    var alsoDeletePhysicalFiles by remember { mutableStateOf(false) }

    val validIds = remember(items) { items.map { it.id }.toSet() }
    val activeSelected = remember(selectedIds, validIds) { selectedIds.intersect(validIds) }
    if (activeSelected.size != selectedIds.size) {
        selectedIds = activeSelected
    }
    val inSelectionMode = activeSelected.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        if (inSelectionMode) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_cancel))
                        }
                        Text(
                            text = stringResource(R.string.selection_count_title, activeSelected.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { selectedIds = validIds }) {
                            Icon(Icons.Default.SelectAll, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_select_all))
                        }
                        TextButton(onClick = {
                            alsoDeletePhysicalFiles = false
                            pendingDeleteIds = activeSelected.toList()
                        }) {
                            Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.action_delete_selected, activeSelected.size),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.history_search_hint)) }
            )

            if (items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.history_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.selection_long_press_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(items, key = { it.id }) { entity ->
                        val isSelected = entity.id in activeSelected
                        HistoryItemCard(
                            entity = entity,
                            inSelectionMode = inSelectionMode,
                            isSelected = isSelected,
                            onCardClick = {
                                if (inSelectionMode) {
                                    selectedIds = if (isSelected) selectedIds - entity.id else selectedIds + entity.id
                                } else {
                                    detailEntityId = entity.id
                                }
                            },
                            onCardLongClick = {
                                selectedIds = if (isSelected) selectedIds - entity.id else selectedIds + entity.id
                            },
                            onPlay = { onPlay(entity) },
                            onShare = { onShare(entity) },
                            onDeleteClick = {
                                alsoDeletePhysicalFiles = false
                                pendingDeleteIds = listOf(entity.id)
                            }
                        )
                    }
                }
            }
        }
    }

    // Detail Bottom Sheet
    val detailEntity = detailEntityId?.let { id -> items.firstOrNull { it.id == id } }
    if (detailEntity != null) {
        ModalBottomSheet(onDismissRequest = { detailEntityId = null }) {
            HistoryDetailSheetContent(
                entity = detailEntity,
                onOpenMedia = onPlay,
                onOpenCompanionVideo = onOpenCompanionVideo,
                onShareMedia = onShare,
                onOpenOriginalUrl = onOpenOriginalUrl,
                onReparseAndDownload = { url ->
                    detailEntityId = null
                    onReparseAndDownload(url)
                },
                onDeleteRequest = { target ->
                    detailEntityId = null
                    alsoDeletePhysicalFiles = false
                    pendingDeleteIds = listOf(target.id)
                },
                onCopyTextFeedback = onCopyTextFeedback,
                onCopyDiagnostics = onCopyDiagnostics,
                onExportDiagnostics = onExportDiagnostics
            )
        }
    }

    // Safe Delete Dialog (default record-only; explicit opt-in checkbox to also delete unshared local files!)
    pendingDeleteIds?.let { ids ->
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = null },
            title = { Text(stringResource(R.string.history_batch_delete_title, ids.size)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.history_batch_delete_message),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = alsoDeletePhysicalFiles,
                            onCheckedChange = { alsoDeletePhysicalFiles = it }
                        )
                        Text(
                            text = stringResource(R.string.history_delete_also_files_checkbox),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (alsoDeletePhysicalFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteItems(ids, alsoDeletePhysicalFiles)
                    selectedIds = selectedIds - ids.toSet()
                    pendingDeleteIds = null
                }) {
                    Text(
                        text = if (alsoDeletePhysicalFiles) {
                            stringResource(R.string.history_delete_record_and_file_generic)
                        } else {
                            stringResource(R.string.history_delete_record_only_generic)
                        },
                        color = if (alsoDeletePhysicalFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun HistoryItemCard(
    entity: HistoryEntity,
    inSelectionMode: Boolean,
    isSelected: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val context = LocalContext.current
    val unknown = stringResource(R.string.meta_unknown)
    val mediaType = entity.mediaType.uppercase()
    val isMotionPhoto = mediaType == DownloadOrchestrator.MEDIA_TYPE_MOTION_PHOTO
    val isImage = mediaType == DownloadOrchestrator.MEDIA_TYPE_IMAGE
    val isAudio = mediaType == DownloadOrchestrator.MEDIA_TYPE_AUDIO
    val isSynth = entity.isLocallySynthesized || mediaType == DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onCardClick, onLongClick = onCardLongClick)
    ) {
        Surface(
            border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    if (inSelectionMode) {
                        Icon(
                            imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .size(22.dp)
                        )
                    }
                    if (!entity.coverUrl.isNullOrBlank()) {
                        val referer = if (entity.platform.equals("WEIBO", true)) "https://weibo.com/" else "https://www.douyin.com/"
                        val imgModel = remember(entity.coverUrl, referer) {
                            ImageRequest.Builder(context)
                                .data(entity.coverUrl)
                                .addHeader("Referer", referer)
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = imgModel,
                            contentDescription = entity.title,
                            modifier = Modifier
                                .size(width = 76.dp, height = 92.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val typePill = when {
                                isMotionPhoto -> stringResource(R.string.media_type_motion_photo)
                                isImage -> stringResource(R.string.media_type_image)
                                isAudio -> stringResource(R.string.media_type_audio)
                                isSynth -> stringResource(R.string.media_type_synth_video)
                                else -> stringResource(R.string.media_type_video)
                            }
                            Surface(
                                color = if (isSynth || isMotionPhoto) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = typePill,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSynth || isMotionPhoto) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                        Text(
                            text = entity.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val platformLabel = when (entity.platform.uppercase()) {
                            "DOUYIN" -> stringResource(R.string.platform_douyin)
                            "WEIBO" -> stringResource(R.string.platform_weibo)
                            else -> stringResource(R.string.platform_unknown)
                        }
                        Text(
                            text = "$platformLabel · ${entity.authorName.ifBlank { unknown }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = entity.fileName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Show ONLY metadata applicable to this media type (never video FPS/codec on images or audio!)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when {
                        isImage -> {
                            if (entity.width != null && entity.height != null) {
                                HistoryChip("${entity.width}x${entity.height}")
                            }
                            entity.container?.takeIf { it.isNotBlank() }?.let { HistoryChip(it.uppercase()) }
                            HistoryChip(UiFormatters.formatFileSize(entity.fileSizeBytes, unknown))
                        }
                        isAudio -> {
                            entity.durationMs?.takeIf { it > 0 }?.let {
                                HistoryChip(UiFormatters.formatDuration(it, unknown))
                            }
                            val aCodec = entity.audioCodec.takeIf { it.isNotBlank() && it != "UNKNOWN" && it != "NA" }
                            if (aCodec != null) HistoryChip(aCodec)
                            entity.container?.takeIf { it.isNotBlank() }?.let { HistoryChip(it.uppercase()) }
                            (entity.audioBitrateBps ?: entity.totalBitrateBps)?.takeIf { it > 0 }?.let {
                                HistoryChip(UiFormatters.formatBitrate(it, unknown))
                            }
                            HistoryChip(UiFormatters.formatFileSize(entity.fileSizeBytes, unknown))
                        }
                        else -> {
                            val res = if (entity.width != null && entity.height != null) "${entity.width}x${entity.height}" else unknown
                            val codecDisplay = when (entity.videoCodec.uppercase()) {
                                "HEVC" -> "HEVC (H.265)"
                                "H264" -> "H.264 (AVC)"
                                "AV1" -> "AV1"
                                "VP9" -> "VP9"
                                else -> unknown
                            }
                            HistoryChip(res)
                            HistoryChip(UiFormatters.formatFps(entity.fps, unknown))
                            HistoryChip(codecDisplay)
                            if (entity.dynamicRange != "UNKNOWN") HistoryChip(entity.dynamicRange)
                            val brDisplay = if ((entity.videoBitrateBps ?: 0L) > 0L) {
                                "${stringResource(R.string.meta_video_bitrate)} ${UiFormatters.formatBitrate(entity.videoBitrateBps, unknown)}"
                            } else {
                                UiFormatters.formatBitrate(entity.totalBitrateBps, unknown)
                            }
                            HistoryChip(brDisplay)
                            HistoryChip(UiFormatters.formatFileSize(entity.fileSizeBytes, unknown))
                        }
                    }
                    if (entity.metadataVerified) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(Icons.Default.Verified, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = stringResource(R.string.meta_verified_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(onClick = onPlay) {
                        Icon(
                            when {
                                isImage -> Icons.Default.Image
                                isAudio -> Icons.Default.MusicNote
                                else -> Icons.Default.PlayArrow
                            },
                            null,
                            Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (isImage) stringResource(R.string.action_view_media) else stringResource(R.string.action_play))
                    }
                    OutlinedButton(onClick = onShare) {
                        Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_share))
                    }
                    TextButton(onClick = onDeleteClick) {
                        Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryChip(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall
        )
    }
}
