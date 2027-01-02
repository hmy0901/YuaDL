package com.hmy0901.yuadl.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.database.DownloadTaskEntity
import com.hmy0901.yuadl.core.database.HistoryEntity
import com.hmy0901.yuadl.core.model.DiagnosticsSanitizer
import com.hmy0901.yuadl.core.model.DownloadStatus
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.service.DownloadOrchestrator
import com.hmy0901.yuadl.ui.components.UiFormatters
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared full original copy component used across Home parse cards, Download Detail Sheet,
 * and History Detail Sheet:
 * - Preserves raw line breaks, Emoji, Hashtags, punctuation, and original script/language verbatim
 * - Supports expand/collapse, native partial text selection (SelectionContainer), and one-tap Copy All
 * - Honestly indicates legacy Beta.1–Beta.5 records missing saved copy with optional Re-parse backfill
 */
@Composable
internal fun ExpandableCopySection(
    copyText: String,
    isLegacyMissing: Boolean = false,
    initiallyExpanded: Boolean = false,
    onCopied: () -> Unit,
    onReparseBackfill: (() -> Unit)? = null
) {
    val clipboard = LocalClipboardManager.current
    var expanded by remember(copyText, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    val trimmed = copyText.trim()
    val needsToggle = trimmed.length > 140 || trimmed.count { it == '\n' } >= 3

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.copy_section_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (trimmed.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(trimmed))
                            onCopied()
                        }
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.copy_full_text), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (trimmed.isNotEmpty()) {
                SelectionContainer {
                    Text(
                        text = trimmed,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (expanded || !needsToggle) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (needsToggle) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (expanded) stringResource(R.string.copy_collapse)
                            else stringResource(R.string.copy_expand)
                        )
                    }
                }
            } else if (isLegacyMissing) {
                Text(
                    text = stringResource(R.string.copy_legacy_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (onReparseBackfill != null) {
                    OutlinedButton(onClick = onReparseBackfill) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_reparse_backfill))
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.copy_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadDetailSheetContent(
    task: DownloadTaskEntity,
    batchChildren: List<DownloadTaskEntity> = emptyList(),
    onOpenMedia: (uriOrPath: String, mime: String, mediaType: String) -> Unit,
    onShareMedia: (uriOrPath: String, mime: String, mediaType: String) -> Unit,
    onOpenOriginalUrl: (String) -> Unit,
    onReparseAndDownload: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onResumeTask: (String) -> Unit = {},
    onPauseTask: (String) -> Unit = {},
    onCancelTask: (String) -> Unit,
    onDeleteTask: (DownloadTaskEntity) -> Unit,
    onCopyTextFeedback: () -> Unit,
    onCopyDiagnostics: (String) -> Unit,
    onExportDiagnostics: (suggestedName: String, sanitizedReport: String) -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val notApplicable = stringResource(R.string.meta_not_applicable)
    val status = runCatching { DownloadStatus.valueOf(task.status) }.getOrDefault(DownloadStatus.FAILED)
    val isSlideshowSynth = task.deliveryType == StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name ||
        task.mediaType == DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO
    val isMotionPhoto = task.mediaType == DownloadOrchestrator.MEDIA_TYPE_MOTION_PHOTO
    val isImage = task.mediaType == DownloadOrchestrator.MEDIA_TYPE_IMAGE
    val isAudio = task.mediaType == DownloadOrchestrator.MEDIA_TYPE_AUDIO
    val isLegacyMisclassified = DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(task)
    val isActive = status in setOf(
        DownloadStatus.QUEUED, DownloadStatus.RESOLVING, DownloadStatus.PROBING,
        DownloadStatus.DOWNLOADING, DownloadStatus.RECOVERING,
        DownloadStatus.WAITING_FOR_NETWORK, DownloadStatus.WAITING_FOR_SYSTEM,
        DownloadStatus.PAUSED,
        DownloadStatus.MUXING, DownloadStatus.PACKAGING, DownloadStatus.COMPOSING,
        DownloadStatus.VERIFYING, DownloadStatus.SAVING
    )

    val mediaTypeLabel = when {
        isMotionPhoto -> stringResource(R.string.media_type_motion_photo)
        isImage -> stringResource(R.string.media_type_image)
        isAudio -> stringResource(R.string.media_type_audio)
        isSlideshowSynth && status == DownloadStatus.COMPLETED -> stringResource(R.string.media_type_synth_video)
        isSlideshowSynth -> stringResource(R.string.media_type_synth_video_pending)
        else -> stringResource(R.string.media_type_video)
    }

    val platformLabel = when (task.platform.uppercase()) {
        "DOUYIN" -> stringResource(R.string.platform_douyin)
        "WEIBO" -> stringResource(R.string.platform_weibo)
        else -> stringResource(R.string.platform_unknown)
    }

    val originalUrl = task.canonicalUrl.ifBlank { task.sourceUrl }
    val hasPreservedStaging = remember(task.stagingDirPath) {
        task.stagingDirPath?.let { File(it).exists() } == true
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.detail_sheet_title_download),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DetailPill(platformLabel, primary = false)
            DetailPill(mediaTypeLabel, primary = isSlideshowSynth && status == DownloadStatus.COMPLETED)
            DetailPill(localizedDownloadStatus(status), primary = status == DownloadStatus.COMPLETED)
        }

        // Complete Original Copy
        ExpandableCopySection(
            copyText = task.description,
            isLegacyMissing = task.description.isBlank(),
            initiallyExpanded = true,
            onCopied = onCopyTextFeedback,
            onReparseBackfill = originalUrl.takeIf { it.isNotBlank() }?.let { { onReparseAndDownload(it) } }
        )

        // Structured Metadata (Strictly separating N/A vs Unknown!)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DetailRow(stringResource(R.string.detail_author), task.authorName.ifBlank { unknown })
                DetailRow(stringResource(R.string.detail_item_id), task.itemId.ifBlank { unknown })
                DetailRow(stringResource(R.string.detail_source_url), originalUrl.ifBlank { unknown })
                DetailRow(stringResource(R.string.detail_media_type), mediaTypeLabel)
                DetailRow(stringResource(R.string.detail_status), localizedDownloadStatus(status))
                DetailRow(
                    stringResource(R.string.meta_resolution),
                    when {
                        isAudio -> notApplicable
                        task.verifiedWidth != null && task.verifiedHeight != null -> "${task.verifiedWidth}x${task.verifiedHeight}"
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_codec),
                    when {
                        isImage || isAudio -> notApplicable
                        !task.verifiedVideoCodec.isNullOrBlank() && task.verifiedVideoCodec != "UNKNOWN" -> formatCodecDisplay(task.verifiedVideoCodec!!)
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.detail_fps),
                    when {
                        isImage || isAudio -> notApplicable
                        task.verifiedFps != null -> UiFormatters.formatFps(task.verifiedFps, unknown)
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.detail_audio_codec),
                    when {
                        isImage -> notApplicable
                        !task.verifiedAudioCodec.isNullOrBlank() && task.verifiedAudioCodec != "UNKNOWN" && task.verifiedAudioCodec != "NA" -> task.verifiedAudioCodec!!
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_bitrate),
                    when {
                        isImage -> notApplicable
                        task.verifiedBitrateBps != null -> UiFormatters.formatBitrate(task.verifiedBitrateBps, unknown)
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_duration),
                    when {
                        isImage -> notApplicable
                        task.verifiedDurationMs != null -> UiFormatters.formatDurationPrecise(task.verifiedDurationMs, unknown)
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_size),
                    if (isSlideshowSynth && status != DownloadStatus.COMPLETED) "${task.downloadedBytes.coerceIn(0, 100)}%"
                    else UiFormatters.formatFileSize(task.totalBytes ?: task.downloadedBytes.takeIf { it > 0 }, unknown)
                )
                DetailRow(stringResource(R.string.detail_time), formatTimestamp(task.updatedAtEpochMs))
                DetailRow(
                    stringResource(R.string.detail_file_location),
                    task.outputUriOrPath?.takeIf { it.isNotBlank() } ?: task.targetFileName
                )
                if (!task.waitReason.isNullOrBlank()) {
                    DetailRow(stringResource(R.string.detail_wait_reason), task.waitReason!!)
                }
                if (task.autoRetryCount > 0) {
                    DetailRow(
                        stringResource(R.string.detail_auto_retry_count),
                        "${task.autoRetryCount}/${DownloadOrchestrator.MAX_AUTO_RECOVERY_ATTEMPTS}"
                    )
                }
                if (!task.fallbackNotice.isNullOrBlank()) {
                    DetailRow(stringResource(R.string.detail_suggested_action), task.fallbackNotice!!)
                }
            }
        }

        // Error & Privacy-Sanitized Diagnostic Report Section
        if (status == DownloadStatus.FAILED ||
            status == DownloadStatus.WAITING_FOR_NETWORK ||
            status == DownloadStatus.WAITING_FOR_SYSTEM ||
            !task.errorMessage.isNullOrBlank() ||
            !task.diagnosticReport.isNullOrBlank()
        ) {
            DiagnosticsSectionCard(
                errorStage = task.errorStage ?: if (isLegacyMisclassified) "LEGACY_MISCLASSIFIED_VIDEO" else null,
                errorMessage = task.errorMessage,
                diagnosticReport = task.diagnosticReport,
                hasPreservedStaging = hasPreservedStaging && (status == DownloadStatus.FAILED || status == DownloadStatus.WAITING_FOR_NETWORK || status == DownloadStatus.WAITING_FOR_SYSTEM),
                isSoftWarning = status == DownloadStatus.WAITING_FOR_NETWORK || status == DownloadStatus.WAITING_FOR_SYSTEM || status == DownloadStatus.RECOVERING,
                suggestedFileName = "yuadl_diag_${task.itemId.take(24)}_${task.taskId.take(8)}.txt",
                onCopyDiagnostics = onCopyDiagnostics,
                onExportDiagnostics = onExportDiagnostics
            )
        }

        // Batch per-photo list if applicable
        if (batchChildren.size > 1) {
            HorizontalDivider()
            Text(
                text = stringResource(R.string.media_type_photo_note, batchChildren.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                batchChildren.forEach { child ->
                    val cst = runCatching { DownloadStatus.valueOf(child.status) }.getOrDefault(DownloadStatus.FAILED)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(child.formatLabel, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!child.errorMessage.isNullOrBlank()) {
                                Text(child.errorMessage!!, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = localizedDownloadStatus(cst),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (cst == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                            if (cst == DownloadStatus.FAILED || cst == DownloadStatus.CANCELLED) {
                                TextButton(onClick = { onRetryTask(child.taskId) }) {
                                    Text(stringResource(R.string.action_retry))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Action Buttons
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (status == DownloadStatus.COMPLETED && !task.outputUriOrPath.isNullOrBlank()) {
                val mime = task.mimeType ?: when {
                    isImage -> "image/*"
                    isAudio -> "audio/*"
                    else -> "video/*"
                }
                Button(onClick = { onOpenMedia(task.outputUriOrPath!!, mime, task.mediaType) }) {
                    Icon(
                        when {
                            isImage -> Icons.Default.Image
                            isAudio -> Icons.Default.MusicNote
                            else -> Icons.Default.PlayArrow
                        },
                        null, Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (isImage) stringResource(R.string.action_view_media) else stringResource(R.string.action_play))
                }
                OutlinedButton(onClick = { onShareMedia(task.outputUriOrPath!!, mime, task.mediaType) }) {
                    Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_share))
                }
            }

            if (originalUrl.isNotBlank()) {
                OutlinedButton(onClick = { onOpenOriginalUrl(originalUrl) }) {
                    Icon(Icons.Default.OpenInBrowser, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_open_original))
                }
                FilledTonalButton(onClick = { onReparseAndDownload(originalUrl) }) {
                    Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_reparse_download))
                }
            }

            if (status == DownloadStatus.PAUSED || status == DownloadStatus.WAITING_FOR_NETWORK || status == DownloadStatus.WAITING_FOR_SYSTEM) {
                OutlinedButton(onClick = { onResumeTask(task.taskId) }) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (status == DownloadStatus.PAUSED) stringResource(R.string.action_resume)
                        else stringResource(R.string.action_resume_now)
                    )
                }
            }
            if (status == DownloadStatus.WAITING_FOR_NETWORK || status == DownloadStatus.WAITING_FOR_SYSTEM) {
                TextButton(onClick = { onPauseTask(task.taskId) }) {
                    Icon(Icons.Default.Pause, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_pause))
                }
            }

            if ((status == DownloadStatus.FAILED || status == DownloadStatus.CANCELLED) && !isLegacyMisclassified) {
                OutlinedButton(onClick = { onRetryTask(task.taskId) }) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_retry))
                }
            }

            if (isActive) {
                OutlinedButton(onClick = { onCancelTask(task.taskId) }) {
                    Icon(Icons.Default.Cancel, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_cancel))
                }
            }

            TextButton(onClick = { onDeleteTask(task) }) {
                Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HistoryDetailSheetContent(
    entity: HistoryEntity,
    onOpenMedia: (HistoryEntity) -> Unit,
    onOpenCompanionVideo: (String) -> Unit = {},
    onShareMedia: (HistoryEntity) -> Unit,
    onOpenOriginalUrl: (String) -> Unit,
    onReparseAndDownload: (String) -> Unit,
    onDeleteRequest: (HistoryEntity) -> Unit,
    onCopyTextFeedback: () -> Unit,
    onCopyDiagnostics: (String) -> Unit,
    onExportDiagnostics: (suggestedName: String, sanitizedReport: String) -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val notApplicable = stringResource(R.string.meta_not_applicable)
    val mediaType = entity.mediaType.uppercase()
    val isMotionPhoto = mediaType == DownloadOrchestrator.MEDIA_TYPE_MOTION_PHOTO
    val isImage = mediaType == DownloadOrchestrator.MEDIA_TYPE_IMAGE
    val isAudio = mediaType == DownloadOrchestrator.MEDIA_TYPE_AUDIO
    val isSynth = entity.isLocallySynthesized || mediaType == DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO

    val mediaTypeLabel = when {
        isMotionPhoto -> stringResource(R.string.media_type_motion_photo)
        isImage -> stringResource(R.string.media_type_image)
        isAudio -> stringResource(R.string.media_type_audio)
        isSynth -> stringResource(R.string.media_type_synth_video)
        else -> stringResource(R.string.media_type_video)
    }
    val platformLabel = when (entity.platform.uppercase()) {
        "DOUYIN" -> stringResource(R.string.platform_douyin)
        "WEIBO" -> stringResource(R.string.platform_weibo)
        else -> stringResource(R.string.platform_unknown)
    }
    val originalUrl = entity.canonicalUrl.ifBlank { entity.sourceUrl }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.detail_sheet_title_history),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DetailPill(platformLabel, primary = false)
            DetailPill(mediaTypeLabel, primary = isSynth)
            if (entity.metadataVerified) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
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

        ExpandableCopySection(
            copyText = entity.description,
            isLegacyMissing = entity.description.isBlank(),
            initiallyExpanded = true,
            onCopied = onCopyTextFeedback,
            onReparseBackfill = originalUrl.takeIf { it.isNotBlank() }?.let { { onReparseAndDownload(it) } }
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DetailRow(stringResource(R.string.detail_author), entity.authorName.ifBlank { unknown })
                DetailRow(stringResource(R.string.detail_item_id), entity.itemId.ifBlank { unknown })
                DetailRow(stringResource(R.string.detail_source_url), originalUrl.ifBlank { unknown })
                DetailRow(stringResource(R.string.detail_media_type), mediaTypeLabel)
                DetailRow(stringResource(R.string.detail_status), stringResource(R.string.status_completed))
                DetailRow(
                    stringResource(R.string.meta_resolution),
                    when {
                        isAudio -> notApplicable
                        entity.width != null && entity.height != null -> "${entity.width}x${entity.height}"
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_codec),
                    when {
                        isImage || isAudio -> notApplicable
                        entity.videoCodec.isNotBlank() && entity.videoCodec != "UNKNOWN" && entity.videoCodec != "NA" -> formatCodecDisplay(entity.videoCodec)
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.detail_fps),
                    when {
                        isImage || isAudio -> notApplicable
                        entity.fps != null -> UiFormatters.formatFps(entity.fps, unknown)
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.detail_audio_codec),
                    when {
                        isImage -> notApplicable
                        entity.audioCodec.isNotBlank() && entity.audioCodec != "UNKNOWN" && entity.audioCodec != "NA" -> entity.audioCodec
                        else -> unknown
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_bitrate),
                    when {
                        isImage -> notApplicable
                        isAudio -> UiFormatters.formatBitrate(entity.audioBitrateBps ?: entity.totalBitrateBps, unknown)
                        (entity.videoBitrateBps ?: 0L) > 0L -> UiFormatters.formatBitrate(entity.videoBitrateBps, unknown)
                        else -> UiFormatters.formatBitrate(entity.totalBitrateBps, unknown)
                    }
                )
                DetailRow(
                    stringResource(R.string.meta_duration),
                    if (isImage) notApplicable else UiFormatters.formatDurationPrecise(entity.durationMs, unknown)
                )
                DetailRow(stringResource(R.string.meta_size), UiFormatters.formatFileSize(entity.fileSizeBytes, unknown))
                DetailRow(stringResource(R.string.detail_time), formatTimestamp(entity.completedAtEpochMs))
                DetailRow(
                    stringResource(R.string.detail_file_location),
                    entity.filePath?.takeIf { it.isNotBlank() } ?: entity.contentUri ?: entity.fileName
                )
                if (!entity.companionFileName.isNullOrBlank()) {
                    DetailRow(stringResource(R.string.detail_pair_companion), entity.companionFileName!!)
                }
            }
        }

        if (!entity.diagnosticReport.isNullOrBlank()) {
            DiagnosticsSectionCard(
                errorStage = null,
                errorMessage = null,
                diagnosticReport = entity.diagnosticReport,
                hasPreservedStaging = false,
                suggestedFileName = "yuadl_diag_${entity.itemId.take(24)}_${entity.id.take(8)}.txt",
                onCopyDiagnostics = onCopyDiagnostics,
                onExportDiagnostics = onExportDiagnostics
            )
        }

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = { onOpenMedia(entity) }) {
                Icon(
                    when {
                        isImage -> Icons.Default.Image
                        isAudio -> Icons.Default.MusicNote
                        else -> Icons.Default.PlayArrow
                    },
                    null, Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (isImage) stringResource(R.string.action_view_media) else stringResource(R.string.action_play))
            }
            if (!entity.companionUri.isNullOrBlank()) {
                FilledTonalButton(onClick = { onOpenCompanionVideo(entity.companionUri!!) }) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_open_companion_video))
                }
            }
            OutlinedButton(onClick = { onShareMedia(entity) }) {
                Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_share))
            }
            if (originalUrl.isNotBlank()) {
                OutlinedButton(onClick = { onOpenOriginalUrl(originalUrl) }) {
                    Icon(Icons.Default.OpenInBrowser, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_open_original))
                }
                FilledTonalButton(onClick = { onReparseAndDownload(originalUrl) }) {
                    Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_reparse_download))
                }
            }
            TextButton(onClick = { onDeleteRequest(entity) }) {
                Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DiagnosticsSectionCard(
    errorStage: String?,
    errorMessage: String?,
    diagnosticReport: String?,
    hasPreservedStaging: Boolean,
    isSoftWarning: Boolean = false,
    suggestedFileName: String,
    onCopyDiagnostics: (String) -> Unit,
    onExportDiagnostics: (String, String) -> Unit
) {
    var showRawLog by remember { mutableStateOf(false) }
    val sanitized = remember(diagnosticReport, errorStage, errorMessage) {
        val raw = diagnosticReport?.takeIf { it.isNotBlank() }
            ?: "stage=${errorStage ?: "UNKNOWN"}\nerror=${errorMessage.orEmpty()}"
        DiagnosticsSanitizer.sanitize(raw)
    }

    Surface(
        color = when {
            isSoftWarning -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
            errorStage != null || !errorMessage.isNullOrBlank() -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.detail_diagnostics_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (!errorStage.isNullOrBlank()) {
                Text(
                    text = "${stringResource(R.string.detail_error_stage)}：${localizeStageLabel(errorStage)} ($errorStage)",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "${stringResource(R.string.detail_suggested_action)}：${localizeStageHint(errorStage)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!errorMessage.isNullOrBlank()) {
                SelectionContainer {
                    Text(
                        text = "${stringResource(R.string.detail_error_details)}：$errorMessage",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isSoftWarning) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.error
                    )
                }
            }
            if (hasPreservedStaging) {
                Text(
                    text = stringResource(R.string.downloads_staging_preserved),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onCopyDiagnostics(sanitized) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_copy_diagnostics), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { onExportDiagnostics(suggestedFileName, sanitized) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.FileDownload, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_export_diagnostics), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            TextButton(onClick = { showRawLog = !showRawLog }) {
                Icon(
                    if (showRawLog) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    null, Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (showRawLog) stringResource(R.string.copy_collapse) else stringResource(R.string.copy_expand))
            }

            if (showRawLog) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = sanitized,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(88.dp)
        )
        SelectionContainer(modifier = Modifier.weight(1f)) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun DetailPill(text: String, primary: Boolean) {
    Surface(
        color = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
private fun localizeStageLabel(stage: String): String = when (stage.uppercase()) {
    "ASSET_DOWNLOAD", "DOWNLOAD" -> stringResource(R.string.stage_asset_download)
    "ASSET_INSPECT" -> stringResource(R.string.stage_asset_inspect)
    "CAPABILITY_QUERY" -> stringResource(R.string.stage_capability_query)
    "CANVAS_UNSUPPORTED" -> stringResource(R.string.stage_canvas_unsupported)
    "ENCODER_PREFLIGHT" -> stringResource(R.string.stage_encoder_preflight)
    "STORAGE_CHECK" -> stringResource(R.string.stage_storage_check)
    "AUDIO_PREPARE" -> stringResource(R.string.stage_audio_prepare)
    "ENCODER_CREATE", "ENCODER_CONFIGURE", "ENCODER_START" -> stringResource(R.string.stage_encoder_configure)
    "EGL_SURFACE_INIT" -> stringResource(R.string.stage_egl_surface)
    "FRAME_RENDER_ENCODE", "MUXER_CREATE", "MUXER_ADD_TRACK", "MUXER_START", "MUXER_WRITE_VIDEO", "ENCODER_EOS" -> stringResource(R.string.stage_frame_encode)
    "AUDIO_MUX", "MUXER_STOP", "MUX" -> stringResource(R.string.stage_audio_mux)
    "VERIFY", "QUALITY_VERIFY" -> stringResource(R.string.stage_verify)
    "EXPORT" -> stringResource(R.string.stage_export)
    "MOTION_CONTAINER_UNSUPPORTED" -> stringResource(R.string.stage_motion_container_unsupported)
    "MOTION_VIDEO_DOWNLOAD", "MOTION_SOURCE_MISSING" -> stringResource(R.string.stage_asset_download)
    "LEGACY_MISCLASSIFIED_VIDEO" -> stringResource(R.string.stage_legacy_video)
    else -> stringResource(R.string.stage_unknown)
}

@Composable
private fun localizeStageHint(stage: String): String = when (stage.uppercase()) {
    "ASSET_DOWNLOAD", "DOWNLOAD", "MOTION_VIDEO_DOWNLOAD" -> stringResource(R.string.stage_hint_download)
    "CANVAS_UNSUPPORTED", "ENCODER_PREFLIGHT" -> stringResource(R.string.stage_hint_canvas_unsupported)
    "CAPABILITY_QUERY", "ENCODER_CREATE", "ENCODER_CONFIGURE", "ENCODER_START", "EGL_SURFACE_INIT", "FRAME_RENDER_ENCODE" ->
        stringResource(R.string.stage_hint_encoder)
    "STORAGE_CHECK" -> stringResource(R.string.stage_hint_storage)
    "LEGACY_MISCLASSIFIED_VIDEO" -> stringResource(R.string.stage_hint_legacy)
    else -> stringResource(R.string.stage_hint_general)
}

@Composable
internal fun localizedDownloadStatus(status: DownloadStatus): String = when (status) {
    DownloadStatus.QUEUED -> stringResource(R.string.status_queued)
    DownloadStatus.RESOLVING -> stringResource(R.string.status_resolving)
    DownloadStatus.PROBING -> stringResource(R.string.status_probing)
    DownloadStatus.DOWNLOADING -> stringResource(R.string.status_downloading)
    DownloadStatus.RECOVERING -> stringResource(R.string.status_recovering)
    DownloadStatus.WAITING_FOR_NETWORK -> stringResource(R.string.status_waiting_network)
    DownloadStatus.WAITING_FOR_SYSTEM -> stringResource(R.string.status_waiting_system)
    DownloadStatus.PAUSED -> stringResource(R.string.status_paused)
    DownloadStatus.MUXING -> stringResource(R.string.status_muxing)
    DownloadStatus.PACKAGING -> stringResource(R.string.status_packaging)
    DownloadStatus.COMPOSING -> stringResource(R.string.status_composing)
    DownloadStatus.VERIFYING -> stringResource(R.string.status_verifying)
    DownloadStatus.SAVING -> stringResource(R.string.status_saving)
    DownloadStatus.COMPLETED -> stringResource(R.string.status_completed)
    DownloadStatus.FAILED -> stringResource(R.string.status_failed)
    DownloadStatus.CANCELLED -> stringResource(R.string.status_cancelled)
}

private fun formatCodecDisplay(raw: String): String = when (raw.uppercase()) {
    "HEVC" -> "HEVC (H.265)"
    "H264" -> "H.264 (AVC)"
    "AV1" -> "AV1"
    "VP9" -> "VP9"
    else -> raw
}

private fun formatTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "-"
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
    }.getOrDefault(epochMs.toString())
}
