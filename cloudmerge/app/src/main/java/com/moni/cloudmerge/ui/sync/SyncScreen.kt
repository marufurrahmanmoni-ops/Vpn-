package com.moni.cloudmerge.ui.sync

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.db.SyncTaskEntity
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.sync.SyncRepository
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.sync.SyncDirection
import com.moni.cloudmerge.domain.sync.SyncMode
import com.moni.cloudmerge.ui.common.ConfirmDialog
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.UiText
import com.moni.cloudmerge.ui.settings.ChoiceRow
import com.moni.cloudmerge.ui.settings.SwitchRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SyncViewModel @Inject constructor(
    private val repo: SyncRepository,
    private val cloud: CloudFileRepository,
    accounts: AccountRepository,
) : ViewModel() {
    val tasks = repo.tasks.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val runs = repo.runs.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val accounts = accounts.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    /** Creates the task; the Drive folder path is created in the account if it doesn't exist. */
    fun create(draft: SyncTaskEntity, drivePath: String) = viewModelScope.launch {
        runCatching {
            val segments = drivePath.split('/').map { it.trim() }.filter { it.isNotEmpty() }
            val folderId = if (segments.isEmpty()) "root" else cloud.ensurePath(draft.accountId, segments)
            repo.add(draft.copy(remoteFolderId = folderId, remoteLabel = "/" + segments.joinToString("/")))
        }.onSuccess { _messages.send(UiText.Res(R.string.sync_created)) }
            .onFailure { _messages.send(UiText.of(it)) }
    }

    fun toggle(t: SyncTaskEntity) = viewModelScope.launch { repo.update(t.copy(enabled = !t.enabled)) }
    fun delete(t: SyncTaskEntity) = viewModelScope.launch { repo.delete(t) }
    fun runNow(t: SyncTaskEntity) = viewModelScope.launch { repo.runNow(t); _messages.send(UiText.Res(R.string.sync_started)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(onBack: () -> Unit, vm: SyncViewModel = hiltViewModel()) {
    val tasks by vm.tasks.collectAsState()
    val runs by vm.runs.collectAsState()
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SyncTaskEntity?>(null) }
    LaunchedEffect(Unit) { vm.messages.collect { Toast.makeText(context, it.resolve(context), Toast.LENGTH_LONG).show() } }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.sync_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.sync_add)) })
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(stringResource(R.string.sync_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (tasks.isEmpty()) item { Text(stringResource(R.string.sync_empty), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 24.dp)) }
            items(tasks, key = { it.id }) { t ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(t.name, style = MaterialTheme.typography.titleMedium)
                                Text("${t.localLabel} ${arrow(t.direction)} ${t.accountId}:${t.remoteLabel}", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(t.enabled, { vm.toggle(t) })
                        }
                        Text(describe(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        t.lastResult?.let { Text(stringResource(R.string.sync_last, Format.date(t.lastRunAt), it), style = MaterialTheme.typography.bodySmall) }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { vm.runNow(t) }) { Text(stringResource(R.string.sync_run_now)) }
                            TextButton(onClick = { deleting = t }) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
            if (runs.isNotEmpty()) item { SectionHeader(stringResource(R.string.sync_history)) }
            items(runs.take(30), key = { "run" + it.id }) { r ->
                val name = tasks.firstOrNull { it.id == r.taskId }?.name ?: "#${r.taskId}"
                Column {
                    Text("$name · ${Format.date(r.startedAt)}", style = MaterialTheme.typography.bodyMedium)
                    Text(r.error ?: stringResource(R.string.sync_run_result, r.uploads, r.downloads, r.deletions, r.conflicts), style = MaterialTheme.typography.bodySmall,
                        color = if (r.error != null || r.conflicts > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    r.conflictPaths?.let { Text(stringResource(R.string.sync_conflict_paths, it), style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }

    if (adding) AddSyncDialog(vm, onDismiss = { adding = false })
    deleting?.let { t ->
        ConfirmDialog(stringResource(R.string.delete), stringResource(R.string.sync_delete_confirm, t.name), stringResource(R.string.delete), onDismiss = { deleting = null }) {
            vm.delete(t); deleting = null
        }
    }
}

private fun arrow(direction: String) = when (direction) { SyncDirection.UPLOAD.name -> "→"; SyncDirection.DOWNLOAD.name -> "←"; else -> "⇄" }

@Composable
private fun describe(t: SyncTaskEntity): String {
    val dir = stringResource(when (t.direction) { SyncDirection.UPLOAD.name -> R.string.sync_dir_up; SyncDirection.DOWNLOAD.name -> R.string.sync_dir_down; else -> R.string.sync_dir_two })
    val mode = if (t.direction == SyncDirection.TWO_WAY.name) "" else " · " + stringResource(if (t.mode == SyncMode.MIRROR.name) R.string.sync_mode_mirror else R.string.sync_mode_copy)
    val del = if (t.deleteExtras) " · " + stringResource(R.string.sync_deletes_on) else ""
    val every = if (t.intervalMinutes <= 0) stringResource(R.string.sync_manual) else stringResource(R.string.sync_every, Format.duration(t.intervalMinutes * 60L))
    val wifi = if (t.wifiOnly) " · Wi-Fi" else ""
    return "$dir$mode$del · $every$wifi"
}

@Composable
private fun AddSyncDialog(vm: SyncViewModel, onDismiss: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val usable = accounts.filter { it.authState == AuthState.OK }
    var name by remember { mutableStateOf("") }
    var tree by remember { mutableStateOf<Uri?>(null) }
    var account by remember { mutableStateOf(usable.firstOrNull()?.id) }
    var path by remember { mutableStateOf("CloudMerge Sync") }
    var direction by remember { mutableStateOf(SyncDirection.UPLOAD) }
    var mode by remember { mutableStateOf(SyncMode.COPY) }
    var deletes by remember { mutableStateOf(false) }
    var interval by remember { mutableStateOf(360) }
    var wifi by remember { mutableStateOf(true) }
    var charging by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) tree = it }
    val label = tree?.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifEmpty { null } ?: tree?.let { "/" }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { pick.launch(null) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(label?.let { stringResource(R.string.sync_phone_folder_x, it) } ?: stringResource(R.string.sync_pick_phone_folder))
                }
                if (usable.isEmpty()) Text(stringResource(R.string.sync_no_account), color = MaterialTheme.colorScheme.error)
                else ChoiceRow(stringResource(R.string.sync_account), usable.map { it.id to it.displayName + " · " + it.email }, account ?: usable.first().id) { account = it }
                OutlinedTextField(path, { path = it }, label = { Text(stringResource(R.string.sync_drive_folder)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                ChoiceRow(stringResource(R.string.sync_direction), listOf(
                    SyncDirection.UPLOAD to stringResource(R.string.sync_dir_up),
                    SyncDirection.DOWNLOAD to stringResource(R.string.sync_dir_down),
                    SyncDirection.TWO_WAY to stringResource(R.string.sync_dir_two),
                ), direction) { direction = it }
                if (direction != SyncDirection.TWO_WAY) ChoiceRow(stringResource(R.string.sync_mode), listOf(
                    SyncMode.COPY to stringResource(R.string.sync_mode_copy),
                    SyncMode.MIRROR to stringResource(R.string.sync_mode_mirror),
                ), mode) { mode = it }
                if (direction == SyncDirection.TWO_WAY || mode == SyncMode.MIRROR) {
                    SwitchRow(stringResource(R.string.sync_deletes), stringResource(R.string.sync_deletes_desc), deletes) { deletes = it }
                }
                ChoiceRow(stringResource(R.string.sync_schedule), listOf(
                    0 to stringResource(R.string.sync_manual), 15 to "15 min", 60 to "1 h", 360 to "6 h", 720 to "12 h", 1440 to "24 h",
                ), interval) { interval = it }
                SwitchRow(stringResource(R.string.set_wifi_only), null, wifi) { wifi = it }
                SwitchRow(stringResource(R.string.sync_charging), null, charging) { charging = it }
            }
        },
        confirmButton = {
            TextButton(enabled = tree != null && account != null, onClick = {
                val acc = account ?: return@TextButton
                val uri = tree ?: return@TextButton
                vm.create(SyncTaskEntity(
                    name = name.trim().ifEmpty { label ?: "Sync" }, localTreeUri = uri.toString(), localLabel = label ?: "/",
                    accountId = acc, remoteFolderId = "root", remoteLabel = "/", direction = direction.name,
                    mode = if (direction == SyncDirection.TWO_WAY) SyncMode.COPY.name else mode.name,
                    deleteExtras = deletes && (direction == SyncDirection.TWO_WAY || mode == SyncMode.MIRROR),
                    intervalMinutes = interval, wifiOnly = wifi, chargingOnly = charging, createdAt = 0,
                ), path)
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
