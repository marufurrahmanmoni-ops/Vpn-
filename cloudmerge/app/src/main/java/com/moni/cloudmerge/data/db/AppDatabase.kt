package com.moni.cloudmerge.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        AccountEntity::class,
        CachedFileEntity::class,
        FavoriteEntity::class,
        RecentEntity::class,
        TransferEntity::class,
        ChunkManifestEntity::class,
        BackupFolderEntity::class,
        BackupRecordEntity::class,
        BackupRunEntity::class,
        SyncTaskEntity::class,
        SyncStateEntity::class,
        SyncRunEntity::class,
        MediaBackupEntity::class,
    ],
    version = 4,
    exportSchema = true,
    // v2 and v3 only add tables (sync; automatic photo backup), so Room generates the migration; existing data is kept.
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun files(): CachedFileDao
    abstract fun favorites(): FavoriteDao
    abstract fun recents(): RecentDao
    abstract fun transfers(): TransferDao
    abstract fun chunks(): ChunkDao
    abstract fun backup(): BackupDao
    abstract fun sync(): SyncDao
    abstract fun media(): MediaBackupDao

    companion object {
        const val NAME = "cloudmerge.db"
    }
}
