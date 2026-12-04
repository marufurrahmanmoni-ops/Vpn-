package com.moni.cloudmerge.data.db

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
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun files(): CachedFileDao
    abstract fun favorites(): FavoriteDao
    abstract fun recents(): RecentDao
    abstract fun transfers(): TransferDao
    abstract fun chunks(): ChunkDao
    abstract fun backup(): BackupDao

    companion object {
        const val NAME = "cloudmerge.db"
    }
}
