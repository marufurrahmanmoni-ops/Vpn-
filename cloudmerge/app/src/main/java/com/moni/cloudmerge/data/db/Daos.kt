package com.moni.cloudmerge.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY sortIndex, addedAt")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY sortIndex, addedAt")
    suspend fun all(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: String): AccountEntity?

    @Upsert
    suspend fun upsert(account: AccountEntity)

    @Query("UPDATE accounts SET displayName = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    @Query("UPDATE accounts SET authState = :state WHERE id = :id")
    suspend fun setAuthState(id: String, state: String)

    @Query("UPDATE accounts SET quotaLimit = :limit, quotaUsage = :usage, usageInDrive = :inDrive, usageInTrash = :inTrash, quotaUpdatedAt = :at WHERE id = :id")
    suspend fun setQuota(id: String, limit: Long?, usage: Long, inDrive: Long, inTrash: Long, at: Long)

    @Query("UPDATE accounts SET preferred = (id = :id)")
    suspend fun setPreferred(id: String)

    @Query("UPDATE accounts SET excludedFromUnified = :excluded WHERE id = :id")
    suspend fun setExcluded(id: String, excluded: Boolean)

    @Query("UPDATE accounts SET changesPageToken = :token, lastSyncAt = :at, indexComplete = :complete WHERE id = :id")
    suspend fun setSyncState(id: String, token: String?, at: Long, complete: Boolean)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun count(): Int
}

data class KindBytes(val mimeType: String, val bytes: Long, val files: Int)

@Dao
interface CachedFileDao {
    @Query("SELECT * FROM cached_files WHERE accountId = :account AND parentId = :parent AND trashed = 0")
    suspend fun children(account: String, parent: String): List<CachedFileEntity>

    @Query("SELECT * FROM cached_files WHERE accountId = :account AND fileId = :id")
    suspend fun get(account: String, id: String): CachedFileEntity?

    @Upsert
    suspend fun upsertAll(files: List<CachedFileEntity>)

    @Transaction
    suspend fun replaceChildren(account: String, parent: String, files: List<CachedFileEntity>) {
        deleteChildren(account, parent)
        upsertAll(files)
    }

    @Query("DELETE FROM cached_files WHERE accountId = :account AND parentId = :parent")
    suspend fun deleteChildren(account: String, parent: String)

    @Query("DELETE FROM cached_files WHERE accountId = :account AND fileId = :id")
    suspend fun delete(account: String, id: String)

    @Query("DELETE FROM cached_files WHERE accountId = :account")
    suspend fun deleteAccount(account: String)

    @Query("SELECT * FROM cached_files WHERE trashed = 0 AND name LIKE '%' || :text || '%' ESCAPE '\\' ORDER BY modifiedTime DESC LIMIT :limit")
    suspend fun search(text: String, limit: Int = 300): List<CachedFileEntity>

    @Query("SELECT * FROM cached_files WHERE starred = 1 AND trashed = 0 ORDER BY name")
    suspend fun starred(): List<CachedFileEntity>

    @Query("SELECT * FROM cached_files WHERE trashed = 1 ORDER BY modifiedTime DESC")
    suspend fun trashed(): List<CachedFileEntity>

    @Query("SELECT accountId, fileId, parentId, name, mimeType, size, md5, modifiedTime, trashed FROM cached_files")
    suspend fun allForAnalysis(): List<AnalysisRow>

    @Query("SELECT COUNT(*) FROM cached_files WHERE accountId = :account")
    suspend fun count(account: String): Int

    @Query("SELECT * FROM cached_files WHERE chunkManifestId IS NOT NULL")
    suspend fun chunkFiles(): List<CachedFileEntity>
}

data class AnalysisRow(
    val accountId: String,
    val fileId: String,
    val parentId: String?,
    val name: String,
    val mimeType: String,
    val size: Long,
    val md5: String?,
    val modifiedTime: Long,
    val trashed: Boolean,
)

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites WHERE kind = :kind ORDER BY addedAt DESC")
    fun observe(kind: String): Flow<List<FavoriteEntity>>

    @Query("SELECT `key` FROM favorites WHERE kind = :kind")
    fun observeKeys(kind: String): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(f: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE `key` = :key AND kind = :kind")
    suspend fun delete(key: String, kind: String)

    @Query("SELECT * FROM favorites")
    suspend fun all(): List<FavoriteEntity>
}

@Dao
interface RecentDao {
    @Query("SELECT * FROM recents ORDER BY openedAt DESC LIMIT :limit")
    fun observe(limit: Int = 30): Flow<List<RecentEntity>>

    @Upsert
    suspend fun upsert(r: RecentEntity)

    @Query("DELETE FROM recents WHERE `key` NOT IN (SELECT `key` FROM recents ORDER BY openedAt DESC LIMIT 200)")
    suspend fun trim()

    @Query("DELETE FROM recents")
    suspend fun clear()
}

data class TransferTotals(val uploaded: Long?, val downloaded: Long?, val completed: Int, val failed: Int)

@Dao
interface TransferDao {
    @Query("SELECT * FROM transfers WHERE isFolder = 0 OR parentJobId IS NULL ORDER BY createdAt DESC LIMIT 500")
    fun observeAll(): Flow<List<TransferEntity>>

    @Query("SELECT * FROM transfers WHERE status IN ('RUNNING','QUEUED','WAITING') ORDER BY priority DESC, createdAt LIMIT 50")
    fun observeActive(): Flow<List<TransferEntity>>

    @Query("SELECT * FROM transfers WHERE id = :id")
    suspend fun get(id: Long): TransferEntity?

    @Query("SELECT * FROM transfers WHERE id = :id")
    fun observe(id: Long): Flow<TransferEntity?>

    @Query("SELECT status FROM transfers WHERE id = :id")
    suspend fun status(id: Long): String?

    @Insert
    suspend fun insert(t: TransferEntity): Long

    @Insert
    suspend fun insertAll(t: List<TransferEntity>): List<Long>

    @Upsert
    suspend fun update(t: TransferEntity)

    @Query("UPDATE transfers SET status = :status, error = :error, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, error: String?, now: Long)

    @Query("UPDATE transfers SET bytesDone = :done, speedBps = :speed, updatedAt = :now WHERE id = :id")
    suspend fun setProgress(id: Long, done: Long, speed: Long, now: Long)

    /** Next runnable job: queued, not a folder container, scheduled time reached. */
    @Query("SELECT * FROM transfers WHERE status = 'QUEUED' AND isFolder = 0 AND scheduledAt <= :now ORDER BY priority DESC, createdAt LIMIT :limit")
    suspend fun nextQueued(now: Long, limit: Int): List<TransferEntity>

    @Query("SELECT MIN(scheduledAt) FROM transfers WHERE status = 'QUEUED' AND scheduledAt > :now")
    suspend fun nextScheduledTime(now: Long): Long?

    @Query("SELECT COUNT(*) FROM transfers WHERE status IN ('QUEUED','RUNNING') AND isFolder = 0")
    suspend fun pendingCount(): Int

    @Query("SELECT COUNT(*) FROM transfers WHERE status IN ('QUEUED','RUNNING') AND isFolder = 0 AND wifiOnly = 1")
    suspend fun pendingWifiOnlyCount(): Int

    /** After a crash/restart RUNNING jobs are re-queued (they resume from their saved offset). */
    @Query("UPDATE transfers SET status = 'QUEUED' WHERE status = 'RUNNING'")
    suspend fun requeueInterrupted()

    @Query("SELECT * FROM transfers WHERE parentJobId = :parent")
    suspend fun children(parent: Long): List<TransferEntity>

    @Query("UPDATE transfers SET status = :status, updatedAt = :now WHERE (id = :id OR parentJobId = :id) AND status IN (:from)")
    suspend fun setStatusTree(id: Long, status: String, from: List<String>, now: Long)

    @Query("DELETE FROM transfers WHERE status IN ('COMPLETED','CANCELLED')")
    suspend fun clearFinished()

    // CASE instead of FILTER: Android 10 ships SQLite 3.22 (FILTER needs 3.30).
    @Query("SELECT SUM(CASE WHEN destType != 'LOCAL' AND status = 'COMPLETED' THEN totalBytes ELSE 0 END) AS uploaded, SUM(CASE WHEN destType = 'LOCAL' AND status = 'COMPLETED' THEN totalBytes ELSE 0 END) AS downloaded, SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END) AS completed, SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS failed FROM transfers WHERE isFolder = 0")
    fun observeTotals(): Flow<TransferTotals>

    /** Bytes promised to queued uploads per destination account (allocation must not overcommit). */
    @Query("SELECT destAccountId AS accountId, SUM(totalBytes - bytesDone) AS bytes FROM transfers WHERE status IN ('QUEUED','RUNNING') AND destType != 'LOCAL' AND destAccountId IS NOT NULL GROUP BY destAccountId")
    suspend fun pendingBytesByAccount(): List<AccountBytes>
}

data class AccountBytes(val accountId: String, val bytes: Long)

@Dao
interface ChunkDao {
    @Upsert
    suspend fun upsert(m: ChunkManifestEntity)

    @Query("SELECT * FROM chunk_manifests WHERE id = :id")
    suspend fun get(id: String): ChunkManifestEntity?

    @Query("SELECT * FROM chunk_manifests ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ChunkManifestEntity>>

    @Query("SELECT * FROM chunk_manifests ORDER BY createdAt DESC")
    suspend fun all(): List<ChunkManifestEntity>

    @Query("DELETE FROM chunk_manifests WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface BackupDao {
    @Query("SELECT * FROM backup_folders ORDER BY id")
    fun observeFolders(): Flow<List<BackupFolderEntity>>

    @Query("SELECT * FROM backup_folders WHERE enabled = 1")
    suspend fun enabledFolders(): List<BackupFolderEntity>

    @Query("SELECT * FROM backup_folders WHERE id = :id")
    suspend fun folder(id: Long): BackupFolderEntity?

    @Insert
    suspend fun insertFolder(f: BackupFolderEntity): Long

    @Upsert
    suspend fun updateFolder(f: BackupFolderEntity)

    @Query("DELETE FROM backup_folders WHERE id = :id")
    suspend fun deleteFolder(id: Long)

    @Query("SELECT * FROM backup_records WHERE folderId = :folderId")
    suspend fun records(folderId: Long): List<BackupRecordEntity>

    @Upsert
    suspend fun upsertRecord(r: BackupRecordEntity)

    @Query("UPDATE backup_records SET driveFileId = :fileId, accountId = :account WHERE transferId = :transferId")
    suspend fun completeRecord(transferId: Long, fileId: String, account: String)

    @Query("DELETE FROM backup_records WHERE folderId = :folderId")
    suspend fun deleteRecords(folderId: Long)

    @Insert
    suspend fun insertRun(r: BackupRunEntity)

    @Query("SELECT * FROM backup_runs ORDER BY startedAt DESC LIMIT 100")
    fun observeRuns(): Flow<List<BackupRunEntity>>
}

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_tasks ORDER BY id")
    fun observeTasks(): Flow<List<SyncTaskEntity>>

    @Query("SELECT * FROM sync_tasks ORDER BY id")
    suspend fun tasks(): List<SyncTaskEntity>

    @Query("SELECT * FROM sync_tasks WHERE id = :id")
    suspend fun task(id: Long): SyncTaskEntity?

    @Insert
    suspend fun insertTask(t: SyncTaskEntity): Long

    @Upsert
    suspend fun updateTask(t: SyncTaskEntity)

    @Query("DELETE FROM sync_tasks WHERE id = :id")
    suspend fun deleteTask(id: Long)

    @Query("SELECT * FROM sync_state WHERE taskId = :taskId")
    suspend fun states(taskId: Long): List<SyncStateEntity>

    @Query("SELECT * FROM sync_state WHERE pendingTransferId = :transferId")
    suspend fun stateByTransfer(transferId: Long): SyncStateEntity?

    @Upsert
    suspend fun upsertState(s: SyncStateEntity)

    @Query("DELETE FROM sync_state WHERE taskId = :taskId AND path = :path")
    suspend fun deleteState(taskId: Long, path: String)

    @Query("DELETE FROM sync_state WHERE taskId = :taskId")
    suspend fun deleteStates(taskId: Long)

    @Insert
    suspend fun insertRun(r: SyncRunEntity)

    @Query("SELECT * FROM sync_runs ORDER BY startedAt DESC LIMIT 100")
    fun observeRuns(): Flow<List<SyncRunEntity>>

    @Query("DELETE FROM sync_runs WHERE taskId = :taskId")
    suspend fun deleteRuns(taskId: Long)
}

@Dao
interface MediaBackupDao {
    @Query("SELECT * FROM media_backup")
    suspend fun all(): List<MediaBackupEntity>

    @androidx.room.Upsert
    suspend fun upsert(e: MediaBackupEntity)

    @Query("SELECT * FROM media_backup WHERE transferId = :transferId LIMIT 1")
    suspend fun byTransfer(transferId: Long): MediaBackupEntity?

    @Query("SELECT state, COUNT(*) AS n FROM media_backup WHERE target = :target GROUP BY state")
    fun observeCounts(target: String): Flow<List<StateCount>>

    @Query("DELETE FROM media_backup")
    suspend fun clear()
}

data class StateCount(val state: String, val n: Int)
