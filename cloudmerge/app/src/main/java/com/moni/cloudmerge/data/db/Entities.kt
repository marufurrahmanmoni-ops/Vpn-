package com.moni.cloudmerge.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A connected Google account. No tokens or passwords are ever stored here. */
@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,          // lower-case e-mail
    val email: String,
    val displayName: String,
    val photoUrl: String?,
    val quotaLimit: Long?,               // null = unlimited
    val quotaUsage: Long,
    val usageInDrive: Long,
    val usageInTrash: Long,
    val quotaUpdatedAt: Long,
    val authState: String,               // AuthState
    val preferred: Boolean = false,
    val excludedFromUnified: Boolean = false,
    val addedAt: Long,
    val lastSyncAt: Long = 0,
    val changesPageToken: String? = null,
    val indexComplete: Boolean = false,
    val sortIndex: Int = 0,
    /** DriveAccess: FULL (whole Drive) or LIMITED (only files CloudMerge created). */
    @ColumnInfo(defaultValue = "FULL") val access: String = "FULL",
)

/** Local metadata cache: offline browsing, global search, analytics and duplicate detection. */
@Entity(
    tableName = "cached_files",
    primaryKeys = ["accountId", "fileId"],
    indices = [Index("accountId", "parentId"), Index("name"), Index("md5"), Index("size"), Index("starred")],
)
data class CachedFileEntity(
    val accountId: String,
    val fileId: String,
    val parentId: String?,
    val name: String,
    val mimeType: String,
    val size: Long,
    val modifiedTime: Long,
    val md5: String?,
    val starred: Boolean,
    val trashed: Boolean,
    val shared: Boolean,
    val ownedByMe: Boolean,
    val thumbnailLink: String?,
    val webViewLink: String?,
    val canCopy: Boolean,
    val canDownload: Boolean,
    val canEdit: Boolean,
    val chunkManifestId: String?,
    val encrypted: Boolean,
    val cachedAt: Long,
)

/** Favourites (kind=FAVORITE) and bookmarks (kind=BOOKMARK, folders only). */
@Entity(tableName = "favorites", primaryKeys = ["key", "kind"])
data class FavoriteEntity(
    val key: String,
    val kind: String,
    val sourceType: String,              // DRIVE | LOCAL
    val accountId: String?,
    val fileId: String?,
    val parentId: String?,
    val treeUri: String?,
    val documentUri: String?,
    val name: String,
    val mimeType: String,
    val isFolder: Boolean,
    val size: Long,
    val addedAt: Long,
)

@Entity(tableName = "recents")
data class RecentEntity(
    @PrimaryKey val key: String,
    val sourceType: String,
    val accountId: String?,
    val fileId: String?,
    val treeUri: String?,
    val documentUri: String?,
    val name: String,
    val mimeType: String,
    val size: Long,
    val openedAt: Long,
)

/**
 * One transfer. The queue is persisted, so transfers survive app restarts, process death and reboots.
 * Folder transfers are a parent row (isFolder) plus one child row per file.
 */
@Entity(tableName = "transfers", indices = [Index("status"), Index("parentJobId"), Index("createdAt")])
data class TransferEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val operation: String,               // COPY | MOVE
    val sourceType: String,              // LOCAL | DRIVE | CHUNKED
    val sourceAccountId: String?,
    val sourceRef: String,               // file id, document uri or manifest id
    val sourceParentRef: String?,        // for move: parent to detach from (same-account move)
    val sourceTreeUri: String?,
    val name: String,
    val mimeType: String,
    val isFolder: Boolean = false,
    val totalBytes: Long,
    val bytesDone: Long = 0,
    val destType: String,                // LOCAL | DRIVE | UNIFIED
    val destAccountId: String?,          // null + UNIFIED = allocate automatically
    val destParentRef: String,           // folder id, tree/document uri, or unified path ("a/b")
    val destTreeUri: String? = null,
    /** Sub-folder (relative to destParentRef) for files of a folder transfer, "a/b". */
    val relativeDir: String = "",
    /** Chunked files: manifest id (upload: manifest being written; download: manifest to rebuild). */
    val manifestId: String? = null,
    val status: String,                  // TransferStatus
    val error: String? = null,
    val uploadSessionUri: String? = null,
    val resultRef: String? = null,       // created file id / document uri
    val sourceMd5: String? = null,
    val parentJobId: Long? = null,
    val chunked: Boolean = false,
    val encrypt: Boolean = false,
    val wifiOnly: Boolean = false,
    val attempts: Int = 0,
    val speedBps: Long = 0,
    val priority: Int = 0,
    val scheduledAt: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val finishedAt: Long = 0,
    val origin: String = "USER",         // USER | BACKUP | BALANCE | MIGRATION
)

@Entity(tableName = "chunk_manifests")
data class ChunkManifestEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val totalSize: Long,
    val json: String,                    // ChunkManifest
    val complete: Boolean,
    val unifiedPath: String,
    val createdAt: Long,
)

@Entity(tableName = "backup_folders")
data class BackupFolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val treeUri: String,
    val label: String,
    val destUnifiedPath: String,         // e.g. "CloudMerge Backup/Camera"
    val destAccountId: String?,          // null = allocate by policy
    val includeImages: Boolean = true,
    val includeVideos: Boolean = true,
    val includeDocuments: Boolean = true,
    val includeOther: Boolean = false,
    val enabled: Boolean = true,
    val lastRunAt: Long = 0,
    val lastResult: String? = null,
)

/** What has already been backed up (incremental backup + duplicate prevention). */
@Entity(tableName = "backup_records", primaryKeys = ["folderId", "documentUri"])
data class BackupRecordEntity(
    val folderId: Long,
    val documentUri: String,
    val relativePath: String,
    val size: Long,
    val lastModified: Long,
    val accountId: String?,
    val driveFileId: String?,
    val transferId: Long?,
    val backedUpAt: Long,
)

/** Backup run history. */
@Entity(tableName = "backup_runs")
data class BackupRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long,
    val startedAt: Long,
    val finishedAt: Long,
    val scanned: Int,
    val queued: Int,
    val skipped: Int,
    val error: String?,
)

/** A folder pair kept in sync by a schedule (rclone copy / sync / bisync style). */
@Entity(tableName = "sync_tasks")
data class SyncTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val localTreeUri: String,
    val localLabel: String,
    val accountId: String,
    val remoteFolderId: String,          // "root" = My Drive
    val remoteLabel: String,
    val direction: String,               // SyncDirection
    val mode: String,                    // SyncMode
    val deleteExtras: Boolean = false,   // explicit opt-in for any deletion
    val intervalMinutes: Int = 0,        // 0 = manual only; WorkManager minimum is 15
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val enabled: Boolean = true,
    val lastRunAt: Long = 0,
    val lastResult: String? = null,
    val createdAt: Long,
)

/**
 * Per-path state of a sync task: the baseline after the last successful sync ([synced]) and, while
 * a transfer runs, what it is expected to produce. A null baseline side means "adopt at next scan".
 */
@Entity(tableName = "sync_state", primaryKeys = ["taskId", "path"], indices = [Index("pendingTransferId")])
data class SyncStateEntity(
    val taskId: Long,
    val path: String,
    val synced: Boolean = false,
    val localSize: Long? = null,
    val localModified: Long? = null,
    val remoteId: String? = null,
    val remoteMd5: String? = null,
    val remoteSize: Long? = null,
    val remoteModified: Long? = null,
    val pendingTransferId: Long? = null,
    val pendingKind: String? = null,     // UPLOAD | DOWNLOAD
    val pendingLocalSize: Long? = null,
    val pendingLocalModified: Long? = null,
    val pendingRemoteId: String? = null,
    val pendingRemoteMd5: String? = null,
    val pendingRemoteSize: Long? = null,
    val pendingRemoteModified: Long? = null,
    /** Old version to remove once the new transfer is verified (Drive file id or document uri). */
    val replaceRef: String? = null,
)

@Entity(tableName = "sync_runs", indices = [Index("taskId")])
data class SyncRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val startedAt: Long,
    val finishedAt: Long,
    val uploads: Int,
    val downloads: Int,
    val deletions: Int,
    val conflicts: Int,
    val conflictPaths: String? = null,   // first few, newline separated
    val error: String? = null,
)

/** Automatic photo backup: what happened to one phone photo/video for one target (Drive or a Photos library). */
@Entity(tableName = "media_backup", primaryKeys = ["mediaId", "target"], indices = [Index("transferId")])
data class MediaBackupEntity(
    val mediaId: Long,
    val target: String,            // "DRIVE" or "PHOTOS:<account>"
    val name: String,
    val size: Long,
    val modified: Long,
    val state: String,             // QUEUED, DONE, FAILED
    val transferId: Long? = null,  // Drive: the queued transfer
    val remoteId: String? = null,  // Drive file id or Photos media item id
    val error: String? = null,
    val updatedAt: Long,
)
