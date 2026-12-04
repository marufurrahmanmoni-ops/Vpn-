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
    ],
    version = 2,
    exportSchema = true,
    // v2 only adds the sync tables, so Room generates the migration; existing data is kept.
    autoMigrations = [AutoMigration(from = 1, to = 2)],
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

    companion object {
        const val NAME = "cloudmerge.db"
    }
}
