package com.hmy0901.yuadl.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "download_tasks",
    indices = [
        Index(value = ["status"]),
        Index(value = ["platform", "itemId", "formatId"])
    ]
)
data class DownloadTaskEntity(
    @PrimaryKey val taskId: String,
    val platform: String,
    val itemId: String,
    val formatId: String,
    val sourceUrl: String,
    val canonicalUrl: String,
    val title: String,
    val authorName: String,
    val coverUrl: String?,
    val formatLabel: String,
    val qualityTier: String,
    val videoUrl: String,
    val audioUrl: String?,
    val backupUrlsJson: String,
    val headersJson: String,
    val deliveryType: String,
    val watermarkStatus: String,
    val targetFileName: String,
    val tempFilePath: String,
    val outputUriOrPath: String?,
    val status: String,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val errorMessage: String?,
    val recoverableVideoTempPath: String?,
    val recoverableAudioTempPath: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    @ColumnInfo(defaultValue = "'VIDEO'") val mediaType: String = "VIDEO",
    val batchId: String? = null,
    val batchLabel: String? = null,
    val batchIndex: Int? = null,
    val batchTotal: Int? = null,
    val mimeType: String? = null,
    val composerPayloadJson: String? = null,
    @ColumnInfo(defaultValue = "''") val description: String = "",
    val errorStage: String? = null,
    val diagnosticReport: String? = null,
    val stagingDirPath: String? = null,
    val verifiedWidth: Int? = null,
    val verifiedHeight: Int? = null,
    val verifiedFps: Double? = null,
    val verifiedVideoCodec: String? = null,
    val verifiedAudioCodec: String? = null,
    val verifiedBitrateBps: Long? = null,
    val verifiedDurationMs: Long? = null,
    val fallbackNotice: String? = null,
    val pairId: String? = null,
    val motionType: String? = null,
    val motionOutputMode: String? = null,
    val motionVideoUrl: String? = null,
    val motionBackupUrlsJson: String? = null,
    val telemetrySummary: String? = null,
    val progressStage: String? = null,
    @ColumnInfo(defaultValue = "0") val autoRetryCount: Int = 0,
    val waitReason: String? = null,
    val nextRetryAtEpochMs: Long? = null,
    val lastHttpStatus: Int? = null,
    val expectedValidator: String? = null,
    val backgroundEventsJson: String? = null
)

@Entity(
    tableName = "download_history",
    indices = [
        Index(value = ["platform", "itemId"]),
        Index(value = ["completedAtEpochMs"])
    ]
)
data class HistoryEntity(
    @PrimaryKey val id: String,
    val platform: String,
    val itemId: String,
    val formatId: String,
    val sourceUrl: String,
    val canonicalUrl: String,
    val title: String,
    val authorName: String,
    val coverUrl: String?,
    val fileName: String,
    val contentUri: String?,
    val filePath: String?,
    val fileSizeBytes: Long,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val fps: Double?,
    val videoCodec: String,
    val audioCodec: String,
    val videoBitrateBps: Long?,
    val audioBitrateBps: Long?,
    val totalBitrateBps: Long?,
    val dynamicRange: String,
    val container: String?,
    val watermarkStatus: String,
    val metadataVerified: Boolean,
    val completedAtEpochMs: Long,
    @ColumnInfo(defaultValue = "'VIDEO'") val mediaType: String = "VIDEO",
    val mimeType: String? = null,
    @ColumnInfo(defaultValue = "0") val isLocallySynthesized: Boolean = false,
    @ColumnInfo(defaultValue = "''") val description: String = "",
    val diagnosticReport: String? = null,
    val pairId: String? = null,
    val motionType: String? = null,
    val companionUri: String? = null,
    val companionFileName: String? = null
)
