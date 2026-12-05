package com.moni.cloudmerge.ui.clouds

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.rclone.CloudType
import com.moni.cloudmerge.data.rclone.RcloneAbout
import com.moni.cloudmerge.data.rclone.RcloneEntry
import com.moni.cloudmerge.data.rclone.RcloneJob
import com.moni.cloudmerge.data.rclone.RcloneRemote
import com.moni.cloudmerge.data.rclone.RcloneRepository
import com.moni.cloudmerge.data.rclone.RcloneWorker
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.ui.accounts.openInBrowser
import com.moni.cloudmerge.ui.common.ConfirmDialog
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.TextInputDialog
import com.moni.cloudmerge.ui.common.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OtherCloudsViewModel @Inject constructor(
    private val repo: RcloneRepository,
    private val local: LocalFileRepository,
    @ApplicationContext context: android.content.Context,
) : ViewModel() {
    val available = repo.client.available
    val remotes = MutableStateFlow<List<RcloneRemote>>(emptyList())
    val about = MutableStateFlow<Map<String, RcloneAbout>>(emptyMap())
    val busy = MutableStateFlow(false)
    /** (remote, path) being browsed, or null for the list of remotes. */
    val place = MutableStateFlow<Pair<String, String>?>(null)
    val entries = MutableStateFlow<List<RcloneEntry>>(emptyList())
    val jobs = WorkManager.getInstance(context).getWorkInfosByTagLiveData(RcloneWorker.TAG).asFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _events = Channel<Any>(Channel.BUFFERED) // UiText or an auth URL (String)
    val events = _events.receiveAsFlow()

    init { if (available) refresh() }

    private fun launchBusy(block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = true
        runCatching { block() }.onFailure { _events.send(UiText.of(it)) }
        busy.value = false
    }

    fun refresh() = launchBusy {
        remotes.value = repo.client.remotes()
        about.value = remotes.value.associate { r -> r.name to runCatching { repo.client.about(r.name) }.getOrDefault(RcloneAbout(null, null, null)) }
    }

    fun add(name: String, type: CloudType, params: Map<String, String>) = launchBusy {
        repo.client.createRemote(name.trim(), type.type, params.filterValues { it.isNotBlank() }) { url -> _events.trySend(url) }
        _events.send(UiText.Res(R.string.rc_added, name))
        remotes.value = repo.client.remotes()
    }

    fun delete(name: String) = launchBusy { repo.client.deleteRemote(name); refresh() }

    fun open(remote: String, path: String) = launchBusy {
        entries.value = emptyList()
        place.value = remote to path
        entries.value = repo.client.list(remote, path)
    }

    fun up() {
        val (remote, path) = place.value ?: return
        if (path.isEmpty()) { place.value = null; return }
        open(remote, path.substringBeforeLast('/', ""))
    }

    fun mkdir(name: String) = launchBusy {
        val (remote, path) = place.value ?: return@launchBusy
        repo.client.mkdir(remote, "$path/$name".trim('/'))
        entries.value = repo.client.list(remote, path)
    }

    fun deleteFile(e: RcloneEntry) = launchBusy {
        val (remote, path) = place.value ?: return@launchBusy
        repo.client.deleteFile(remote, "$path/${e.name}".trim('/'))
        entries.value = repo.client.list(remote, path)
    }

    fun downloadTo(e: RcloneEntry, tree: android.net.Uri) = viewModelScope.launch {
        val (remote, path) = place.value ?: return@launch
        local.persistAccess(tree)
        repo.enqueue(RcloneJob(RcloneJob.Kind.DOWNLOAD_TO_PHONE, remote, "$path/${e.name}".trim('/'), e.name,
            localTreeUri = tree.toString(), localDocumentUri = local.rootDocumentUri(tree.toString())))
        _events.send(UiText.Res(R.string.files_queued, 1))
    }

    fun toUnified(e: RcloneEntry, unifiedFolder: String) = viewModelScope.launch {
        val (remote, path) = place.value ?: return@launch
        repo.enqueue(RcloneJob(RcloneJob.Kind.TO_UNIFIED, remote, "$path/${e.name}".trim('/'), e.name, unifiedPath = unifiedFolder.trim('/')))
        _events.send(UiText.Res(R.string.files_queued, 1))
    }

    fun upload(doc: android.net.Uri) = viewModelScope.launch {
        val (remote, path) = place.value ?: return@launch
        val name = local.describeShared(doc)?.name ?: doc.lastPathSegment ?: "file"
        repo.enqueue(RcloneJob(RcloneJob.Kind.UPLOAD_FROM_PHONE, remote, "$path/$name".trim('/'), name, localDocumentUri = doc.toString()))
        _events.send(UiText.Res(R.string.files_queued, 1))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtherCloudsScreen(onBack: () -> Unit, vm: OtherCloudsViewModel = hiltViewModel()) {
    val remotes by vm.remotes.collectAsState()
    val about by vm.about.collectAsState()
    val busy by vm.busy.collectAsState()
    val place by vm.place.collectAsState()
    val entries by vm.entries.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<RcloneEntry?>(null) }
    var toUnified by remember { mutableStateOf<RcloneEntry?>(null) }
    var deleting by remember { mutableStateOf<RcloneEntry?>(null) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> val e = target; if (uri != null && e != null) vm.downloadTo(e, uri); target = null }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.upload(uri) }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is String -> openInBrowser(context, e)
                is UiText -> Toast.makeText(context, e.resolve(context), Toast.LENGTH_LONG).show()
            }
        }
    }
    BackHandler(enabled = place != null) { vm.up() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(place?.let { (r, p) -> "$r:/$p" } ?: stringResource(R.string.rc_title)) },
                navigationIcon = { IconButton(onClick = { if (place != null) vm.up() else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = { if (place != null) IconButton(onClick = { newFolder = true }) { Icon(Icons.Outlined.Add, stringResource(R.string.files_new_folder)) } },
            )
        },
        floatingActionButton = {
            if (vm.available) {
                if (place == null) ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.rc_add)) })
                else ExtendedFloatingActionButton(onClick = { pickFile.launch(arrayOf("*/*")) }, icon = { Icon(Icons.Outlined.Upload, null) }, text = { Text(stringResource(R.string.files_upload_here)) })
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                if (!vm.available) item { Text(stringResource(R.string.rc_not_included), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
                val running = jobs.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
                if (running.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.rc_jobs)) }
                    items(running, key = { it.id.toString() }) { j ->
                        val done = j.progress.getLong("bytes", 0); val total = j.progress.getLong("total", 0)
                        ListItem(headlineContent = { Text(j.progress.getString("name") ?: "…") },
                            supportingContent = { Text(if (total > 0) "${Format.bytes(done)} / ${Format.bytes(total)} · ${Format.speed(j.progress.getLong("speed", 0))}" else "…") })
                    }
                }
                jobs.filter { it.state == WorkInfo.State.FAILED }.takeIf { it.isNotEmpty() }?.let { failed ->
                    items(failed.takeLast(3), key = { "f" + it.id }) { j ->
                        Text("✕ ${j.outputData.getString("name") ?: ""}: ${j.outputData.getString("error") ?: ""}", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
                    }
                }
                if (place == null) {
                    item { Text(stringResource(R.string.rc_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    items(remotes, key = { it.name }) { r ->
                        val a = about[r.name]
                        var menu by remember { mutableStateOf(false) }
                        ListItem(
                            headlineContent = { Text(r.name) },
                            supportingContent = { Text(label(r.type) + (a?.used?.let { " · " + stringResource(R.string.home_used_of, Format.bytes(it), a.total?.let(Format::bytes) ?: "∞") } ?: "")) },
                            leadingContent = { Icon(Icons.Outlined.Cloud, null) },
                            trailingContent = {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                                DropdownMenu(menu, { menu = false }) { DropdownMenuItem(text = { Text(stringResource(R.string.remove)) }, onClick = { menu = false; removing = r.name }) }
                            },
                            modifier = Modifier.clickable { vm.open(r.name, "") },
                        )
                    }
                } else {
                    items(entries, key = { it.path }) { e ->
                        var menu by remember { mutableStateOf(false) }
                        ListItem(
                            headlineContent = { Text(e.name) },
                            supportingContent = { Text(if (e.isDir) "" else Format.bytes(e.size.coerceAtLeast(0)) + " · " + Format.date(e.modified)) },
                            leadingContent = { Icon(if (e.isDir) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile, null) },
                            trailingContent = {
                                if (!e.isDir) {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.rc_to_unified)) }, onClick = { menu = false; toUnified = e })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.files_download)) }, onClick = { menu = false; target = e; pickFolder.launch(null) })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = { menu = false; deleting = e })
                                    }
                                }
                            },
                            modifier = Modifier.clickable(enabled = e.isDir) { place?.let { (r, p) -> vm.open(r, "$p/${e.name}".trim('/')) } },
                        )
                    }
                }
            }
        }
    }

    if (adding) AddRemoteDialog(onDismiss = { adding = false }) { name, type, params -> adding = false; vm.add(name, type, params) }
    removing?.let { n ->
        ConfirmDialog(stringResource(R.string.remove), stringResource(R.string.rc_remove_confirm, n), stringResource(R.string.remove), onDismiss = { removing = null }) { vm.delete(n); removing = null }
    }
    deleting?.let { e ->
        ConfirmDialog(stringResource(R.string.delete), stringResource(R.string.rc_delete_confirm, e.name), stringResource(R.string.delete), onDismiss = { deleting = null }) { vm.deleteFile(e); deleting = null }
    }
    if (newFolder) TextInputDialog(stringResource(R.string.files_new_folder), label = stringResource(R.string.name), onDismiss = { newFolder = false }) { vm.mkdir(it); newFolder = false }
    toUnified?.let { e ->
        TextInputDialog(stringResource(R.string.rc_to_unified), initial = "From other clouds", label = stringResource(R.string.rc_unified_folder), onDismiss = { toUnified = null }) {
            vm.toUnified(e, it); toUnified = null
        }
    }
}

private fun label(type: String) = RcloneRepository.TYPES.firstOrNull { it.type == type }?.label ?: type

@Composable
private fun AddRemoteDialog(onDismiss: () -> Unit, onAdd: (String, CloudType, Map<String, String>) -> Unit) {
    var type by remember { mutableStateOf<CloudType?>(null) }
    var name by remember { mutableStateOf("") }
    val values = remember { mutableStateOf(mapOf<String, String>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(type?.label ?: stringResource(R.string.rc_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val t = type
                if (t == null) {
                    RcloneRepository.TYPES.forEach { c ->
                        ListItem(headlineContent = { Text(c.label) }, modifier = Modifier.clickable { type = c; name = c.type; values.value = c.fields.associate { it.key to it.default } })
                    }
                } else {
                    OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    t.fields.forEach { f ->
                        OutlinedTextField(values.value[f.key].orEmpty(), { v -> values.value = values.value + (f.key to v) },
                            label = { Text(stringResource(f.labelRes) + if (f.optional) " " + stringResource(R.string.rc_optional) else "") }, singleLine = true,
                            visualTransformation = if (f.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            modifier = Modifier.fillMaxWidth())
                    }
                    Text(stringResource(if (t.oauth) R.string.rc_oauth_note else R.string.rc_password_note), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            val t = type
            if (t != null) TextButton(
                enabled = com.moni.cloudmerge.data.rclone.RcloneClient.NAME_RE.matches(name.trim()) && t.fields.all { it.optional || values.value[it.key].orEmpty().isNotBlank() },
                onClick = { onAdd(name, t, values.value) },
            ) { Text(stringResource(if (t.oauth) R.string.rc_sign_in else R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
