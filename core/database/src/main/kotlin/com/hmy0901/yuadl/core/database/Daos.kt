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

    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED', 'DOWNLOADING', 'PAUSED', 'MUXING', 'COMPOSING', 'VERIFYING') ORDER BY createdAtEpochMs ASC")
    suspend fun getRecoverableTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE batchId = :batchId ORDER BY batchIndex ASC, createdAtEpochMs ASC")
    suspend fun getByBatchId(batchId: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getById(taskId: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE platform = :platform AND itemId = :itemId AND formatId = :formatId AND status IN ('QUEUED', 'DOWNLOADING', 'PAUSED') LIMIT 1")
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

    @Query("UPDATE download_tasks SET status = :status, errorMessage = :errorMessage, recoverableVideoTempPath = :recVideo, recoverableAudioTempPath = :recAudio, updatedAtEpochMs = :updatedAt WHERE taskId = :taskId")
    suspend fun updateStatusAndError(
        taskId: String,
        status: String,
        errorMessage: String?,
        recVideo: String?,
        recAudio: String?,
        updatedAt: Long
    )

    @Query("DELETE FROM download_tasks WHERE taskId = :taskId")
    suspend fun deleteById(taskId: String)

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearFinished()
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM download_history ORDER BY completedAtEpochMs DESC")
    fun observeAll(): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM download_history WHERE title LIKE '%' || :query || '%' OR authorName LIKE '%' || :query || '%' OR sourceUrl LIKE '%' || :query || '%' ORDER BY completedAtEpochMs DESC")
    fun search(query: String): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM download_history WHERE platform = :platform AND itemId = :itemId LIMIT 1")
    suspend fun findByPlatformAndItemId(platform: String, itemId: String): HistoryEntity?

    @Query("SELECT * FROM download_history WHERE platform = :platform AND itemId = :itemId AND formatId = :formatId LIMIT 1")
    suspend fun findByPlatformItemAndFormat(platform: String, itemId: String, formatId: String): HistoryEntity?

    @Query("SELECT * FROM download_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): HistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: HistoryEntity)

    @Query("DELETE FROM download_history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM download_history")
    suspend fun clearAll()
}
