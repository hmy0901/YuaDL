package com.hmy0901.yuadl.ui.screens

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
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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

private sealed class DownloadListRow(val key: String) {
    data class BatchGroup(val batchId: String, val tasks: List<DownloadTaskEntity>) : DownloadListRow("batch_$batchId")
    data class SingleTask(val task: DownloadTaskEntity) : DownloadListRow("task_${task.taskId}")
}

@Composable
fun DownloadsScreen(
    tasks: List<DownloadTaskEntity>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onCancelBatch: (String) -> Unit,
    onRetryFailedBatch: (String) -> Unit,
    onClearFinished: () -> Unit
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

    val hasFinished = tasks.any {
        it.status == DownloadStatus.COMPLETED.name || it.status == DownloadStatus.CANCELLED.name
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (hasFinished) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onClearFinished) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_clear_finished))
                    }
                }
            }
        }
        items(rows, key = { it.key }) { row ->
            when (row) {
                is DownloadListRow.BatchGroup -> BatchDownloadCard(
                    batchId = row.batchId,
                    tasks = row.tasks,
                    onCancelBatch = { onCancelBatch(row.batchId) },
                    onRetryFailedBatch = { onRetryFailedBatch(row.batchId) },
                    onRetrySingle = onRetry,
                    onCancelSingle = onCancel
                )
                is DownloadListRow.SingleTask -> DownloadTaskCard(
                    task = row.task,
                    onPause = { onPause(row.task.taskId) },
                    onResume = { onResume(row.task.taskId) },
                    onRetry = { onRetry(row.task.taskId) },
                    onCancel = { onCancel(row.task.taskId) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchDownloadCard(
    batchId: String,
    tasks: List<DownloadTaskEntity>,
    onCancelBatch: () -> Unit,
    onRetryFailedBatch: () -> Unit,
    onRetrySingle: (String) -> Unit,
    onCancelSingle: (String) -> Unit
) {
    var expanded by remember(batchId) { mutableStateOf(false) }
    val first = tasks.firstOrNull() ?: return
    val total = tasks.size
    val completed = tasks.count { it.status == DownloadStatus.COMPLETED.name }
    val failed = tasks.count { it.status == DownloadStatus.FAILED.name }
    val cancelled = tasks.count { it.status == DownloadStatus.CANCELLED.name }
    val active = tasks.count {
        it.status == DownloadStatus.DOWNLOADING.name ||
            it.status == DownloadStatus.QUEUED.name ||
            it.status == DownloadStatus.VERIFYING.name ||
            it.status == DownloadStatus.PAUSED.name
    }
    val retryable = failed + cancelled
    val progress = if (total > 0) (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    val totalSpeed = tasks.sumOf { it.speedBytesPerSec }
    val isPartialSuccess = active == 0 && completed > 0 && failed > 0

    val platformLabel = when (first.platform.uppercase()) {
        "DOUYIN" -> stringResource(R.string.platform_douyin)
        "WEIBO" -> stringResource(R.string.platform_weibo)
        else -> stringResource(R.string.platform_unknown)
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                    text = if (isPartialSuccess) {
                        stringResource(R.string.batch_partial_success, completed, failed)
                    } else {
                        stringResource(R.string.batch_progress_summary, completed, total, failed)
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
            }

            if (expanded) {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tasks.forEach { child ->
                        val st = runCatching { DownloadStatus.valueOf(child.status) }.getOrDefault(DownloadStatus.FAILED)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                                    Text(
                                        text = child.errorMessage!!,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = localizedStatus(st),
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
                                } else if (st == DownloadStatus.DOWNLOADING || st == DownloadStatus.QUEUED) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadTaskCard(
    task: DownloadTaskEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val status = runCatching { DownloadStatus.valueOf(task.status) }.getOrDefault(DownloadStatus.FAILED)
    val statusText = localizedStatus(status)
    val isSlideshowSynth = task.deliveryType == StreamDeliveryType.LOCAL_SLIDESHOW_SYNTH.name ||
        task.mediaType == DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO

    val progress = task.totalBytes?.takeIf { it > 0L }?.let {
        (task.downloadedBytes.toDouble() / it.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val typeLabel = when (task.mediaType) {
                            DownloadOrchestrator.MEDIA_TYPE_IMAGE -> stringResource(R.string.media_type_image)
                            DownloadOrchestrator.MEDIA_TYPE_AUDIO -> stringResource(R.string.media_type_audio)
                            DownloadOrchestrator.MEDIA_TYPE_SYNTH_VIDEO -> stringResource(R.string.media_type_synth_video)
                            else -> stringResource(R.string.media_type_video)
                        }
                        TaskTypePill(typeLabel, primary = isSlideshowSynth)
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

            if (status == DownloadStatus.DOWNLOADING ||
                status == DownloadStatus.MUXING ||
                status == DownloadStatus.COMPOSING ||
                status == DownloadStatus.VERIFYING ||
                status == DownloadStatus.PAUSED
            ) {
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val progressLine = if (isSlideshowSynth) {
                    "${task.downloadedBytes.coerceIn(0L, 100L)}%"
                } else {
                    val dlStr = UiFormatters.formatFileSize(task.downloadedBytes, "0 B")
                    val totStr = UiFormatters.formatFileSize(task.totalBytes, unknown)
                    val speedStr = UiFormatters.formatSpeed(task.speedBytesPerSec)
                    val etaStr = UiFormatters.formatEta(task.etaSeconds)
                    "$dlStr / $totStr · $speedStr · ${stringResource(R.string.meta_eta, etaStr)}"
                }
                Text(
                    text = progressLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!task.errorMessage.isNullOrBlank()) {
                Text(
                    text = task.errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (status == DownloadStatus.FAILED && (!task.recoverableVideoTempPath.isNullOrBlank() || !task.recoverableAudioTempPath.isNullOrBlank())) {
                Text(
                    text = stringResource(R.string.downloads_recoverable_temp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                when (status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.COMPOSING -> {
                        if (!isSlideshowSynth) {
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
                        OutlinedButton(onClick = onRetry) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                    else -> Unit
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

@Composable
private fun localizedStatus(status: DownloadStatus): String = when (status) {
    DownloadStatus.QUEUED -> stringResource(R.string.status_queued)
    DownloadStatus.DOWNLOADING -> stringResource(R.string.status_downloading)
    DownloadStatus.PAUSED -> stringResource(R.string.status_paused)
    DownloadStatus.MUXING -> stringResource(R.string.status_muxing)
    DownloadStatus.COMPOSING -> stringResource(R.string.status_composing)
    DownloadStatus.VERIFYING -> stringResource(R.string.status_verifying)
    DownloadStatus.COMPLETED -> stringResource(R.string.status_completed)
    DownloadStatus.FAILED -> stringResource(R.string.status_failed)
    DownloadStatus.CANCELLED -> stringResource(R.string.status_cancelled)
}
