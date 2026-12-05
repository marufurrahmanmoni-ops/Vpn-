package com.moni.cloudmerge.ui.files

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.drive.DrivePermission
import com.moni.cloudmerge.data.repo.DriveCollection
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.model.DriveAccount
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileKind
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.SortField
import com.moni.cloudmerge.domain.model.SortOrder
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.ui.common.ConfirmDialog
import com.moni.cloudmerge.ui.common.EmptyState
import com.moni.cloudmerge.ui.common.FileGridCell
import com.moni.cloudmerge.ui.common.FileRow
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.StorageBar
import com.moni.cloudmerge.ui.common.TextInputDialog

private sealed interface FilesDialog {
    data object NewFolder : FilesDialog
    data class Rename(val item: FileItem) : FilesDialog
    data class Delete(val items: List<FileItem>, val forever: Boolean) : FilesDialog
    data class Zip(val items: List<FileItem>) : FilesDialog
    data class PickAccount(val items: List<FileItem>, val op: TransferOperation) : FilesDialog
    data class UploadOptions(val uris: List<android.net.Uri>) : FilesDialog
    data class Properties(val item: FileItem) : FilesDialog
    data class Permissions(val item: FileItem, val list: List<DrivePermission>) : FilesDialog
    data class Qr(val text: String) : FilesDialog
    data object Sort : FilesDialog
    data object PasteOptions : FilesDialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(onOpenViewer: () -> Unit, initialPlace: Place? = null, vm: FilesViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val settings by vm.settings.collectAsState()
    val favorites by vm.favoriteKeys.collectAsState()
    val localRoots by vm.localRoots.collectAsState()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<FilesDialog?>(null) }
    var pendingDownload by remember { mutableStateOf<List<FileItem>>(emptyList()) }

    LaunchedEffect(initialPlace) { if (initialPlace != null && state.stack.size == 1) vm.navigate(initialPlace) }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is FilesEvent.Message -> Toast.makeText(context, e.text.resolve(context), Toast.LENGTH_SHORT).show()
                is FilesEvent.Launch -> runCatching { context.startActivity(e.intent) }.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                is FilesEvent.Qr -> dialog = FilesDialog.Qr(e.text)
                is FilesEvent.CopyText -> {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", e.text))
                    Toast.makeText(context, R.string.files_link_copied, Toast.LENGTH_SHORT).show()
                }
                is FilesEvent.Permissions -> dialog = FilesDialog.Permissions(e.item, e.list)
                is FilesEvent.Properties -> dialog = FilesDialog.Properties(e.item)
                FilesEvent.OpenViewer -> onOpenViewer()
            }
        }
    }

    val pickUploads = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) dialog = FilesDialog.UploadOptions(uris)
    }
    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.addLocalRoot(it) } }
    val pickDownloadTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && pendingDownload.isNotEmpty()) vm.downloadTo(pendingDownload, uri)
        pendingDownload = emptyList()
    }

    BackHandler(enabled = state.stack.size > 1 || state.selectionMode) { vm.back() }

    val actions = ItemActions(
        open = vm::open,
        rename = { dialog = FilesDialog.Rename(it) },
        delete = { dialog = FilesDialog.Delete(listOf(it), forever = state.place.let { p -> p is Place.Collection && p.collection == DriveCollection.TRASH }) },
        restore = { vm.restore(listOf(it)) },
        download = { pendingDownload = listOf(it); pickDownloadTree.launch(null) },
        copyTo = { dialog = FilesDialog.PickAccount(listOf(it), TransferOperation.COPY) },
        moveTo = { dialog = FilesDialog.PickAccount(listOf(it), TransferOperation.MOVE) },
        share = { vm.shareFiles(listOf(it)) },
        shareLink = { vm.shareLink(it, qr = false) },
        qr = { vm.shareLink(it, qr = true) },
        permissions = vm::loadPermissions,
        openWith = vm::openWith,
        properties = vm::properties,
        favorite = { vm.setFavorite(listOf(it), it.key !in favorites) },
        bookmark = vm::bookmark,
        star = { vm.setStar(listOf(it), !it.starred) },
        unzip = vm::unzip,
    )

    Scaffold(
        topBar = {
            if (state.selectionMode) SelectionBar(state, vm, onDelete = { dialog = FilesDialog.Delete(state.selectedItems, false) },
                onDownload = { pendingDownload = state.selectedItems; pickDownloadTree.launch(null) },
                onTransfer = { op -> dialog = FilesDialog.PickAccount(state.selectedItems, op) },
                onZip = { dialog = FilesDialog.Zip(state.selectedItems) },
                onRename = { dialog = FilesDialog.Rename(it) })
            else if (state.place is Place.Sources) SourcesSearchBar(onSearch = vm::search)
            else BrowseBar(state, settings.gridView, vm, onSort = { dialog = FilesDialog.Sort }, onNewFolder = { dialog = FilesDialog.NewFolder })
        },
        floatingActionButton = {
            if (state.clipboard != null && state.destination != null) {
                ExtendedFloatingActionButton(onClick = { dialog = FilesDialog.PasteOptions }, icon = { Icon(Icons.Outlined.ContentPaste, null) },
                    text = { Text(stringResource(R.string.files_paste_n, state.clipboard!!.items.size)) })
            } else if (state.destination != null && !state.selectionMode && state.place !is Place.Local) {
                ExtendedFloatingActionButton(onClick = { pickUploads.launch(arrayOf("*/*")) }, icon = { Icon(Icons.Outlined.Upload, null) },
                    text = { Text(stringResource(R.string.home_upload)) })
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val place = state.place) {
                Place.Sources -> SourcesList(accounts, localRoots, vm, onAddLocal = { pickTree.launch(null) })
                else -> Column(Modifier.fillMaxSize()) {
                    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (state.fromCache) Banner(stringResource(R.string.offline_cached))
                    state.warnings.take(2).forEach { Banner(it) }
                    state.clipboard?.let { clip ->
                        Banner("${clip.items.size} × ${if (clip.operation == TransferOperation.MOVE) stringResource(R.string.files_cut) else stringResource(R.string.files_copy)}",
                            action = { TextButton(onClick = vm::clearClipboard) { Text(stringResource(R.string.cancel)) } })
                    }
                    if (place is Place.Collection && place.collection == DriveCollection.TRASH && state.items.isNotEmpty())
                        TextButton(onClick = vm::emptyTrash, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.files_empty_trash)) }
                    when {
                        state.error != null && state.items.isEmpty() -> EmptyState(Icons.Outlined.SearchOff, stringResource(R.string.error_generic, state.error!!),
                            action = { TextButton(onClick = { vm.load() }) { Text(stringResource(R.string.retry)) } })
                        !state.loading && state.items.isEmpty() -> EmptyState(Icons.Outlined.Folder, stringResource(R.string.empty_folder))
                        settings.gridView -> LazyVerticalGrid(GridCells.Adaptive(132.dp), contentPadding = PaddingValues(8.dp, 8.dp, 8.dp, 96.dp)) {
                            items(state.items, key = { it.key }) { item ->
                                FileGridCell(item, item.key in state.selection, onClick = { vm.open(item) }, onLongClick = { vm.toggle(item) })
                            }
                            if (state.nextPageToken != null) item { LaunchedEffect(state.items.size) { vm.load(more = true) } }
                        }
                        else -> LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                            itemsIndexed(state.items, key = { _, it -> it.key }) { index, item ->
                                val accountLabel = (item.source as? FileSource.Drive)?.takeIf { state.place is Place.Unified || state.place is Place.Search || state.place is Place.Library }
                                    ?.let { vm.accountLabel(it.accountId) }
                                FileRow(item, item.key in state.selection, state.selectionMode, accountLabel, onClick = { vm.open(item) }, onLongClick = { vm.toggle(item) }) {
                                    ItemMenu(item, state.place, item.key in favorites, actions)
                                }
                                if (index == state.items.lastIndex && state.nextPageToken != null) LaunchedEffect(state.items.size) { vm.load(more = true) }
                            }
                        }
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        FilesDialog.NewFolder -> TextInputDialog(stringResource(R.string.files_new_folder), label = stringResource(R.string.name), confirm = stringResource(R.string.create),
            onDismiss = { dialog = null }) { vm.createFolder(it.trim()); dialog = null }
        is FilesDialog.Rename -> TextInputDialog(stringResource(R.string.rename), initial = d.item.name, label = stringResource(R.string.name),
            onDismiss = { dialog = null }) { vm.rename(d.item, it.trim()); dialog = null }
        is FilesDialog.Delete -> ConfirmDialog(
            stringResource(if (d.forever) R.string.files_delete_forever else R.string.delete),
            stringResource(if (d.forever) R.string.files_delete_forever_confirm else R.string.files_delete_confirm, d.items.size),
            stringResource(R.string.delete), onDismiss = { dialog = null }) { vm.delete(d.items, d.forever); dialog = null }
        is FilesDialog.Zip -> TextInputDialog(stringResource(R.string.files_zip), initial = "archive.zip", label = stringResource(R.string.files_zip_name),
            onDismiss = { dialog = null }) { vm.zip(d.items, it.trim()); dialog = null }
        is FilesDialog.PickAccount -> AccountPickerDialog(accounts, title = stringResource(if (d.op == TransferOperation.MOVE) R.string.files_move_to else R.string.files_transfer_to),
            allowAuto = false, onDismiss = { dialog = null }) { id, _ -> if (id != null) vm.transferToAccount(d.items, id, d.op); dialog = null }
        is FilesDialog.UploadOptions -> AccountPickerDialog(accounts, title = stringResource(R.string.files_pick_account),
            allowAuto = state.place is Place.Unified, showChunk = state.place is Place.Unified && settings.chunkingEnabled,
            onDismiss = { dialog = null }) { id, chunked -> vm.uploadUris(d.uris, if (state.place is Place.Drive) null else id, chunked); dialog = null }
        is FilesDialog.Properties -> PropertiesDialog(d.item, vm::accountLabel) { dialog = null }
        is FilesDialog.Permissions -> PermissionsDialog(d.item, d.list, onAdd = { e, r, n -> vm.addPermission(d.item, e, r, n) },
            onRemove = { vm.removePermission(d.item, it) }, onDismiss = { dialog = null })
        is FilesDialog.Qr -> QrDialog(d.text) { dialog = null }
        FilesDialog.Sort -> SortDialog(settings.sort, onDismiss = { dialog = null }) { vm.setSort(it); dialog = null }
        FilesDialog.PasteOptions -> PasteDialog(onDismiss = { dialog = null }) { minutes -> vm.paste(minutes); dialog = null }
    }
}

// ---- Top bars ------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesSearchBar(onSearch: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    SearchBar(
        inputField = {
            SearchBarDefaults.InputField(query = query, onQueryChange = { query = it }, onSearch = { onSearch(it) }, expanded = false, onExpandedChange = {},
                placeholder = { Text(stringResource(R.string.files_search_hint)) }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
        },
        expanded = false, onExpandedChange = {}, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowseBar(state: FilesState, grid: Boolean, vm: FilesViewModel, onSort: () -> Unit, onNewFolder: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column {
        TopAppBar(
            title = { Text(placeTitle(state.place, vm), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            actions = {
                IconButton(onClick = onSort) { Icon(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.files_sort)) }
                IconButton(onClick = vm::toggleGrid) { Icon(if (grid) Icons.Outlined.ViewList else Icons.Outlined.GridView, stringResource(if (grid) R.string.files_list else R.string.files_grid)) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    if (state.destination != null) DropdownMenuItem(text = { Text(stringResource(R.string.files_new_folder)) }, onClick = { menu = false; onNewFolder() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_select_all)) }, onClick = { menu = false; vm.selectAll() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_show_hidden)) }, onClick = { menu = false; vm.toggleHidden() },
                        trailingIcon = { Checkbox(vm.settings.collectAsState().value.showHidden, null) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.refresh)) }, onClick = { menu = false; vm.refresh() })
                    if (state.place is Place.Unified) DropdownMenuItem(text = { Text(stringResource(R.string.files_recover_chunked)) }, onClick = { menu = false; vm.recoverChunkManifests() })
                }
            },
        )
        val crumbs = state.stack.drop(1)
        if (crumbs.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
            itemsIndexed(crumbs) { i, p ->
                AssistChip(onClick = { vm.goTo(i + 1) }, label = { Text(placeTitle(p, vm), maxLines = 1) }, modifier = Modifier.padding(end = 4.dp))
                if (i < crumbs.lastIndex) Icon(Icons.Outlined.ChevronRight, null, Modifier.padding(top = 14.dp).size(16.dp))
            }
        }
    }
}

@Composable
private fun placeTitle(p: Place, vm: FilesViewModel): String = when (p) {
    Place.Sources -> stringResource(R.string.nav_files)
    is Place.Unified -> p.path.lastOrNull() ?: stringResource(R.string.files_unified)
    is Place.Drive -> if (p.folderId == "root") vm.accountLabel(p.accountId) else p.title
    is Place.Collection -> "${p.title} · ${vm.accountLabel(p.accountId)}"
    is Place.SharedDrives -> stringResource(R.string.files_shared_drives)
    is Place.Local -> p.title
    is Place.Library -> p.title
    is Place.Search -> "“${p.query}”"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    state: FilesState, vm: FilesViewModel, onDelete: () -> Unit, onDownload: () -> Unit,
    onTransfer: (TransferOperation) -> Unit, onZip: () -> Unit, onRename: (FileItem) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val sel = state.selectedItems
    val isLocal = state.place is Place.Local
    TopAppBar(
        title = { Text(stringResource(R.string.files_selected, state.selection.size)) },
        navigationIcon = { IconButton(onClick = vm::clearSelection) { Icon(Icons.Outlined.Close, stringResource(R.string.close)) } },
        actions = {
            IconButton(onClick = vm::selectAll) { Icon(Icons.Outlined.SelectAll, stringResource(R.string.files_select_all)) }
            IconButton(onClick = { vm.copySelection(TransferOperation.COPY) }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.files_copy)) }
            IconButton(onClick = { vm.copySelection(TransferOperation.MOVE) }) { Icon(Icons.Outlined.ContentCut, stringResource(R.string.files_cut)) }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete)) }
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                if (sel.size == 1) DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = { menu = false; onRename(sel.first()) })
                if (!isLocal) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_download)) }, onClick = { menu = false; onDownload() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_transfer_to)) }, onClick = { menu = false; onTransfer(TransferOperation.COPY) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_move_to)) }, onClick = { menu = false; onTransfer(TransferOperation.MOVE) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_star)) }, onClick = { menu = false; vm.setStar(sel, true) })
                } else {
                    DropdownMenuItem(text = { Text(stringResource(R.string.files_zip)) }, onClick = { menu = false; onZip() })
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.files_share)) }, onClick = { menu = false; vm.shareFiles(sel) })
                DropdownMenuItem(text = { Text(stringResource(R.string.files_favorite)) }, onClick = { menu = false; vm.setFavorite(sel, true) })
            }
        },
    )
}

// ---- Sources (start page) ----------------------------------------------------------------------

@Composable
private fun SourcesList(accounts: List<DriveAccount>, roots: List<com.moni.cloudmerge.data.repo.LocalRoot>, vm: FilesViewModel, onAddLocal: () -> Unit) {
    var expanded by remember { mutableStateOf<String?>(null) }
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            SourceCard(Icons.Outlined.Merge, stringResource(R.string.files_unified), stringResource(R.string.home_accounts_connected, accounts.count { it.authState == AuthState.OK && !it.excludedFromUnified })) {
                vm.navigate(Place.Unified(emptyList()))
            }
        }
        item { SectionHeader(stringResource(R.string.nav_accounts)) }
        items(accounts, key = { it.id }) { a ->
            Column {
                ListItem(
                    headlineContent = { Text(a.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(if (a.quota.limit == null) Format.bytes(a.quota.usage) else stringResource(R.string.home_used_of, Format.bytes(a.quota.usage), Format.bytes(a.quota.limit)),
                                style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(4.dp))
                            StorageBar(a.quota.fraction, height = 6)
                        }
                    },
                    leadingContent = { Icon(Icons.Outlined.Storage, null) },
                    trailingContent = { IconButton(onClick = { expanded = if (expanded == a.id) null else a.id }) { Icon(Icons.Outlined.MoreVert, null) } },
                    modifier = Modifier.clickable { vm.navigate(Place.Drive(a.id, "root", a.displayName)) },
                )
                if (expanded == a.id) Column(Modifier.padding(start = 56.dp)) {
                    SubSource(Icons.Outlined.Star, stringResource(R.string.files_starred)) { vm.navigate(Place.Collection(a.id, DriveCollection.STARRED, "Starred")) }
                    SubSource(Icons.Outlined.People, stringResource(R.string.files_shared_with_me)) { vm.navigate(Place.Collection(a.id, DriveCollection.SHARED_WITH_ME, "Shared with me")) }
                    SubSource(Icons.Outlined.History, stringResource(R.string.files_recent)) { vm.navigate(Place.Collection(a.id, DriveCollection.RECENT, "Recent")) }
                    // Google lists shared drives only with full Drive access.
                    if (a.access == com.moni.cloudmerge.domain.model.DriveAccess.FULL) SubSource(Icons.Outlined.FolderShared, stringResource(R.string.files_shared_drives)) { vm.navigate(Place.SharedDrives(a.id, "Shared drives")) }
                    SubSource(Icons.Outlined.Delete, stringResource(R.string.files_trash)) { vm.navigate(Place.Collection(a.id, DriveCollection.TRASH, "Trash")) }
                }
            }
        }
        item { SectionHeader(stringResource(R.string.files_local)) }
        if (roots.isEmpty()) item { Text(stringResource(R.string.files_no_local_roots), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium) }
        items(roots, key = { it.treeUri }) { r ->
            ListItem(headlineContent = { Text(r.name) }, leadingContent = { Icon(Icons.Outlined.PhoneAndroid, null) },
                trailingContent = { IconButton(onClick = { vm.removeLocalRoot(r.treeUri) }) { Icon(Icons.Outlined.Close, stringResource(R.string.remove)) } },
                modifier = Modifier.clickable { vm.navigate(Place.Local(r.treeUri, vmRoot(vm, r.treeUri), r.name)) })
        }
        item { TextButton(onClick = onAddLocal, modifier = Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.files_add_local_folder)) } }
        item { SectionHeader(stringResource(R.string.files_favorites)) }
        item {
            val favTitle = stringResource(R.string.files_favorites)
            val bmTitle = stringResource(R.string.files_bookmarks)
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { vm.navigate(Place.Library(false, favTitle)) }, label = { Text(favTitle) }, leadingIcon = { Icon(Icons.Outlined.Favorite, null) })
                AssistChip(onClick = { vm.navigate(Place.Library(true, bmTitle)) }, label = { Text(bmTitle) }, leadingIcon = { Icon(Icons.Outlined.Bookmark, null) })
            }
        }
    }
}

private fun vmRoot(vm: FilesViewModel, tree: String): String = android.provider.DocumentsContract.buildDocumentUriUsingTree(
    android.net.Uri.parse(tree), android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(tree))).toString()

@Composable
private fun SourceCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().padding(16.dp).clickable(onClick = onClick)) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

@Composable
private fun SubSource(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)); Text(text)
    }
}

@Composable
private fun Banner(text: String, action: (@Composable () -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            action?.invoke()
        }
    }
}

// ---- Per-item menu -------------------------------------------------------------------------------

private class ItemActions(
    val open: (FileItem) -> Unit, val rename: (FileItem) -> Unit, val delete: (FileItem) -> Unit, val restore: (FileItem) -> Unit,
    val download: (FileItem) -> Unit, val copyTo: (FileItem) -> Unit, val moveTo: (FileItem) -> Unit, val share: (FileItem) -> Unit,
    val shareLink: (FileItem) -> Unit, val qr: (FileItem) -> Unit, val permissions: (FileItem) -> Unit, val openWith: (FileItem) -> Unit,
    val properties: (FileItem) -> Unit, val favorite: (FileItem) -> Unit, val bookmark: (FileItem) -> Unit, val star: (FileItem) -> Unit,
    val unzip: (FileItem) -> Unit,
)

@Composable
private fun ItemMenu(item: FileItem, place: Place, favorite: Boolean, a: ItemActions) {
    var open by remember { mutableStateOf(false) }
    val drive = item.source is FileSource.Drive
    val trash = place is Place.Collection && place.collection == DriveCollection.TRASH
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            @Composable fun entry(res: Int, f: (FileItem) -> Unit) = DropdownMenuItem(text = { Text(stringResource(res)) }, onClick = { open = false; f(item) })
            if (trash) {
                entry(R.string.files_restore, a.restore)
                entry(R.string.files_delete_forever, a.delete)
                return@DropdownMenu
            }
            if (!item.isFolder) entry(R.string.files_open_with, a.openWith)
            if (item.canEdit) entry(R.string.rename, a.rename)
            if (drive) {
                entry(R.string.files_download, a.download)
                entry(R.string.files_transfer_to, a.copyTo)
                entry(R.string.files_move_to, a.moveTo)
                if (!item.isFolder) entry(R.string.files_share, a.share)
                entry(R.string.files_share_link, a.shareLink)
                entry(R.string.files_qr, a.qr)
                entry(R.string.files_permissions, a.permissions)
                entry(if (item.starred) R.string.files_unstar else R.string.files_star, a.star)
            } else {
                if (!item.isFolder) entry(R.string.files_share, a.share)
                if (item.kind == FileKind.ARCHIVE && item.name.endsWith(".zip", true)) entry(R.string.files_unzip, a.unzip)
            }
            entry(if (favorite) R.string.files_unfavorite else R.string.files_favorite, a.favorite)
            if (item.isFolder) entry(R.string.files_bookmark, a.bookmark)
            entry(R.string.files_properties, a.properties)
            entry(R.string.files_move_to_trash.takeIf { drive } ?: R.string.delete, a.delete)
        }
    }
}

// ---- Dialogs -------------------------------------------------------------------------------------

@Composable
fun AccountPickerDialog(
    accounts: List<DriveAccount>, title: String, allowAuto: Boolean, showChunk: Boolean = false,
    onDismiss: () -> Unit, onPick: (String?, Boolean) -> Unit,
) {
    var selected by remember { mutableStateOf<String?>(if (allowAuto) null else accounts.firstOrNull { it.authState == AuthState.OK }?.id) }
    var chunked by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (allowAuto) Row(Modifier.fillMaxWidth().clickable { selected = null }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected == null, { selected = null }); Text(stringResource(R.string.files_auto_account))
                }
                accounts.filter { it.authState == AuthState.OK }.forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { selected = a.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == a.id, { selected = a.id })
                        Column {
                            Text(a.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (a.quota.limit == null) stringResource(R.string.acc_unlimited) else stringResource(R.string.acc_free, Format.bytes(a.quota.free)), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (showChunk) Row(Modifier.fillMaxWidth().clickable { chunked = !chunked }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(chunked, { chunked = it }); Text(stringResource(R.string.files_chunk_upload), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(selected, chunked) }, enabled = allowAuto || selected != null) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PropertiesDialog(item: FileItem, label: (String) -> String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                @Composable fun row(k: String, v: String) = Row { Text("$k: ", style = MaterialTheme.typography.labelLarge); Text(v, style = MaterialTheme.typography.bodyMedium) }
                row(stringResource(R.string.files_type), item.mimeType)
                if (item.size >= 0) row(stringResource(R.string.files_size), "${Format.bytes(item.size)} (${item.size} B)")
                row(stringResource(R.string.files_modified), Format.date(item.modifiedTime))
                when (val s = item.source) {
                    is FileSource.Drive -> row(stringResource(R.string.files_account), (item.mergedSources.ifEmpty { listOf(s) }).joinToString { label(it.accountId) })
                    is FileSource.Local -> row(stringResource(R.string.files_location), s.documentUri.substringAfterLast("%3A").replace("%2F", "/"))
                    else -> Unit
                }
                item.md5?.let { row(stringResource(R.string.files_md5), it) }
                if (item.shared) Text(stringResource(R.string.files_shared_badge))
                if (item.chunkManifestId != null) Text(stringResource(R.string.files_chunked_badge), color = MaterialTheme.colorScheme.tertiary)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun PermissionsDialog(item: FileItem, list: List<DrivePermission>, onAdd: (String, String, Boolean) -> Unit, onRemove: (String) -> Unit, onDismiss: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("reader") }
    var notify by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.files_permissions)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                list.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (p.type == "anyone") stringResource(R.string.files_anyone_link) else p.emailAddress ?: p.displayName ?: p.type, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(p.role, style = MaterialTheme.typography.bodySmall)
                        }
                        if (p.role != "owner" && p.id != null) IconButton(onClick = { onRemove(p.id) }) { Icon(Icons.Outlined.Close, stringResource(R.string.remove)) }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedTextField(email, { email = it }, label = { Text(stringResource(R.string.files_add_person)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row {
                    listOf("reader" to R.string.files_role_reader, "commenter" to R.string.files_role_commenter, "writer" to R.string.files_role_writer).forEach { (r, res) ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { role = r }) { RadioButton(role == r, { role = r }); Text(stringResource(res), style = MaterialTheme.typography.bodySmall) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(notify, { notify = it }); Text(stringResource(R.string.files_notify)) }
            }
        },
        confirmButton = { TextButton(enabled = email.contains('@'), onClick = { onAdd(email, role, notify); email = "" }) { Text(stringResource(R.string.files_share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun QrDialog(text: String, onDismiss: () -> Unit) {
    val bitmap = remember(text) {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 512, 512)
        Bitmap.createBitmap(512, 512, Bitmap.Config.RGB_565).apply {
            for (x in 0 until 512) for (y in 0 until 512) setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.files_qr)) },
        text = { Column(horizontalAlignment = Alignment.CenterHorizontally) { Image(bitmap.asImageBitmap(), null, Modifier.size(260.dp)); Text(text, style = MaterialTheme.typography.bodySmall) } },
        confirmButton = {
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", text))
                Toast.makeText(context, R.string.files_link_copied, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.files_share_link)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun SortDialog(current: SortOrder, onDismiss: () -> Unit, onApply: (SortOrder) -> Unit) {
    var field by remember { mutableStateOf(current.field) }
    var asc by remember { mutableStateOf(current.ascending) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.files_sort)) },
        text = {
            Column {
                listOf(SortField.NAME to R.string.files_sort_name, SortField.SIZE to R.string.files_sort_size, SortField.DATE to R.string.files_sort_date, SortField.TYPE to R.string.files_sort_type)
                    .forEach { (f, res) -> Row(Modifier.fillMaxWidth().clickable { field = f }, verticalAlignment = Alignment.CenterVertically) { RadioButton(field == f, { field = f }); Text(stringResource(res)) } }
                Row(Modifier.clickable { asc = !asc }, verticalAlignment = Alignment.CenterVertically) { Checkbox(asc, { asc = it }); Text(stringResource(R.string.files_ascending)) }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(current.copy(field = field, ascending = asc)) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit, onPaste: (Int) -> Unit) {
    var later by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf("30") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.files_paste)) },
        text = {
            Column {
                Row(Modifier.clickable { later = !later }, verticalAlignment = Alignment.CenterVertically) { Checkbox(later, { later = it }); Text(stringResource(R.string.files_schedule)) }
                if (later) OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.files_schedule_in, minutes.toIntOrNull() ?: 0)) }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onPaste(if (later) minutes.toIntOrNull() ?: 0 else 0) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
