package com.moni.cloudmerge.ui.settings

import com.moni.cloudmerge.ui.common.UiText
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.core.os.LocaleListCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.BuildConfig
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.backup.BackupRepository
import com.moni.cloudmerge.data.crypto.FileKeyStore
import com.moni.cloudmerge.data.db.BackupFolderEntity
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.security.SecurityRepository
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.NetworkPolicy
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.settings.ThemeMode
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.allocation.AllocationPolicy
import com.moni.cloudmerge.domain.allocation.TypeRule
import com.moni.cloudmerge.domain.model.FileKind
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.model.MimeKinds
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.ui.common.ConfirmDialog
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.TextInputDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val backup: BackupRepository,
    private val security: SecurityRepository,
    private val keys: FileKeyStore,
    private val transfers: TransferRepository,
    private val cloud: com.moni.cloudmerge.data.repo.CloudFileRepository,
    private val local: com.moni.cloudmerge.data.repo.LocalFileRepository,
    accounts: AccountRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val folders = backup.folders.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val runs = backup.runs.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val accounts = accounts.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    fun update(f: (AppSettings) -> AppSettings) = viewModelScope.launch {
        repo.update(f)
        backup.reschedule()
        // App lock hides the Files-app root; let the Files app re-read it.
        com.moni.cloudmerge.data.serve.CloudDocumentsProvider.notifyRootsChanged(context)
    }

    fun setLanguage(tag: String) {
        update { it.copy(language = tag) }
        AppCompatDelegate.setApplicationLocales(if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag))
    }

    fun addBackupFolder(uri: android.net.Uri) = viewModelScope.launch {
        val name = uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "Folder"
        backup.addFolder(uri.toString(), name, "CloudMerge Backup/$name")
    }

    fun updateFolder(f: BackupFolderEntity) = viewModelScope.launch { backup.updateFolder(f) }
    fun removeFolder(f: BackupFolderEntity) = viewModelScope.launch { backup.removeFolder(f.id) }
    fun backupNow() = viewModelScope.launch { backup.runNow(); _messages.send(UiText.Res(R.string.msg_backup_started)) }

    /** Restore: download a unified backup folder to a picked phone folder. */
    fun restore(unifiedPath: String, target: android.net.Uri) = viewModelScope.launch {
        runCatching {
            local.persistAccess(target)
            val path = unifiedPath.split('/').filter { it.isNotEmpty() }
            val sources = accounts.value.mapNotNull { a -> runCatchingSuspend { cloud.resolvePath(a.id, path) }?.let { FileSource.Drive(a.id, it, null) } }
            if (sources.isEmpty()) error("Backup folder not found")
            val item = FileItem("restore", path.last(), MimeKinds.FOLDER, true, -1, 0, sources.first(), mergedSources = sources)
            transfers.enqueue(listOf(item), Location.Local(target.toString(), local.rootDocumentUri(target.toString())), TransferOperation.COPY)
        }.onSuccess { _messages.send(UiText.Res(R.string.files_queued, it.size)) }.onFailure { _messages.send(UiText.of(it)) }
    }

    private suspend fun <T> runCatchingSuspend(block: suspend () -> T): T? = try { block() } catch (e: Exception) { null }

    fun setPin(pin: String) = runCatching { security.setPin(pin); update { it.copy(appLock = true) } }
        .onFailure { viewModelScope.launch { _messages.send(UiText.of(it)) } }

    fun disableLock() { security.clearPin(); update { it.copy(appLock = false) } }
    fun hasPin() = security.hasPin()

    fun exportKey(passphrase: String, onKey: (String) -> Unit) = viewModelScope.launch {
        runCatching { keys.exportRecoveryKey(passphrase.toCharArray()) }.onSuccess(onKey).onFailure { _messages.send(UiText.of(it)) }
    }

    fun importKey(recovery: String, passphrase: String) = viewModelScope.launch {
        runCatching { keys.importRecoveryKey(recovery, passphrase.toCharArray()) }.onSuccess { _messages.send(UiText.Res(R.string.msg_key_imported)) }.onFailure { _messages.send(UiText.of(it)) }
    }

    fun exportConfig(uri: android.net.Uri) = viewModelScope.launch {
        runCatching {
            val json = repo.export(settings.value.copy(appLock = false))
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) }
        }.onSuccess { _messages.send(UiText.Res(R.string.msg_exported)) }.onFailure { _messages.send(UiText.of(it)) }
    }

    fun importConfig(uri: android.net.Uri) = viewModelScope.launch {
        runCatching {
            val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            require(text.length < 1_000_000)
            val imported = repo.parse(text)
            repo.update { imported.copy(appLock = it.appLock, onboardingDone = true) }
            backup.reschedule()
        }.onSuccess { _messages.send(UiText.Res(R.string.set_config_imported)) }.onFailure { _messages.send(UiText.of(it)) }
    }

    fun logoutAll(onDone: () -> Unit) = viewModelScope.launch { security.secureLogoutAll(); onDone() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onPrivacy: () -> Unit, onOAuthInfo: () -> Unit, onSync: () -> Unit = {}, onServe: () -> Unit = {}, onClouds: () -> Unit = {}, onPhotos: () -> Unit = {}, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsState()
    val folders by vm.folders.collectAsState()
    val runs by vm.runs.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<String?>(null) }
    var shownKey by remember { mutableStateOf<String?>(null) }
    var restorePath by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { vm.messages.collect { Toast.makeText(context, it.resolve(context), Toast.LENGTH_LONG).show() } }

    val addFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addBackupFolder) }
    val restoreTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null && restorePath != null) vm.restore(restorePath!!, uri) }
    val exportCfg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(vm::exportConfig) }
    val importCfg = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importConfig) }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.nav_settings)) }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            // Appearance
            item { SectionHeader(stringResource(R.string.set_appearance)) }
            item {
                ChoiceRow(stringResource(R.string.set_theme), listOf(
                    ThemeMode.SYSTEM to stringResource(R.string.set_theme_system), ThemeMode.LIGHT to stringResource(R.string.set_theme_light),
                    ThemeMode.DARK to stringResource(R.string.set_theme_dark), ThemeMode.AMOLED to stringResource(R.string.set_theme_amoled),
                ), s.theme) { m -> vm.update { it.copy(theme = m) } }
            }
            item { SwitchRow(stringResource(R.string.set_dynamic), null, s.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } } }
            item {
                ChoiceRow(stringResource(R.string.set_language), listOf("" to stringResource(R.string.set_language_system), "en" to "English", "bn" to "বাংলা"), s.language) { vm.setLanguage(it) }
            }

            // Unified storage
            item { SectionHeader(stringResource(R.string.set_storage)) }
            item {
                ChoiceRow(stringResource(R.string.set_policy), AllocationPolicy.entries.map { it to stringResource(policyRes(it)) }, s.allocationPolicy) { p -> vm.update { it.copy(allocationPolicy = p) } }
            }
            item {
                SliderRow(stringResource(R.string.set_reserve, Format.bytes(s.reserveBytes)), s.reserveMb.toFloat(), 0f..10_240f, steps = 39) { v -> vm.update { it.copy(reserveMb = (v / 256).toLong() * 256) } }
            }
            item {
                ListItem(headlineContent = { Text(stringResource(R.string.set_type_rules)) },
                    supportingContent = { Text(if (s.typeRules.isEmpty()) "—" else s.typeRules.joinToString { "${it.kind.name.lowercase()} → ${accounts.firstOrNull { a -> a.id == it.accountId }?.displayName ?: it.accountId}" }) },
                    modifier = Modifier.clickable { dialog = "rules" })
            }
            item { SwitchRow(stringResource(R.string.set_chunking), stringResource(R.string.set_chunking_desc), s.chunkingEnabled) { v -> vm.update { it.copy(chunkingEnabled = v) } } }
            if (s.chunkingEnabled) item {
                SliderRow(stringResource(R.string.set_chunk_size, Format.bytes(s.chunkSizeBytes)), s.chunkSizeMb.toFloat(), 64f..10_240f, steps = 0) { v -> vm.update { it.copy(chunkSizeMb = ((v / 64).toInt() * 64).coerceAtLeast(64)) } }
            }

            // Transfers
            item { SectionHeader(stringResource(R.string.set_transfers)) }
            item { SliderRow(stringResource(R.string.set_concurrency, s.transferConcurrency), s.transferConcurrency.toFloat(), 1f..8f, steps = 6) { v -> vm.update { it.copy(transferConcurrency = v.toInt()) } } }
            item { SwitchRow(stringResource(R.string.set_wifi_only), null, s.network == NetworkPolicy.WIFI_ONLY) { v -> vm.update { it.copy(network = if (v) NetworkPolicy.WIFI_ONLY else NetworkPolicy.ANY) } } }
            item {
                val label = if (s.speedLimitKbps == 0L) stringResource(R.string.set_unlimited) else Format.speed(s.speedLimitBytes)
                SliderRow(stringResource(R.string.set_speed_limit, label), s.speedLimitKbps.toFloat(), 0f..20_480f, steps = 0) { v -> vm.update { it.copy(speedLimitKbps = (v / 128).toLong() * 128) } }
            }
            item { SwitchRow(stringResource(R.string.set_server_copy), stringResource(R.string.set_server_copy_desc), s.serverSideCrossAccountCopy) { v -> vm.update { it.copy(serverSideCrossAccountCopy = v) } } }
            item { SwitchRow(stringResource(R.string.set_move_trash), null, s.moveDeletesToTrash) { v -> vm.update { it.copy(moveDeletesToTrash = v) } } }
            item {
                SwitchRow(stringResource(R.string.set_notify), null, s.notifyTransfers) { v ->
                    if (v && android.os.Build.VERSION.SDK_INT >= 33) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    vm.update { it.copy(notifyTransfers = v) }
                }
            }

            // Backup
            item { SectionHeader(stringResource(R.string.sync_title)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.pb_title)) }, supportingContent = { Text(stringResource(R.string.pb_settings_desc)) }, modifier = Modifier.clickable(onClick = onPhotos)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.sync_title)) }, supportingContent = { Text(stringResource(R.string.sync_desc)) }, modifier = Modifier.clickable(onClick = onSync)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.serve_screen_title)) }, supportingContent = { Text(stringResource(R.string.serve_screen_desc)) }, modifier = Modifier.clickable(onClick = onServe)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.settings_other_clouds)) }, supportingContent = { Text(stringResource(R.string.rc_intro), maxLines = 2) }, modifier = Modifier.clickable(onClick = onClouds)) }
            item { SectionHeader(stringResource(R.string.set_backup)) }
            item { SwitchRow(stringResource(R.string.set_backup_enabled), null, s.backupEnabled) { v -> vm.update { it.copy(backupEnabled = v) } } }
            item { SwitchRow(stringResource(R.string.set_backup_wifi), null, s.backupWifiOnly) { v -> vm.update { it.copy(backupWifiOnly = v) } } }
            item { SwitchRow(stringResource(R.string.set_backup_charging), null, s.backupChargingOnly) { v -> vm.update { it.copy(backupChargingOnly = v) } } }
            item { SliderRow(stringResource(R.string.set_backup_interval, s.backupIntervalHours), s.backupIntervalHours.toFloat(), 1f..48f, steps = 46) { v -> vm.update { it.copy(backupIntervalHours = v.toInt()) } } }
            item { SwitchRow(stringResource(R.string.set_backup_deletes), stringResource(R.string.set_backup_deletes_desc), s.backupPropagateDeletes, enabled = false) {} }
            items(folders, key = { "bf" + it.id }) { f -> BackupFolderRow(f, vm, onRestore = { restorePath = f.destUnifiedPath; restoreTarget.launch(null) }) }
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { addFolder.launch(null) }) { Text(stringResource(R.string.set_backup_add)) }
                    OutlinedButton(onClick = vm::backupNow, enabled = folders.isNotEmpty()) { Text(stringResource(R.string.set_backup_now)) }
                }
            }
            if (runs.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.set_backup_history)) }
                items(runs.take(10), key = { "run" + it.id }) { r ->
                    Text("${Format.date(r.startedAt)} · ${r.queued} new · ${r.skipped} skipped" + (r.error?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
                }
            }

            // Security
            item { SectionHeader(stringResource(R.string.set_security)) }
            item { SwitchRow(stringResource(R.string.set_app_lock), null, s.appLock) { v -> if (v) dialog = "pin" else vm.disableLock() } }
            item { SwitchRow(stringResource(R.string.set_encrypt), stringResource(R.string.set_encrypt_desc), s.encryptUploads) { v -> vm.update { it.copy(encryptUploads = v) } } }
            item { ListItem(headlineContent = { Text(stringResource(R.string.set_export_key)) }, modifier = Modifier.clickable { dialog = "exportKey" }) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.set_import_key)) }, modifier = Modifier.clickable { dialog = "importKey" }) }
            item {
                ListItem(headlineContent = { Text(stringResource(R.string.set_logout_all), color = MaterialTheme.colorScheme.error) }, modifier = Modifier.clickable { dialog = "logout" })
            }

            // Configuration + about
            item { SectionHeader(stringResource(R.string.set_config)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.set_export_config)) }, modifier = Modifier.clickable { exportCfg.launch("cloudmerge-config.json") }) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.set_import_config)) }, modifier = Modifier.clickable { importCfg.launch(arrayOf("application/json", "text/*")) }) }
            item { SectionHeader(stringResource(R.string.set_about)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.set_privacy_policy)) }, modifier = Modifier.clickable(onClick = onPrivacy)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.set_oauth_info)) }, modifier = Modifier.clickable(onClick = onOAuthInfo)) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.app_name)) }, supportingContent = { Text(stringResource(R.string.set_version, BuildConfig.VERSION_NAME) + " · " + stringResource(R.string.set_no_ads)) }) }
            item {
                ListItem(
                    leadingContent = {
                        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.developer_photo), null,
                            modifier = Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    },
                    overlineContent = { Text(stringResource(R.string.set_developer)) },
                    headlineContent = { Text(stringResource(R.string.developer_name)) },
                )
            }
        }
    }

    when (dialog) {
        "pin" -> TextInputDialog(stringResource(R.string.set_set_pin), label = stringResource(R.string.set_pin_hint), password = true, numeric = true,
            onDismiss = { dialog = null }) { vm.setPin(it); dialog = null }
        "exportKey" -> TextInputDialog(stringResource(R.string.set_export_key), label = stringResource(R.string.set_passphrase), password = true,
            onDismiss = { dialog = null }) { pass -> vm.exportKey(pass) { shownKey = it }; dialog = null }
        "importKey" -> ImportKeyDialog(onDismiss = { dialog = null }) { k, p -> vm.importKey(k, p); dialog = null }
        "logout" -> ConfirmDialog(stringResource(R.string.set_logout_all), stringResource(R.string.set_logout_confirm), stringResource(R.string.ok), onDismiss = { dialog = null }) {
            dialog = null
            vm.logoutAll { (context as? android.app.Activity)?.recreate() }
        }
        "rules" -> TypeRulesDialog(s.typeRules, accounts.map { it.id to it.displayName }, onDismiss = { dialog = null }) { rules -> vm.update { it.copy(typeRules = rules) }; dialog = null }
    }
    shownKey?.let { key ->
        AlertDialog(onDismissRequest = { shownKey = null }, title = { Text(stringResource(R.string.set_recovery_key)) },
            text = { Text(key, style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("key", key))
                    shownKey = null
                }) { Text(stringResource(R.string.files_copy)) }
            })
    }
}

@Composable
private fun BackupFolderRow(f: BackupFolderEntity, vm: SettingsViewModel, onRestore: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.label, style = MaterialTheme.typography.titleSmall)
                Text("→ ${f.destUnifiedPath}" + (f.lastResult?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
            }
            Switch(f.enabled, { vm.updateFolder(f.copy(enabled = it)) })
            IconButton(onClick = { vm.removeFolder(f) }) { Icon(Icons.Outlined.Close, stringResource(R.string.remove)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(f.includeImages, { vm.updateFolder(f.copy(includeImages = !f.includeImages)) }, label = { Text(stringResource(R.string.set_backup_photos)) })
            FilterChip(f.includeVideos, { vm.updateFolder(f.copy(includeVideos = !f.includeVideos)) }, label = { Text(stringResource(R.string.set_backup_videos)) })
            FilterChip(f.includeDocuments, { vm.updateFolder(f.copy(includeDocuments = !f.includeDocuments)) }, label = { Text(stringResource(R.string.set_backup_docs)) })
            FilterChip(f.includeOther, { vm.updateFolder(f.copy(includeOther = !f.includeOther)) }, label = { Text(stringResource(R.string.set_backup_other)) })
        }
        TextButton(onClick = onRestore) { Text(stringResource(R.string.set_backup_restore)) }
        HorizontalDivider()
    }
}

@Composable
private fun ImportKeyDialog(onDismiss: () -> Unit, onImport: (String, String) -> Unit) {
    var key by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.set_import_key)) },
        text = {
            Column {
                OutlinedTextField(key, { key = it }, label = { Text(stringResource(R.string.set_recovery_key)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pass, { pass = it }, label = { Text(stringResource(R.string.set_passphrase)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = key.startsWith("CMKEY1:") && pass.isNotEmpty(), onClick = { onImport(key.trim(), pass) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun TypeRulesDialog(rules: List<TypeRule>, accounts: List<Pair<String, String>>, onDismiss: () -> Unit, onSave: (List<TypeRule>) -> Unit) {
    var edited by remember { mutableStateOf(rules) }
    val kinds = listOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.DOCUMENT, FileKind.PDF, FileKind.ARCHIVE, FileKind.OTHER)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.set_type_rules)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                kinds.forEach { kind ->
                    val current = edited.firstOrNull { it.kind == kind }?.accountId
                    Text(kind.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    Row(Modifier.fillMaxWidth().clickable { edited = edited.filter { it.kind != kind } }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(current == null, { edited = edited.filter { it.kind != kind } }); Text(stringResource(R.string.files_auto_account), style = MaterialTheme.typography.bodySmall)
                    }
                    accounts.forEach { (id, name) ->
                        Row(Modifier.fillMaxWidth().clickable { edited = edited.filter { it.kind != kind } + TypeRule(kind, id) }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(current == id, { edited = edited.filter { it.kind != kind } + TypeRule(kind, id) }); Text(name, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(edited) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}

private fun policyRes(p: AllocationPolicy) = when (p) {
    AllocationPolicy.MOST_FREE -> R.string.policy_MOST_FREE
    AllocationPolicy.LEAST_USED -> R.string.policy_LEAST_USED
    AllocationPolicy.ROUND_ROBIN -> R.string.policy_ROUND_ROBIN
    AllocationPolicy.PREFERRED -> R.string.policy_PREFERRED
    AllocationPolicy.MANUAL -> R.string.policy_MANUAL
}

@Composable
fun SwitchRow(title: String, desc: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = desc?.let { { Text(it, style = MaterialTheme.typography.bodySmall) } },
        trailingContent = { Switch(checked, onChange, enabled = enabled) },
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    )
}

@Composable
fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(options.firstOrNull { it.first == selected }?.second ?: "") }, modifier = Modifier.clickable { open = true })
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(title) },
        text = {
            Column {
                options.forEach { (v, label) ->
                    Row(Modifier.fillMaxWidth().clickable { onSelect(v); open = false }, verticalAlignment = Alignment.CenterVertically) { RadioButton(v == selected, { onSelect(v); open = false }); Text(label) }
                }
            }
        }, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.close)) } })
}

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onDone: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Slider(value = v, onValueChange = { v = it }, valueRange = range, steps = steps, onValueChangeFinished = { onDone(v) })
    }
}
