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
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.database.DownloadTaskEntity
import com.hmy0901.yuadl.core.model.DownloadStatus
import com.hmy0901.yuadl.core.model.StreamDeliveryType
import com.hmy0901.yuadl.service.DownloadOrchestrator
import com.hmy0901.yuadl.ui.components.UiFormatters
import java.io.File

private sealed class DownloadListRow(val key: String) {
    data class BatchGroup(val batchId: String, val tasks: List<DownloadTaskEntity>) : DownloadListRow("batch_$batchId")
    data class SingleTask(val task: DownloadTaskEntity) : DownloadListRow("task_${task.taskId}")
}

private val ACTIVE_STATUSES = setOf(
    DownloadStatus.QUEUED.name,
    DownloadStatus.RESOLVING.name,
    DownloadStatus.PROBING.name,
    DownloadStatus.DOWNLOADING.name,
    DownloadStatus.RECOVERING.name,
    DownloadStatus.WAITING_FOR_NETWORK.name,
    DownloadStatus.WAITING_FOR_SYSTEM.name,
    DownloadStatus.PAUSED.name,
    DownloadStatus.MUXING.name,
    DownloadStatus.PACKAGING.name,
    DownloadStatus.COMPOSING.name,
    DownloadStatus.VERIFYING.name,
    DownloadStatus.SAVING.name
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(
    tasks: List<DownloadTaskEntity>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onCancelBatch: (String) -> Unit,
    onRetryFailedBatch: (String) -> Unit,
    onClearFinished: () -> Unit,
    onClearFailed: () -> Unit,
    onDeleteTasks: (List<String>) -> Unit,
    onOpenMedia: (uriOrPath: String, mime: String, mediaType: String) -> Unit,
    onShareMedia: (uriOrPath: String, mime: String, mediaType: String) -> Unit,
    onOpenOriginalUrl: (String) -> Unit,
    onReparseAndDownload: (String) -> Unit,
    onCopyTextFeedback: () -> Unit,
    onCopyDiagnostics: (String) -> Unit,
    onExportDiagnostics: (suggestedName: String, sanitizedReport: String) -> Unit
) {
    if (tasks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.downloads_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    var selectedTaskIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var detailTargetId by remember { mutableStateOf<String?>(null) }
    var detailBatchId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteIds by remember { mutableStateOf<List<String>?>(null) }

    val inSelectionMode = selectedTaskIds.isNotEmpty()
    val hasFinished = tasks.any {
        it.status == DownloadStatus.COMPLETED.name || it.status == DownloadStatus.CANCELLED.name
    }
    val hasFailed = tasks.any { it.status == DownloadStatus.FAILED.name }

    // Prune stale selected IDs if list shrinks
    val validIds = remember(tasks) { tasks.map { it.taskId }.toSet() }
    val activeSelected = remember(selectedTaskIds, validIds) { selectedTaskIds.intersect(validIds) }
    if (activeSelected.size != selectedTaskIds.size) {
        selectedTaskIds = activeSelected
    }

    // Group tasks with shared batchId while preserving chronological order of first appearance
    val rows = remember(tasks) {
        val grouped = linkedMapOf<String, MutableList<DownloadTaskEntity>>()
        val result = mutableListOf<DownloadListRow>()
        val emittedBatches = hashSetOf<String>()
        tasks.forEach { t ->
            if (!t.batchId.isNullOrBlank()) {
                grouped.getOrPut(t.batchId!!) { mutableListOf() }.add(t)
            }
        }
        tasks.forEach { t ->
            val bid = t.batchId
            if (!bid.isNullOrBlank()) {
                if (emittedBatches.add(bid)) {
                    val list = grouped[bid].orEmpty().sortedBy { it.batchIndex ?: 0 }
                    result += DownloadListRow.BatchGroup(bid, list)
                }
            } else {
                result += DownloadListRow.SingleTask(t)
            }
        }
        result
    }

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
                        IconButton(onClick = { selectedTaskIds = emptySet() }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_cancel))
                        }
                        Text(
                            text = stringResource(R.string.selection_count_title, activeSelected.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { selectedTaskIds = validIds }) {
                            Icon(Icons.Default.SelectAll, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_select_all))
                        }
                        TextButton(onClick = { pendingDeleteIds = activeSelected.toList() }) {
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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.selection_long_press_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (hasFailed || hasFinished) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                        ) {
                            if (hasFailed) {
                                TextButton(onClick = onClearFailed) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_clear_failed), color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (hasFinished) {
                                TextButton(onClick = onClearFinished) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_clear_finished))
                                }
                            }
                        }
                    }
                }
            }

            items(rows, key = { it.key }) { row ->
                when (row) {
                    is DownloadListRow.BatchGroup -> {
                        val batchTaskIds = row.tasks.map { it.taskId }
                        val allBatchSelected = batchTaskIds.all { it in activeSelected }
                        BatchDownloadCard(
                            batchId = row.batchId,
                            tasks = row.tasks,
                            inSelectionMode = inSelectionMode,
                            isSelected = allBatchSelected,
                            onCardClick = {
                                if (inSelectionMode) {
                                    selectedTaskIds = if (allBatchSelected) {
                                        selectedTaskIds - batchTaskIds.toSet()
                                    } else {
                                        selectedTaskIds + batchTaskIds
                                    }
                                } else {
                                    detailTargetId = row.tasks.first().taskId
                                    detailBatchId = row.batchId
                                }
                            },
                            onCardLongClick = {
                                selectedTaskIds = if (allBatchSelected) {
                                    selectedTaskIds - batchTaskIds.toSet()
                                } else {
                                    selectedTaskIds + batchTaskIds
                                }
                            },
                            onCancelBatch = { onCancelBatch(row.batchId) },
                            onRetryFailedBatch = { onRetryFailedBatch(row.batchId) },
                            onDeleteBatch = { pendingDeleteIds = batchTaskIds },
                            onRetrySingle = onRetry,
                            onCancelSingle = onCancel,
                            onInspectChild = { childId ->
                                detailTargetId = childId
                                detailBatchId = row.batchId
                            }
                        )
                    }
                    is DownloadListRow.SingleTask -> {
                        val isSelected = row.task.taskId in activeSelected
                        DownloadTaskCard(
                            task = row.task,
                            inSelectionMode = inSelectionMode,
                            isSelected = isSelected,
                            onCardClick = {
                                if (inSelectionMode) {
                                    selectedTaskIds = if (isSelected) selectedTaskIds - row.task.taskId else selectedTaskIds + row.task.taskId
                                } else {
                                    detailTargetId = row.task.taskId
                                    detailBatchId = null
                                }
                            },
                            onCardLongClick = {
                                selectedTaskIds = if (isSelected) selectedTaskIds - row.task.taskId else selectedTaskIds + row.task.taskId
                            },
                            onPause = { onPause(row.task.taskId) },
                            onResume = { onResume(row.task.taskId) },
                            onRetry = { onRetry(row.task.taskId) },
                            onReparse = { onReparseAndDownload(row.task.canonicalUrl.ifBlank { row.task.sourceUrl }) },
                            onCancel = { onCancel(row.task.taskId) },
                            onDelete = { pendingDeleteIds = listOf(row.task.taskId) },
                            onInspectDiagnostics = {
                                detailTargetId = row.task.taskId
                                detailBatchId = null
                            }
                        )
                    }
                }
            }
        }
    }

    // Detail Bottom Sheet
    val detailTask = detailTargetId?.let { id -> tasks.firstOrNull { it.taskId == id } }
    if (detailTask != null) {
        val batchChildren = detailBatchId?.let { bid ->
            tasks.filter { it.batchId == bid }.sortedBy { it.batchIndex ?: 0 }
        }.orEmpty()
        ModalBottomSheet(onDismissRequest = {
            detailTargetId = null
            detailBatchId = null
        }) {
            DownloadDetailSheetContent(
                task = detailTask,
                batchChildren = batchChildren,
                onOpenMedia = onOpenMedia,
                onShareMedia = onShareMedia,
                onOpenOriginalUrl = onOpenOriginalUrl,
                onReparseAndDownload = { url ->
                    detailTargetId = null
                    detailBatchId = null
                    onReparseAndDownload(url)
                },
                onRetryTask = onRetry,
                onResumeTask = onResume,
                onPauseTask = onPause,
                onCancelTask = onCancel,
                onDeleteTask = { t ->
                    detailTargetId = null
                    detailBatchId = null
                    pendingDeleteIds = listOf(t.taskId)
                },
                onCopyTextFeedback = onCopyTextFeedback,
                onCopyDiagnostics = onCopyDiagnostics,
                onExportDiagnostics = onExportDiagnostics
            )
        }
    }

    // Delete Confirmation Dialog (requires explicit cancel confirmation if any selected task is active!)
    pendingDeleteIds?.let { ids ->
        val selectedEntities = tasks.filter { it.taskId in ids }
        val includesActive = selectedEntities.any { it.status in ACTIVE_STATUSES }
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = null },
            title = { Text(stringResource(R.string.downloads_delete_title)) },
            text = {
                Text(
                    if (includesActive) {
                        stringResource(R.string.downloads_delete_active_warning)
                    } else {
                        stringResource(R.string.downloads_delete_inactive_message, ids.size)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteTasks(ids)
                    selectedTaskIds = selectedTaskIds - ids.toSet()
                    pendingDeleteIds = null
                }) {
                    Text(stringResource(R.string.action_confirm), color = MaterialTheme.colorScheme.error)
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
private fun BatchDownloadCard(
    batchId: String,
    tasks: List<DownloadTaskEntity>,
    inSelectionMode: Boolean,
    isSelected: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onCancelBatch: () -> Unit,
    onRetryFailedBatch: () -> Unit,
    onDeleteBatch: () -> Unit,
    onRetrySingle: (String) -> Unit,
    onCancelSingle: (String) -> Unit,
    onInspectChild: (String) -> Unit
) {
    var expanded by remember(batchId) { mutableStateOf(false) }
    val first = tasks.firstOrNull() ?: return
    val total = tasks.size
    val completed = tasks.count { it.status == DownloadStatus.COMPLETED.name }
    val failed = tasks.count { it.status == DownloadStatus.FAILED.name }
    val waiting = tasks.count {
        it.status == DownloadStatus.WAITING_FOR_NETWORK.name || it.status == DownloadStatus.WAITING_FOR_SYSTEM.name
    }
    val cancelled = tasks.count { it.status == DownloadStatus.CANCELLED.name }
    val active = tasks.count { it.status in ACTIVE_STATUSES }
    val retryable = failed + cancelled
    val progress = if (total > 0) (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    val totalSpeed = tasks.sumOf { it.speedBytesPerSec }
    val isPartialSuccess = active == 0 && completed > 0 && failed > 0

    val platformLabel = when (first.platform.uppercase()) {
        "DOUYIN" -> stringResource(R.string.platform_douyin)
        "WEIBO" -> stringResource(R.string.platform_weibo)
        else -> stringResource(R.string.platform_unknown)
    }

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
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (inSelectionMode) {
                        Icon(
                            imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TaskTypePill(platformLabel, primary = false)
                            TaskTypePill(stringResource(R.string.media_type_photo_note, total), primary = true)
                        }
                        Text(
                            text = first.batchLabel ?: first.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = buildString {
                            append(
                                if (isPartialSuccess) {
                                    stringResource(R.string.batch_partial_success, completed, failed)
                                } else {
                                    stringResource(R.string.batch_progress_summary, completed, total, failed)
                                }
                            )
                            if (waiting > 0) {
                                append(" · ")
                                append(stringResource(R.string.batch_waiting_summary, waiting))
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (active > 0 && totalSpeed > 0L) {
                        Text(
                            text = UiFormatters.formatSpeed(totalSpeed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (expanded) stringResource(R.string.action_collapse_batch)
                            else stringResource(R.string.action_expand_batch, total)
                        )
                    }
                    if (active > 0) {
                        OutlinedButton(onClick = onCancelBatch) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_cancel_batch))
                        }
                    }
                    if (retryable > 0) {
                        OutlinedButton(onClick = onRetryFailedBatch) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_retry_failed_batch, retryable))
                        }
                    }
                    TextButton(onClick = onDeleteBatch) {
                        Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                    }
                }

                if (expanded) {
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        tasks.forEach { child ->
                            val st = runCatching { DownloadStatus.valueOf(child.status) }.getOrDefault(DownloadStatus.FAILED)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(onClick = { onInspectChild(child.taskId) }, onLongClick = {}),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = child.formatLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!child.errorMessage.isNullOrBlank()) {
                                        val isWaitingChild = st == DownloadStatus.WAITING_FOR_NETWORK ||
                                            st == DownloadStatus.WAITING_FOR_SYSTEM ||
                                            st == DownloadStatus.RECOVERING
                                        Text(
                                            text = child.errorMessage!!,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isWaitingChild) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = localizedDownloadStatus(st),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when (st) {
                                            DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                                            DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.secondary
                                        }
                                    )
                                    if (st == DownloadStatus.FAILED || st == DownloadStatus.CANCELLED) {
                                        TextButton(onClick = { onRetrySingle(child.taskId) }) {
                                            Text(stringResource(R.string.action_retry))
                                        }
                                    } else if (st == DownloadStatus.DOWNLOADING ||
                                        st == DownloadStatus.QUEUED ||
                                        st == DownloadStatus.RECOVERING ||
                                        st == DownloadStatus.WAITING_FOR_NETWORK ||
                                        st == DownloadStatus.WAITING_FOR_SYSTEM
                                    ) {
                                        TextButton(onClick = { onCancelSingle(child.taskId) }) {
                                            Text(stringResource(R.string.action_cancel))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun DownloadTaskCard(
    task: DownloadTaskEntity,
    inSelectionMode: Boolean,
    isSelected: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onReparse: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onInspectDiagnostics: () -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val status = runCatching { DownloadStatus.valueOf(task.status) }.getOrDefault(DownloadStatus.FAILED)
    val statusText = localizedDownloadStatus(status)
    val isSlideshowSynth = task.deliveryType == StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name ||
        task.mediaType == DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO
    val isLegacyMisclassified = DownloadOrchestrator.isLegacyMisclassifiedPhotoNoteVideo(task)
    val hasPreservedStaging = remember(task.stagingDirPath, status) {
        (status == DownloadStatus.FAILED ||
            status == DownloadStatus.WAITING_FOR_NETWORK ||
            status == DownloadStatus.WAITING_FOR_SYSTEM) &&
            task.stagingDirPath?.let { File(it).exists() } == true
    }

    val progress = task.totalBytes?.takeIf { it > 0L }?.let {
        (task.downloadedBytes.toDouble() / it.toDouble()).toFloat().coerceIn(0f, 1f)
    }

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
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (inSelectionMode) {
                        Icon(
                            imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            // CRITICAL FIX (Beta.6): ONLY display "已編碼" AFTER completion & verification!
                            val typeLabel = when {
                                task.mediaType == DownloadOrchestrator.MEDIA_TYPE_MOTION_PHOTO -> stringResource(R.string.media_type_motion_photo)
                                task.mediaType == DownloadOrchestrator.MEDIA_TYPE_IMAGE -> stringResource(R.string.media_type_image)
                                task.mediaType == DownloadOrchestrator.MEDIA_TYPE_AUDIO -> stringResource(R.string.media_type_audio)
                                isSlideshowSynth && status == DownloadStatus.COMPLETED -> stringResource(R.string.media_type_synth_video)
                                isSlideshowSynth -> stringResource(R.string.media_type_synth_video_pending)
                                else -> stringResource(R.string.media_type_video)
                            }
                            TaskTypePill(typeLabel, primary = (isSlideshowSynth && status == DownloadStatus.COMPLETED) || task.mediaType == DownloadOrchestrator.MEDIA_TYPE_MOTION_PHOTO)
                        }
                        Text(
                            text = task.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = when (status) {
                            DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                            DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.secondary
                        }
                    )
                }

                val platformLabel = when (task.platform.uppercase()) {
                    "DOUYIN" -> stringResource(R.string.platform_douyin)
                    "WEIBO" -> stringResource(R.string.platform_weibo)
                    else -> stringResource(R.string.platform_unknown)
                }
                Text(
                    text = "$platformLabel · ${task.formatLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (status == DownloadStatus.RESOLVING ||
                    status == DownloadStatus.PROBING ||
                    status == DownloadStatus.DOWNLOADING ||
                    status == DownloadStatus.RECOVERING ||
                    status == DownloadStatus.WAITING_FOR_NETWORK ||
                    status == DownloadStatus.WAITING_FOR_SYSTEM ||
                    status == DownloadStatus.MUXING ||
                    status == DownloadStatus.PACKAGING ||
                    status == DownloadStatus.COMPOSING ||
                    status == DownloadStatus.VERIFYING ||
                    status == DownloadStatus.SAVING ||
                    status == DownloadStatus.PAUSED
                ) {
                    val indeterminate = progress == null ||
                        status == DownloadStatus.RESOLVING ||
                        status == DownloadStatus.PROBING ||
                        status == DownloadStatus.RECOVERING ||
                        status == DownloadStatus.PACKAGING ||
                        status == DownloadStatus.SAVING
                    if (!indeterminate) {
                        LinearProgressIndicator(
                            progress = { progress ?: 0f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    val stageTag = task.progressStage?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    val progressLine = if (isSlideshowSynth) {
                        val sp = if (task.speedBytesPerSec > 0L) " · ${UiFormatters.formatSpeed(task.speedBytesPerSec)}" else ""
                        "${task.downloadedBytes.coerceIn(0L, 100L)}%$stageTag$sp"
                    } else {
                        val dlStr = UiFormatters.formatFileSize(task.downloadedBytes, "0 B")
                        val totStr = UiFormatters.formatFileSize(task.totalBytes, unknown)
                        val speedStr = UiFormatters.formatSpeed(task.speedBytesPerSec)
                        val etaPart = task.etaSeconds?.takeIf { it > 0L }?.let { " · ${stringResource(R.string.meta_eta, UiFormatters.formatEta(it))}" }.orEmpty()
                        "$dlStr / $totStr$stageTag · $speedStr$etaPart"
                    }
                    Text(
                        text = progressLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!task.errorMessage.isNullOrBlank()) {
                    val isWaitingOrRecovering = status == DownloadStatus.WAITING_FOR_NETWORK ||
                        status == DownloadStatus.WAITING_FOR_SYSTEM ||
                        status == DownloadStatus.RECOVERING
                    Text(
                        text = task.errorMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isWaitingOrRecovering) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isLegacyMisclassified && status == DownloadStatus.FAILED) {
                    Text(
                        text = stringResource(R.string.downloads_legacy_reparse_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                } else if (hasPreservedStaging) {
                    Text(
                        text = stringResource(R.string.downloads_staging_preserved),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else if (status == DownloadStatus.FAILED && (!task.recoverableVideoTempPath.isNullOrBlank() || !task.recoverableAudioTempPath.isNullOrBlank())) {
                    Text(
                        text = stringResource(R.string.downloads_recoverable_temp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    when (status) {
                        DownloadStatus.RESOLVING, DownloadStatus.PROBING, DownloadStatus.DOWNLOADING, DownloadStatus.RECOVERING, DownloadStatus.QUEUED, DownloadStatus.COMPOSING, DownloadStatus.MUXING, DownloadStatus.PACKAGING, DownloadStatus.VERIFYING, DownloadStatus.SAVING -> {
                            if (!isSlideshowSynth && (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.QUEUED || status == DownloadStatus.RECOVERING)) {
                                OutlinedButton(onClick = onPause) {
                                    Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_pause))
                                }
                            }
                            TextButton(onClick = onCancel) {
                                Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_cancel))
                            }
                        }
                        DownloadStatus.WAITING_FOR_NETWORK, DownloadStatus.WAITING_FOR_SYSTEM -> {
                            if (!task.diagnosticReport.isNullOrBlank()) {
                                TextButton(onClick = onInspectDiagnostics) {
                                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_copy_diagnostics))
                                }
                            }
                            OutlinedButton(onClick = onResume) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_resume_now))
                            }
                            TextButton(onClick = onPause) {
                                Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_pause))
                            }
                            TextButton(onClick = onCancel) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        }
                        DownloadStatus.PAUSED -> {
                            OutlinedButton(onClick = onResume) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_resume))
                            }
                            TextButton(onClick = onCancel) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        }
                        DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                            if (!task.diagnosticReport.isNullOrBlank() || status == DownloadStatus.FAILED) {
                                TextButton(onClick = onInspectDiagnostics) {
                                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_copy_diagnostics))
                                }
                            }
                            if (isLegacyMisclassified) {
                                OutlinedButton(onClick = onReparse) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_reparse_download))
                                }
                            } else {
                                OutlinedButton(onClick = onRetry) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_retry))
                                }
                            }
                        }
                        DownloadStatus.COMPLETED -> Unit
                    }
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskTypePill(text: String, primary: Boolean) {
    Surface(
        color = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}
