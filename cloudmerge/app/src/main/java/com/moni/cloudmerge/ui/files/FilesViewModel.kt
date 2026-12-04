package com.moni.cloudmerge.ui.files

import com.moni.cloudmerge.R
import com.moni.cloudmerge.ui.common.UiText
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.DrivePermission
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.DriveCollection
import com.moni.cloudmerge.data.repo.FileOpener
import com.moni.cloudmerge.data.repo.LibraryRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.repo.LocalRoot
import com.moni.cloudmerge.data.repo.MANIFEST_SUFFIX
import com.moni.cloudmerge.data.repo.APP_PROP_MANIFEST
import com.moni.cloudmerge.data.db.ChunkDao
import com.moni.cloudmerge.data.db.ChunkManifestEntity
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.chunking.ChunkManifest
import com.moni.cloudmerge.domain.model.DriveAccount
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.model.SortOrder
import com.moni.cloudmerge.domain.model.sortedWith
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.ui.OpenFileBus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where the browser currently is. */
sealed interface Place {
    val title: String
    data object Sources : Place { override val title = "" }
    data class Unified(val path: List<String>) : Place { override val title get() = path.lastOrNull() ?: "" }
    data class Drive(val accountId: String, val folderId: String, override val title: String, val driveId: String? = null) : Place
    data class Collection(val accountId: String, val collection: DriveCollection, override val title: String) : Place
    data class SharedDrives(val accountId: String, override val title: String) : Place
    data class Local(val treeUri: String, val documentUri: String, override val title: String) : Place
    data class Library(val bookmarks: Boolean, override val title: String) : Place
    data class Search(val query: String) : Place { override val title get() = query }
}

data class Clipboard(val items: List<FileItem>, val operation: TransferOperation)

data class FilesState(
    val stack: List<Place> = listOf(Place.Sources),
    val items: List<FileItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val fromCache: Boolean = false,
    val warnings: List<String> = emptyList(),
    val nextPageToken: String? = null,
    val selection: Set<String> = emptySet(),
    val clipboard: Clipboard? = null,
    val sharedDrives: List<Pair<String, String>> = emptyList(),
) {
    val place: Place get() = stack.last()
    val selectionMode get() = selection.isNotEmpty()
    val selectedItems get() = items.filter { it.key in selection }

    /** Destination for paste/upload in the current place, if it can receive files. */
    val destination: Location? get() = when (val p = place) {
        is Place.Unified -> Location.Unified(p.path)
        is Place.Drive -> Location.Drive(p.accountId, p.folderId)
        is Place.Local -> Location.Local(p.treeUri, p.documentUri)
        else -> null
    }
}

sealed interface FilesEvent {
    data class Message(val text: UiText) : FilesEvent
    data class Launch(val intent: Intent) : FilesEvent
    data class Qr(val text: String) : FilesEvent
    data class Permissions(val item: FileItem, val list: List<DrivePermission>) : FilesEvent
    data class Properties(val item: FileItem) : FilesEvent
    data object OpenViewer : FilesEvent
    data class CopyText(val text: String) : FilesEvent
}

@HiltViewModel
class FilesViewModel @Inject constructor(
    private val cloud: CloudFileRepository,
    private val local: LocalFileRepository,
    private val accountsRepo: AccountRepository,
    private val transfers: TransferRepository,
    private val library: LibraryRepository,
    private val settingsRepo: SettingsRepository,
    private val opener: FileOpener,
    private val drive: DriveApi,
    private val chunkDao: ChunkDao,
    private val openBus: OpenFileBus,
) : ViewModel() {

    private val _state = MutableStateFlow(FilesState())
    val state: StateFlow<FilesState> = _state.asStateFlow()
    private val _events = Channel<FilesEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    val accounts: StateFlow<List<DriveAccount>> = accountsRepo.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, com.moni.cloudmerge.data.settings.AppSettings())
    val favoriteKeys = library.favoriteKeys.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    private val _localRoots = MutableStateFlow<List<LocalRoot>>(emptyList())
    val localRoots: StateFlow<List<LocalRoot>> = _localRoots

    private var loadJob: Job? = null

    init { refreshLocalRoots() }

    fun refreshLocalRoots() { _localRoots.value = local.roots() }

    private fun emit(e: FilesEvent) { _events.trySend(e) }
    private fun message(t: Throwable) = emit(FilesEvent.Message(UiText.of(t)))

    // ---- Navigation ------------------------------------------------------------------------------

    fun navigate(place: Place, replace: Boolean = false) {
        _state.update { s -> s.copy(stack = if (replace) s.stack.dropLast(1) + place else s.stack + place, selection = emptySet(), items = emptyList(), error = null) }
        load()
    }

    fun goTo(index: Int) {
        _state.update { s -> s.copy(stack = s.stack.take(index + 1), selection = emptySet(), items = emptyList(), error = null) }
        load()
    }

    /** Returns false when already at the top (let the system handle back). */
    fun back(): Boolean {
        val s = _state.value
        if (s.selectionMode) { clearSelection(); return true }
        if (s.stack.size <= 1) return false
        goTo(s.stack.size - 2)
        return true
    }

    fun refresh() { cloud.invalidatePaths(); load() }

    fun load(more: Boolean = false) {
        loadJob?.cancel()
        val place = _state.value.place
        val token = if (more) _state.value.nextPageToken ?: return else null
        _state.update { it.copy(loading = true, error = null) }
        loadJob = viewModelScope.launch {
            val hidden = settings.value.showHidden
            runCatching {
                when (place) {
                    Place.Sources -> com.moni.cloudmerge.data.repo.FilePage(emptyList(), null)
                    is Place.Unified -> cloud.listUnified(place.path, hidden)
                    is Place.Drive -> if (place.driveId != null) cloud.listSharedDrive(place.accountId, place.driveId, place.folderId, token)
                        else cloud.listFolder(place.accountId, place.folderId, token, hidden)
                    is Place.Collection -> cloud.listCollection(place.accountId, place.collection, token)
                    is Place.SharedDrives -> {
                        val drives = cloud.sharedDrives(place.accountId)
                        com.moni.cloudmerge.data.repo.FilePage(drives.map {
                            FileItem("shared-drive:${it.id}", it.name, com.moni.cloudmerge.domain.model.MimeKinds.FOLDER, true, -1, 0,
                                FileSource.Drive(place.accountId, it.id, null))
                        }, null)
                    }
                    is Place.Local -> com.moni.cloudmerge.data.repo.FilePage(local.list(place.treeUri, place.documentUri, hidden), null)
                    is Place.Library -> com.moni.cloudmerge.data.repo.FilePage(
                        (if (place.bookmarks) library.bookmarkItems else library.favoriteItems).first(), null)
                    is Place.Search -> cloud.search(place.query)
                }
            }.onSuccess { page ->
                val sorted = if (place is Place.Collection && place.collection != DriveCollection.STARRED) page.items else page.items.sortedWith(settings.value.sort)
                _state.update { s ->
                    s.copy(
                        items = if (more) s.items + sorted else sorted,
                        loading = false, fromCache = page.fromCache, warnings = page.errors, nextPageToken = page.nextPageToken,
                    )
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun open(item: FileItem) {
        val s = _state.value
        if (s.selectionMode) { toggle(item); return }
        val src = item.source
        if (item.isFolder) {
            when {
                s.place is Place.Unified -> navigate(Place.Unified((s.place as Place.Unified).path + item.name))
                s.place is Place.SharedDrives && src is FileSource.Drive -> navigate(Place.Drive(src.accountId, src.fileId, item.name, driveId = src.fileId))
                src is FileSource.Drive -> navigate(Place.Drive(src.accountId, src.fileId, item.name, (s.place as? Place.Drive)?.driveId))
                src is FileSource.Local -> navigate(Place.Local(src.treeUri, src.documentUri, item.name))
            }
            return
        }
        viewModelScope.launch { library.touchRecent(item) }
        openBus.open(item)
        emit(FilesEvent.OpenViewer)
    }

    // ---- Selection & clipboard ----------------------------------------------------------------

    fun toggle(item: FileItem) = _state.update { s -> s.copy(selection = if (item.key in s.selection) s.selection - item.key else s.selection + item.key) }
    fun selectAll() = _state.update { s -> s.copy(selection = s.items.map { it.key }.toSet()) }
    fun clearSelection() = _state.update { it.copy(selection = emptySet()) }

    fun copySelection(op: TransferOperation) = _state.update { s -> s.copy(clipboard = Clipboard(s.selectedItems, op), selection = emptySet()) }
    fun clearClipboard() = _state.update { it.copy(clipboard = null) }

    fun paste(scheduleMinutes: Int = 0) {
        val s = _state.value
        val clip = s.clipboard ?: return
        val dest = s.destination ?: return
        viewModelScope.launch {
            runCatching {
                val at = if (scheduleMinutes > 0) System.currentTimeMillis() + scheduleMinutes * 60_000L else 0
                transfers.enqueue(clip.items, dest, clip.operation, scheduledAt = at)
            }.onSuccess { emit(FilesEvent.Message(UiText.Res(R.string.files_queued, it.size))); clearClipboard() }.onFailure(::message)
        }
    }

    // ---- Create / rename / delete ---------------------------------------------------------------

    fun createFolder(name: String) {
        val place = _state.value.place
        viewModelScope.launch {
            runCatching {
                when (place) {
                    is Place.Drive -> cloud.createFolder(place.accountId, place.folderId, name)
                    is Place.Local -> local.createFolder(place.documentUri, name)
                    is Place.Unified -> {
                        // New unified folders are created in the account chosen by the allocation policy.
                        val account = accountsRepo.capacities().filter { it.usable }.maxByOrNull { it.free(settings.value.reserveBytes) }?.accountId
                            ?: error("No connected account")
                        cloud.ensurePath(account, place.path + name)
                    }
                    else -> error("Cannot create a folder here")
                }
            }.onSuccess { refresh() }.onFailure(::message)
        }
    }

    fun rename(item: FileItem, newName: String) {
        viewModelScope.launch {
            runCatching {
                when (val src = item.source) {
                    is FileSource.Drive -> if (item.mergedSources.size > 1) item.mergedSources.forEach { cloud.rename(it, newName) } else cloud.rename(src, newName)
                    is FileSource.Local -> local.rename(src.documentUri, newName)
                    else -> error("Cannot rename")
                }
            }.onSuccess { clearSelection(); refresh() }.onFailure(::message)
        }
    }

    /** Drive: move to trash (recoverable). Local: delete. */
    fun delete(items: List<FileItem>, forever: Boolean = false) {
        viewModelScope.launch {
            var failures = 0
            for (item in items) {
                runCatching {
                    val sources = item.mergedSources.ifEmpty { listOfNotNull(item.source as? FileSource.Drive) }
                    when (val src = item.source) {
                        is FileSource.Drive -> sources.forEach { if (forever) cloud.deleteForever(it) else cloud.trash(it) }
                        is FileSource.Local -> local.delete(src.documentUri)
                        else -> Unit
                    }
                }.onFailure { failures++; message(it) }
            }
            clearSelection(); refresh()
        }
    }

    fun restore(items: List<FileItem>) = viewModelScope.launch {
        items.forEach { item -> (item.source as? FileSource.Drive)?.let { runCatching { cloud.restore(it) }.onFailure(::message) } }
        clearSelection(); refresh()
    }

    fun emptyTrash() {
        val place = _state.value.place as? Place.Collection ?: return
        viewModelScope.launch { runCatching { cloud.emptyTrash(place.accountId) }.onSuccess { refresh() }.onFailure(::message) }
    }

    fun setStar(items: List<FileItem>, star: Boolean) = viewModelScope.launch {
        items.forEach { item -> (item.source as? FileSource.Drive)?.let { runCatching { cloud.setStarred(it, star) }.onFailure(::message) } }
        clearSelection(); refresh()
    }

    fun setFavorite(items: List<FileItem>, on: Boolean) = viewModelScope.launch {
        items.forEach { library.setFavorite(it, on) }
        clearSelection()
    }

    fun bookmark(item: FileItem) = viewModelScope.launch {
        library.setFavorite(item, true, LibraryRepository.BOOKMARK)
        emit(FilesEvent.Message(UiText.Res(R.string.msg_bookmarked)))
    }

    // ---- Transfers -----------------------------------------------------------------------------

    fun uploadUris(uris: List<Uri>, manualAccountId: String?, chunked: Boolean) {
        val dest = _state.value.destination ?: return
        viewModelScope.launch {
            runCatching {
                val items = uris.mapNotNull { uri ->
                    runCatching { local.persistDocument(uri) }
                    local.stat(uri.toString())?.copy(source = FileSource.Local(uri.toString(), uri.toString()))
                }
                transfers.enqueue(items, dest, TransferOperation.COPY, manualAccountId = manualAccountId, forceChunked = chunked)
            }.onSuccess { emit(FilesEvent.Message(UiText.Res(R.string.files_queued, it.size))) }.onFailure(::message)
        }
    }

    fun downloadTo(items: List<FileItem>, treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                local.persistAccess(treeUri)
                transfers.enqueue(items, Location.Local(treeUri.toString(), local.rootDocumentUri(treeUri.toString())), TransferOperation.COPY)
            }.onSuccess { emit(FilesEvent.Message(UiText.Res(R.string.files_queued, it.size))); clearSelection(); refreshLocalRoots() }.onFailure(::message)
        }
    }

    fun transferToAccount(items: List<FileItem>, accountId: String, op: TransferOperation) {
        viewModelScope.launch {
            runCatching { transfers.enqueue(items, Location.Drive(accountId, "root"), op) }
                .onSuccess { emit(FilesEvent.Message(UiText.Res(R.string.files_queued, it.size))); clearSelection() }.onFailure(::message)
        }
    }

    fun addLocalRoot(uri: Uri) {
        runCatching { local.persistAccess(uri) }.onFailure(::message)
        refreshLocalRoots()
        navigate(Place.Local(uri.toString(), local.rootDocumentUri(uri.toString()), local.roots().firstOrNull { it.treeUri == uri.toString() }?.name ?: "Folder"))
    }

    fun removeLocalRoot(treeUri: String) { local.releaseAccess(treeUri); refreshLocalRoots() }

    // ---- ZIP -----------------------------------------------------------------------------------

    fun zip(items: List<FileItem>, name: String) {
        val place = _state.value.place as? Place.Local ?: return
        viewModelScope.launch {
            runCatching { local.zip(place.treeUri, items, place.documentUri, name) }
                .onSuccess { emit(FilesEvent.Message(UiText.Res(R.string.msg_zip_created))); clearSelection(); refresh() }.onFailure(::message)
        }
    }

    fun unzip(item: FileItem) {
        val place = _state.value.place as? Place.Local ?: return
        val src = item.source as? FileSource.Local ?: return
        viewModelScope.launch {
            runCatching { local.unzip(place.treeUri, src.documentUri, place.documentUri) }
                .onSuccess { emit(FilesEvent.Message(UiText.Res(R.string.msg_extracted, it))); refresh() }.onFailure(::message)
        }
    }

    // ---- Sharing -------------------------------------------------------------------------------

    fun shareFiles(items: List<FileItem>) = viewModelScope.launch {
        runCatching { items.filter { !it.isFolder }.map { opener.prepare(it) } }
            .onSuccess { if (it.isNotEmpty()) emit(FilesEvent.Launch(opener.shareIntent(it))) }.onFailure(::message)
    }

    fun openWith(item: FileItem) = viewModelScope.launch {
        runCatching { opener.prepare(item) }.onSuccess { emit(FilesEvent.Launch(Intent.createChooser(opener.viewIntent(it), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) }.onFailure(::message)
    }

    fun shareLink(item: FileItem, qr: Boolean) = viewModelScope.launch {
        val src = item.source as? FileSource.Drive ?: return@launch
        runCatching { cloud.createShareLink(src) }.onSuccess { emit(if (qr) FilesEvent.Qr(it) else FilesEvent.CopyText(it)) }.onFailure(::message)
    }

    fun loadPermissions(item: FileItem) = viewModelScope.launch {
        val src = item.source as? FileSource.Drive ?: return@launch
        runCatching { cloud.permissions(src) }.onSuccess { emit(FilesEvent.Permissions(item, it)) }.onFailure(::message)
    }

    fun addPermission(item: FileItem, email: String, role: String, notify: Boolean) = viewModelScope.launch {
        val src = item.source as? FileSource.Drive ?: return@launch
        runCatching { cloud.share(src, email, role, notify) }.onSuccess { loadPermissions(item) }.onFailure(::message)
    }

    fun removePermission(item: FileItem, id: String) = viewModelScope.launch {
        val src = item.source as? FileSource.Drive ?: return@launch
        runCatching { cloud.removePermission(src, id) }.onSuccess { loadPermissions(item) }.onFailure(::message)
    }

    fun properties(item: FileItem) = viewModelScope.launch {
        val src = item.source as? FileSource.Drive
        val full = if (src != null && !item.key.startsWith("shared-drive:")) runCatching { cloud.details(src) }.getOrDefault(item) else item
        emit(FilesEvent.Properties(full.copy(mergedSources = item.mergedSources)))
    }

    // ---- Chunked file manifests -----------------------------------------------------------------

    /** Re-imports manifests stored in Drive (after reinstall / on a new phone). */
    fun recoverChunkManifests() = viewModelScope.launch {
        var found = 0
        for (a in accounts.value) {
            runCatching {
                val files = drive.listFiles(a.id, "name contains ${DriveApi.q(MANIFEST_SUFFIX)} and trashed = false", pageSize = 200, orderBy = null).files
                for (f in files) {
                    if (f.appProperties?.get(APP_PROP_MANIFEST) == null) continue
                    val text = drive.download(a.id, f.id).use { it.body.string() }
                    val m = ChunkManifest.fromJson(text)
                    if (chunkDao.get(m.id) == null) found++
                    chunkDao.upsert(ChunkManifestEntity(m.id, m.fileName, m.totalSize, m.toJson(), m.isComplete(), "", m.createdAt))
                }
            }.onFailure(::message)
        }
        emit(FilesEvent.Message(UiText.Res(R.string.files_recovered, found)))
    }

    // ---- View options --------------------------------------------------------------------------

    fun setSort(sort: SortOrder) = viewModelScope.launch {
        settingsRepo.update { it.copy(sort = sort) }
        _state.update { s -> s.copy(items = s.items.sortedWith(sort)) }
    }

    fun toggleGrid() = viewModelScope.launch { settingsRepo.update { it.copy(gridView = !it.gridView) } }
    fun toggleHidden() = viewModelScope.launch { settingsRepo.update { it.copy(showHidden = !it.showHidden) }; load() }

    fun search(query: String) {
        if (query.isBlank()) return
        val s = _state.value
        if (s.place is Place.Search) navigate(Place.Search(query), replace = true) else navigate(Place.Search(query))
    }

    fun accountLabel(id: String): String = accounts.value.firstOrNull { it.id == id }?.displayName ?: id
}
