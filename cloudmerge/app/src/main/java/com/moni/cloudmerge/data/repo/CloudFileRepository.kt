package com.moni.cloudmerge.data.repo

import com.moni.cloudmerge.data.db.AccountDao
import com.moni.cloudmerge.data.db.CachedFileDao
import com.moni.cloudmerge.data.db.CachedFileEntity
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.DriveApi.Companion.q
import com.moni.cloudmerge.data.drive.DriveFile
import com.moni.cloudmerge.data.drive.DriveFileMetadata
import com.moni.cloudmerge.data.drive.DrivePermission
import com.moni.cloudmerge.data.drive.SharedDrive
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.MimeKinds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A page of a folder listing. [fromCache] = served from the offline metadata cache. */
data class FilePage(val items: List<FileItem>, val nextPageToken: String?, val fromCache: Boolean = false, val errors: List<String> = emptyList())

/** Special Drive collections. */
enum class DriveCollection { STARRED, SHARED_WITH_ME, RECENT, TRASH }

@Singleton
class CloudFileRepository @Inject constructor(
    private val drive: DriveApi,
    private val cache: CachedFileDao,
    private val accounts: AccountDao,
) {
    // ---- Single account --------------------------------------------------------------------------

    suspend fun listFolder(accountId: String, folderId: String, pageToken: String? = null, showHidden: Boolean = false): FilePage {
        return try {
            val page = drive.listFiles(accountId, "${q(folderId)} in parents and trashed = false", pageToken)
            val entities = page.files.map { it.toEntity(accountId, folderId) }
            if (pageToken == null) cache.replaceChildren(accountId, folderId, entities) else cache.upsertAll(entities)
            FilePage(page.files.map { it.toItem(accountId, folderId) }.filterHidden(showHidden), page.nextPageToken)
        } catch (e: Exception) {
            if (pageToken != null) throw e
            // Offline: show the cached metadata (read-only browsing).
            val cached = cache.children(accountId, folderId)
            if (cached.isEmpty()) throw e
            FilePage(cached.map { it.toItem() }.filterHidden(showHidden), null, fromCache = true, errors = listOf(e.message ?: e.javaClass.simpleName))
        }
    }

    suspend fun listCollection(accountId: String, collection: DriveCollection, pageToken: String? = null): FilePage {
        val (query, order) = when (collection) {
            DriveCollection.STARRED -> "starred = true and trashed = false" to "folder,name_natural"
            DriveCollection.SHARED_WITH_ME -> "sharedWithMe = true and trashed = false" to "sharedWithMeTime desc"
            DriveCollection.RECENT -> "trashed = false and mimeType != ${q(MimeKinds.FOLDER)}" to "modifiedTime desc"
            DriveCollection.TRASH -> "trashed = true" to "modifiedTime desc"
        }
        val page = drive.listFiles(accountId, query, pageToken, orderBy = order, corpora = "user")
        if (collection != DriveCollection.SHARED_WITH_ME) cache.upsertAll(page.files.map { it.toEntity(accountId, it.parents?.firstOrNull()) })
        return FilePage(page.files.map { it.toItem(accountId, it.parents?.firstOrNull()) }, page.nextPageToken)
    }

    suspend fun sharedDrives(accountId: String): List<SharedDrive> = drive.sharedDrives(accountId).drives

    suspend fun listSharedDrive(accountId: String, driveId: String, folderId: String, pageToken: String?): FilePage {
        val page = drive.listFiles(accountId, "${q(folderId)} in parents and trashed = false", pageToken, driveId = driveId)
        return FilePage(page.files.map { it.toItem(accountId, folderId) }, page.nextPageToken)
    }

    // ---- Unified virtual drive -------------------------------------------------------------------

    private val pathCache = ConcurrentHashMap<String, String>() // "account|a/b" -> folderId
    private val ensureLock = Mutex()

    private suspend fun usableAccounts(): List<String> =
        accounts.all().filter { it.authState == AuthState.OK.name && !it.excludedFromUnified }.map { it.id }

    /** Finds the folder at [path] in one account (null when it does not exist there). */
    suspend fun resolvePath(accountId: String, path: List<String>): String? {
        var parent = "root"
        for ((i, segment) in path.withIndex()) {
            val key = accountId + "|" + path.subList(0, i + 1).joinToString("/")
            val cached = pathCache[key]
            if (cached != null) { parent = cached; continue }
            val found = drive.listFiles(
                accountId,
                "name = ${q(segment)} and ${q(parent)} in parents and mimeType = ${q(MimeKinds.FOLDER)} and trashed = false",
                pageSize = 10, orderBy = "createdTime", fields = "files(id)",
            ).files.firstOrNull() ?: return null
            pathCache[key] = found.id
            parent = found.id
        }
        return parent
    }

    /** Creates any missing folders of [path] in [accountId] and returns the deepest folder id. */
    suspend fun ensurePath(accountId: String, path: List<String>): String = ensureUnder(accountId, "root", path)

    /** Creates any missing folders of [path] below folder [baseId] and returns the deepest folder id. */
    suspend fun ensureUnder(accountId: String, baseId: String, path: List<String>): String = ensureLock.withLock {
        var parent = baseId
        for ((i, segment) in path.withIndex()) {
            val key = accountId + "|" + (if (baseId == "root") "" else "#$baseId/") + path.subList(0, i + 1).joinToString("/")
            parent = pathCache[key] ?: run {
                val existing = drive.listFiles(
                    accountId,
                    "name = ${q(segment)} and ${q(parent)} in parents and mimeType = ${q(MimeKinds.FOLDER)} and trashed = false",
                    pageSize = 10, orderBy = "createdTime", fields = "files(id)",
                ).files.firstOrNull()?.id
                (existing ?: drive.createFolder(accountId, segment, parent).id).also { pathCache[key] = it }
            }
        }
        parent
    }

    fun invalidatePaths() = pathCache.clear()

    /**
     * Lists the unified folder [path]: the same-named folder of every account is merged into one
     * virtual folder; files keep their account; same-name files in different accounts are flagged.
     */
    suspend fun listUnified(path: List<String>, showHidden: Boolean = false): FilePage = coroutineScope {
        val gate = Semaphore(6)
        val errors = mutableListOf<String>()
        val perAccount = usableAccounts().map { account ->
            async {
                gate.withPermit {
                    runCatching {
                        val folderId = resolvePath(account, path) ?: return@runCatching emptyList<FileItem>()
                        val items = mutableListOf<FileItem>()
                        var token: String? = null
                        var pages = 0
                        do {
                            val page = listFolder(account, folderId, token, showHidden)
                            items += page.items
                            token = page.nextPageToken
                        } while (token != null && ++pages < 25)
                        items
                    }.getOrElse { synchronized(errors) { errors += "$account: ${it.message}" }; emptyList() }
                }
            }
        }.awaitAll().flatten()
        FilePage(mergeUnified(perAccount), null, errors = errors)
    }

    // ---- Search ----------------------------------------------------------------------------------

    /** Global search over every connected account (live), falling back to the offline index. */
    suspend fun search(text: String, accountIds: List<String>? = null): FilePage = coroutineScope {
        val term = text.trim()
        if (term.isEmpty()) return@coroutineScope FilePage(emptyList(), null)
        val targets = accountIds ?: usableAccounts()
        val gate = Semaphore(6)
        val errors = mutableListOf<String>()
        val live = targets.map { account ->
            async {
                gate.withPermit {
                    runCatching {
                        drive.listFiles(account, "(name contains ${q(term)} or fullText contains ${q(term)}) and trashed = false", pageSize = 100, orderBy = null)
                            .files.map { it.toItem(account, it.parents?.firstOrNull()) }
                    }.getOrElse { synchronized(errors) { errors += "$account: ${it.message}" }; null }
                }
            }
        }.awaitAll()
        val ok = live.filterNotNull().flatten()
        if (errors.isNotEmpty() && ok.isEmpty()) {
            val escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            FilePage(cache.search(escaped).map { it.toItem() }, null, fromCache = true, errors = errors)
        } else FilePage(ok, null, errors = errors)
    }

    // ---- Operations ------------------------------------------------------------------------------

    suspend fun createFolder(accountId: String, parentId: String, name: String): FileItem =
        drive.createFolder(accountId, name, parentId).toItem(accountId, parentId).also { invalidatePaths() }

    suspend fun rename(src: FileSource.Drive, newName: String): FileItem =
        drive.update(src.accountId, src.fileId, DriveFileMetadata(name = newName)).toItem(src.accountId, src.parentId).also {
            invalidatePaths(); cache.upsertAll(listOf(drive.getFile(src.accountId, src.fileId).toEntity(src.accountId, src.parentId)))
        }

    suspend fun trash(src: FileSource.Drive) { drive.trash(src.accountId, src.fileId); cache.delete(src.accountId, src.fileId); invalidatePaths() }
    suspend fun restore(src: FileSource.Drive) { drive.untrash(src.accountId, src.fileId) }
    suspend fun deleteForever(src: FileSource.Drive) { drive.delete(src.accountId, src.fileId); cache.delete(src.accountId, src.fileId) }
    suspend fun emptyTrash(accountId: String) = drive.emptyTrash(accountId)
    suspend fun setStarred(src: FileSource.Drive, starred: Boolean) { drive.update(src.accountId, src.fileId, DriveFileMetadata(starred = starred)) }

    /** Same-account move: metadata only, instant, nothing re-uploaded. */
    suspend fun moveWithinAccount(src: FileSource.Drive, newParentId: String): FileItem {
        val current = src.parentId ?: drive.getFile(src.accountId, src.fileId, "parents").parents?.joinToString(",")
        return drive.update(src.accountId, src.fileId, addParents = newParentId, removeParents = current).toItem(src.accountId, newParentId).also { invalidatePaths() }
    }

    suspend fun details(src: FileSource.Drive): FileItem = drive.getFile(src.accountId, src.fileId).toItem(src.accountId, src.parentId)

    /** "Anyone with the link can view" sharing link. */
    suspend fun createShareLink(src: FileSource.Drive): String {
        drive.createPermission(src.accountId, src.fileId, DrivePermission(type = "anyone", role = "reader", allowFileDiscovery = false))
        return drive.getFile(src.accountId, src.fileId, "webViewLink").webViewLink ?: "https://drive.google.com/open?id=${src.fileId}"
    }

    suspend fun permissions(src: FileSource.Drive): List<DrivePermission> = drive.listPermissions(src.accountId, src.fileId)
    suspend fun share(src: FileSource.Drive, email: String, role: String, notify: Boolean): DrivePermission =
        drive.createPermission(src.accountId, src.fileId, DrivePermission(type = "user", role = role, emailAddress = email.trim()), notify)
    suspend fun removePermission(src: FileSource.Drive, permissionId: String) = drive.deletePermission(src.accountId, src.fileId, permissionId)

    companion object {
        fun mergeUnified(items: List<FileItem>): List<FileItem> {
            val folders = items.filter { it.isFolder }.groupBy { it.name }
            val mergedFolders = folders.map { (name, group) ->
                val sources = group.mapNotNull { it.source as? FileSource.Drive }
                group.first().copy(
                    key = "unified-folder:$name",
                    mergedSources = sources,
                    size = -1,
                    modifiedTime = group.maxOf { it.modifiedTime },
                    canEdit = group.all { it.canEdit },
                )
            }
            val files = items.filter { !it.isFolder }
            val conflicts = files.groupBy { it.name }.filter { it.value.size > 1 }.keys
            return mergedFolders + files.map { if (it.name in conflicts) it.copy(nameConflict = true) else it }
        }

        private fun List<FileItem>.filterHidden(show: Boolean) = if (show) this else filterNot { it.hidden }
    }
}

// ---- Mapping -------------------------------------------------------------------------------------

const val APP_PROP_MANIFEST = "cmManifest"
const val APP_PROP_CHUNK = "cmChunk"
const val APP_PROP_ENCRYPTED = "cmEnc"
const val APP_PROP_SIZE = "cmSize"
const val MANIFEST_SUFFIX = ".cmmanifest.json"
const val CHUNK_FOLDER = ".cloudmerge-chunks"

fun DriveFile.toItem(accountId: String, parentId: String?): FileItem {
    val effectiveMime = if (mimeType == MimeKinds.SHORTCUT) shortcutDetails?.targetMimeType ?: mimeType else mimeType
    val manifest = appProperties?.get(APP_PROP_MANIFEST)?.takeIf { appProperties?.containsKey(APP_PROP_CHUNK) != true }
    return FileItem(
        key = "$accountId/$id",
        // A chunked virtual file is represented by its manifest; show the original name and size.
        name = if (manifest != null) name.removeSuffix(MANIFEST_SUFFIX) else name,
        mimeType = effectiveMime,
        isFolder = effectiveMime == MimeKinds.FOLDER,
        size = if (manifest != null) appProperties?.get(APP_PROP_SIZE)?.toLongOrNull() ?: -1 else sizeBytes,
        modifiedTime = modifiedMillis,
        source = FileSource.Drive(accountId, if (mimeType == MimeKinds.SHORTCUT) shortcutDetails?.targetId ?: id else id, parentId ?: parents?.firstOrNull()),
        md5 = md5Checksum,
        thumbnailLink = thumbnailLink,
        starred = starred == true,
        shared = shared == true,
        trashed = trashed == true,
        webViewLink = webViewLink,
        canCopy = capabilities?.canCopy != false,
        canDownload = capabilities?.canDownload != false,
        canEdit = capabilities?.canEdit != false,
        hidden = name.startsWith("."),
        chunkManifestId = manifest,
        encrypted = appProperties?.get(APP_PROP_ENCRYPTED) == "1",
    )
}

fun DriveFile.toEntity(accountId: String, parentId: String?) = CachedFileEntity(
    accountId = accountId,
    fileId = id,
    parentId = parentId ?: parents?.firstOrNull(),
    name = name,
    mimeType = mimeType,
    size = sizeBytes,
    modifiedTime = modifiedMillis,
    md5 = md5Checksum,
    starred = starred == true,
    trashed = trashed == true,
    shared = shared == true,
    ownedByMe = ownedByMe != false,
    thumbnailLink = thumbnailLink,
    webViewLink = webViewLink,
    canCopy = capabilities?.canCopy != false,
    canDownload = capabilities?.canDownload != false,
    canEdit = capabilities?.canEdit != false,
    chunkManifestId = appProperties?.get(APP_PROP_MANIFEST),
    encrypted = appProperties?.get(APP_PROP_ENCRYPTED) == "1",
    cachedAt = System.currentTimeMillis(),
)

fun CachedFileEntity.toItem() = FileItem(
    key = "$accountId/$fileId",
    name = name,
    mimeType = mimeType,
    isFolder = mimeType == MimeKinds.FOLDER,
    size = size,
    modifiedTime = modifiedTime,
    source = FileSource.Drive(accountId, fileId, parentId),
    md5 = md5,
    thumbnailLink = thumbnailLink,
    starred = starred,
    shared = shared,
    trashed = trashed,
    webViewLink = webViewLink,
    canCopy = canCopy,
    canDownload = canDownload,
    canEdit = canEdit,
    hidden = name.startsWith("."),
    encrypted = encrypted,
)
