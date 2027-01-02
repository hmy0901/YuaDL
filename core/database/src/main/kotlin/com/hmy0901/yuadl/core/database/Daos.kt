package com.hmy0901.yuadl.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED', 'RESOLVING', 'PROBING', 'DOWNLOADING', 'RECOVERING', 'WAITING_FOR_NETWORK', 'WAITING_FOR_SYSTEM', 'PAUSED', 'MUXING', 'PACKAGING', 'COMPOSING', 'VERIFYING', 'SAVING') ORDER BY createdAtEpochMs ASC")
    suspend fun getRecoverableTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED', 'RESOLVING', 'PROBING', 'DOWNLOADING', 'RECOVERING', 'WAITING_FOR_NETWORK', 'WAITING_FOR_SYSTEM', 'MUXING', 'PACKAGING', 'COMPOSING', 'VERIFYING', 'SAVING') ORDER BY createdAtEpochMs ASC")
    suspend fun getAutoRecoverableTasks(): List<DownloadTaskEntity>

    @Query("SELECT COUNT(*) FROM download_tasks WHERE status IN ('QUEUED', 'RESOLVING', 'PROBING', 'DOWNLOADING', 'RECOVERING', 'MUXING', 'PACKAGING', 'COMPOSING', 'VERIFYING', 'SAVING')")
    suspend fun countInFlightOrQueued(): Int

    @Query("SELECT * FROM download_tasks WHERE batchId = :batchId ORDER BY batchIndex ASC, createdAtEpochMs ASC")
    suspend fun getByBatchId(batchId: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getById(taskId: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE taskId IN (:taskIds)")
    suspend fun getByIds(taskIds: List<String>): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status = 'FAILED'")
    suspend fun getFailedTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks")
    suspend fun getAllSnapshot(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE platform = :platform AND itemId = :itemId AND formatId = :formatId AND status IN ('QUEUED', 'RESOLVING', 'PROBING', 'DOWNLOADING', 'RECOVERING', 'WAITING_FOR_NETWORK', 'WAITING_FOR_SYSTEM', 'PAUSED', 'MUXING', 'PACKAGING', 'COMPOSING', 'VERIFYING', 'SAVING') LIMIT 1")
    suspend fun findActiveDuplicate(platform: String, itemId: String, formatId: String): DownloadTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: DownloadTaskEntity)

    @Query("UPDATE download_tasks SET status = :status, downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, speedBytesPerSec = :speed, etaSeconds = :eta, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateProgress(
        taskId: String,
        status: String,
        downloadedBytes: Long,
        totalBytes: Long?,
        speed: Long,
        eta: Long?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET status = :status, progressStage = :progressStage, downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, speedBytesPerSec = :speed, etaSeconds = :eta, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateStagedProgress(
        taskId: String,
        status: String,
        progressStage: String?,
        downloadedBytes: Long,
        totalBytes: Long?,
        speed: Long,
        eta: Long?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET status = :status, errorMessage = :errorMessage, recoverableVideoTempPath = :recVideo, recoverableAudioTempPath = :recAudio, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateStatusAndError(
        taskId: String,
        status: String,
        errorMessage: String?,
        recVideo: String?,
        recAudio: String?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET status = :status, errorMessage = :errorMessage, errorStage = :errorStage, diagnosticReport = :diagnosticReport, recoverableVideoTempPath = :recVideo, recoverableAudioTempPath = :recAudio, stagingDirPath = :stagingDirPath, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateFailureWithDiagnostics(
        taskId: String,
        status: String,
        errorMessage: String?,
        errorStage: String?,
        diagnosticReport: String?,
        recVideo: String?,
        recAudio: String?,
        stagingDirPath: String?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET status = :status, waitReason = :waitReason, errorMessage = :errorMessage, autoRetryCount = :autoRetryCount, nextRetryAtEpochMs = :nextRetryAtEpochMs, lastHttpStatus = :lastHttpStatus, expectedValidator = :expectedValidator, backgroundEventsJson = :backgroundEventsJson, diagnosticReport = :diagnosticReport, speedBytesPerSec = 0, etaSeconds = NULL, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateWaitState(
        taskId: String,
        status: String,
        waitReason: String?,
        errorMessage: String?,
        autoRetryCount: Int,
        nextRetryAtEpochMs: Long?,
        lastHttpStatus: Int?,
        expectedValidator: String?,
        backgroundEventsJson: String?,
        diagnosticReport: String?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET videoUrl = :videoUrl, backupUrlsJson = :backupUrlsJson, motionVideoUrl = :motionVideoUrl, motionBackupUrlsJson = :motionBackupUrlsJson, expectedValidator = :expectedValidator, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateRefreshedUrls(
        taskId: String,
        videoUrl: String,
        backupUrlsJson: String,
        motionVideoUrl: String?,
        motionBackupUrlsJson: String?,
        expectedValidator: String?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET backgroundEventsJson = :backgroundEventsJson, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateBackgroundEvents(
        taskId: String,
        backgroundEventsJson: String?,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET description = :description WHERE platform = :platform AND itemId = :itemId AND (description = '' OR description IS NULL)")
    suspend fun backfillDescription(platform: String, itemId: String, description: String)

    @Query("DELETE FROM download_tasks WHERE taskId = :taskId")
    suspend fun deleteById(taskId: String)

    @Query("DELETE FROM download_tasks WHERE taskId IN (:taskIds)")
    suspend fun deleteByIds(taskIds: List<String>)

    @Query("DELETE FROM download_tasks WHERE status = 'FAILED'")
    suspend fun deleteFailed()

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearFinished()
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM download_history ORDER BY completedAtEpochMs DESC")
    fun observeAll(): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM download_history WHERE title LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%' OR authorName LIKE '%' || :query || '%' OR sourceUrl LIKE '%' || :query || '%' ORDER BY completedAtEpochMs DESC")
    fun search(query: String): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM download_history WHERE platform = :platform AND itemId = :itemId LIMIT 1")
    suspend fun findByPlatformAndItemId(platform: String, itemId: String): HistoryEntity?

    @Query("SELECT * FROM download_history WHERE platform = :platform AND itemId = :itemId AND formatId = :formatId LIMIT 1")
    suspend fun findByPlatformItemAndFormat(platform: String, itemId: String, formatId: String): HistoryEntity?

    @Query("SELECT * FROM download_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): HistoryEntity?

    @Query("SELECT * FROM download_history WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<HistoryEntity>

    @Query("SELECT COUNT(*) FROM download_history WHERE contentUri = :contentUri")
    suspend fun countByContentUri(contentUri: String): Int

    @Query("SELECT COUNT(*) FROM download_history WHERE filePath = :filePath")
    suspend fun countByFilePath(filePath: String): Int

    @Query("UPDATE download_history SET description = :description WHERE platform = :platform AND itemId = :itemId AND (description = '' OR description IS NULL)")
    suspend fun backfillDescription(platform: String, itemId: String, description: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: HistoryEntity)

    @Query("DELETE FROM download_history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM download_history WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM download_history")
    suspend fun clearAll()
}
