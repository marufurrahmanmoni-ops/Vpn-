package com.moni.cloudmerge.data.repo

import com.moni.cloudmerge.data.db.FavoriteDao
import com.moni.cloudmerge.data.db.FavoriteEntity
import com.moni.cloudmerge.data.db.RecentDao
import com.moni.cloudmerge.data.db.RecentEntity
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Favourites, bookmarks and recent files (stored locally only). */
@Singleton
class LibraryRepository @Inject constructor(private val favorites: FavoriteDao, private val recents: RecentDao) {
    val favoriteItems: Flow<List<FileItem>> = favorites.observe(FAVORITE).map { l -> l.map { it.toItem() } }
    val bookmarkItems: Flow<List<FileItem>> = favorites.observe(BOOKMARK).map { l -> l.map { it.toItem() } }
    val favoriteKeys: Flow<Set<String>> = favorites.observeKeys(FAVORITE).map { it.toSet() }
    val recentItems: Flow<List<FileItem>> = recents.observe().map { l -> l.map { it.toItem() } }

    suspend fun setFavorite(item: FileItem, on: Boolean, kind: String = FAVORITE) {
        if (!on) { favorites.delete(item.key, kind); return }
        val d = item.source as? FileSource.Drive
        val l = item.source as? FileSource.Local
        favorites.insert(FavoriteEntity(item.key, kind, if (d != null) "DRIVE" else "LOCAL", d?.accountId, d?.fileId, d?.parentId, l?.treeUri, l?.documentUri,
            item.name, item.mimeType, item.isFolder, item.size, System.currentTimeMillis()))
    }

    suspend fun touchRecent(item: FileItem) {
        if (item.isFolder) return
        val d = item.source as? FileSource.Drive
        val l = item.source as? FileSource.Local
        recents.upsert(RecentEntity(item.key, if (d != null) "DRIVE" else "LOCAL", d?.accountId, d?.fileId, l?.treeUri, l?.documentUri, item.name, item.mimeType, item.size, System.currentTimeMillis()))
        recents.trim()
    }

    suspend fun clearRecents() = recents.clear()

    companion object {
        const val FAVORITE = "FAVORITE"
        const val BOOKMARK = "BOOKMARK"
    }
}

private fun FavoriteEntity.toItem() = FileItem(
    key = key, name = name, mimeType = mimeType, isFolder = isFolder, size = size, modifiedTime = addedAt,
    source = if (sourceType == "DRIVE") FileSource.Drive(accountId!!, fileId!!, parentId) else FileSource.Local(treeUri!!, documentUri!!),
)

private fun RecentEntity.toItem() = FileItem(
    key = key, name = name, mimeType = mimeType, isFolder = false, size = size, modifiedTime = openedAt,
    source = if (sourceType == "DRIVE") FileSource.Drive(accountId!!, fileId!!, null) else FileSource.Local(treeUri!!, documentUri!!),
)
