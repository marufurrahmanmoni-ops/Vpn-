package com.moni.cloudmerge.ui.photos

import android.Manifest
import android.app.Activity
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.R
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.auth.OwnClientAuth
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.media.PhotoBackupRepository
import com.moni.cloudmerge.data.media.PhotosLibraryApi
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.domain.media.BackupTarget
import com.moni.cloudmerge.domain.model.DriveAccount
import com.moni.cloudmerge.ui.accounts.BrowserWaitDialog
import com.moni.cloudmerge.ui.accounts.openInBrowser
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.TextInputDialog
import com.moni.cloudmerge.ui.common.UiText
import com.moni.cloudmerge.ui.settings.SwitchRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface PhotoEvent {
    data class Message(val text: UiText) : PhotoEvent
    data class Consent(val request: IntentSenderRequest) : PhotoEvent
    data class Browser(val url: String) : PhotoEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PhotoBackupViewModel @Inject constructor(
    private val repo: PhotoBackupRepository,
    private val settingsRepo: SettingsRepository,
    private val auth: GoogleAuthManager,
    private val own: OwnClientAuth,
    private val drive: DriveApi,
    accounts: AccountRepository,
) : ViewModel() {
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val accounts = accounts.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val report = repo.lastReport
    val albums = MutableStateFlow<List<Pair<String, Int>>>(emptyList())
    val canRead = MutableStateFlow(repo.source.canRead())
    val partial = MutableStateFlow(repo.source.partialAccess())
    val browserUrl = MutableStateFlow<String?>(null)
    private var pendingAccount: String? = null
    private var browserJob: Job? = null
    private val _events = Channel<PhotoEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private fun counts(target: String) = repo.counts(target).map { l -> l.associate { it.state to it.n } }
    val driveCounts = counts(BackupTarget.Drive.key).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val photosCounts = settings.flatMapLatest { s -> s.photoBackupPhotosAccount?.let { counts(BackupTarget.Photos(it).key) } ?: flowOf(emptyMap()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init { refreshAccess() }

    fun refreshAccess() = viewModelScope.launch {
        canRead.value = repo.source.canRead(); partial.value = repo.source.partialAccess()
        albums.value = withContext(Dispatchers.IO) { runCatching { repo.source.albums(settings.value.photoBackupVideos) }.getOrDefault(emptyList()) }
        repo.schedule()
    }

    private fun update(f: (AppSettings) -> AppSettings) = viewModelScope.launch { settingsRepo.update(f); repo.schedule() }

    fun setEnabled(v: Boolean, includeExisting: Boolean = true) =
        update { it.copy(photoBackupEnabled = v, photoBackupSince = if (v && !it.photoBackupEnabled && !includeExisting) System.currentTimeMillis() else it.photoBackupSince) }
    fun setDrive(v: Boolean) = update { it.copy(photoBackupDrive = v) }
    fun setVideos(v: Boolean) = update { it.copy(photoBackupVideos = v) }
    fun setWifi(v: Boolean) = update { it.copy(photoBackupWifiOnly = v) }
    fun setCharging(v: Boolean) = update { it.copy(photoBackupChargingOnly = v) }
    fun setFolder(v: String) = update { it.copy(photoBackupDriveFolder = v.trim('/', ' ').ifEmpty { "Photos" }) }
    fun toggleAlbum(name: String) = update { s -> s.copy(photoBackupBuckets = if (name in s.photoBackupBuckets) s.photoBackupBuckets - name else s.photoBackupBuckets + name) }
    fun allAlbums() = update { it.copy(photoBackupBuckets = emptySet()) }
    fun runNow() = viewModelScope.launch { repo.runNow(); _events.send(PhotoEvent.Message(UiText.Res(R.string.pb_started))) }

    /** Chooses the Google Photos library, asking the account for upload permission first. */
    fun setPhotosAccount(a: DriveAccount?) = viewModelScope.launch {
        if (a == null) { update { it.copy(photoBackupPhotosAccount = null) }; return@launch }
        if (runCatching { auth.hasScope(a.id, PhotosLibraryApi.SCOPE) }.getOrDefault(false)) { choose(a.id); return@launch }
        if (own.hasCredential(a.id)) { browserConsent(a); return@launch }
        runCatching { auth.beginScope(a.email, PhotosLibraryApi.SCOPE) }.onSuccess { o ->
            when (o) {
                is GoogleAuthManager.Outcome.Authorized -> { auth.rememberScoped(a.id, PhotosLibraryApi.SCOPE, o.accessToken); choose(a.id) }
                is GoogleAuthManager.Outcome.NeedsUi -> { pendingAccount = a.id; _events.send(PhotoEvent.Consent(IntentSenderRequest.Builder(o.pendingIntent.intentSender).build())) }
            }
        }.onFailure { _events.send(PhotoEvent.Message(UiText.of(it))) }
    }

    fun onConsentResult(code: Int, data: android.content.Intent?) = viewModelScope.launch {
        val id = pendingAccount ?: return@launch
        pendingAccount = null
        if (code != Activity.RESULT_OK) { _events.send(PhotoEvent.Message(UiText.Res(R.string.msg_sign_in_cancelled))); return@launch }
        runCatching { auth.completeFromIntent(data) }.onSuccess { auth.rememberScoped(id, PhotosLibraryApi.SCOPE, it.accessToken); choose(id) }
            .onFailure { _events.send(PhotoEvent.Message(UiText.of(it))) }
    }

    private fun browserConsent(a: DriveAccount) {
        browserJob?.cancel()
        browserJob = viewModelScope.launch {
            val session = runCatching { own.begin(a.email, OwnClientAuth.scopesFor(a.access) + PhotosLibraryApi.SCOPE) }.getOrElse { _events.send(PhotoEvent.Message(UiText.of(it))); return@launch }
            try {
                browserUrl.value = session.authorizationUrl
                _events.send(PhotoEvent.Browser(session.authorizationUrl))
                val tokens = session.awaitTokens()
                // Make sure the same account was chosen in the browser.
                val temp = "pending-photos:" + System.nanoTime()
                auth.remember(temp, tokens.accessToken)
                val email = drive.about(temp).user?.emailAddress?.lowercase()
                if (email != a.id.lowercase()) { _events.send(PhotoEvent.Message(UiText.Res(R.string.pb_wrong_account, a.email))); return@launch }
                own.saveCredential(a.id, session.client, tokens, OwnClientAuth.scopesFor(a.access) + PhotosLibraryApi.SCOPE)
                choose(a.id)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { _events.send(PhotoEvent.Message(UiText.Res(R.string.acc_auth_failed, e.message ?: e.javaClass.simpleName)))
            } finally { session.close(); browserUrl.value = null }
        }
    }

    fun cancelBrowser() { browserJob?.cancel(); browserUrl.value = null }

    private suspend fun choose(id: String) {
        settingsRepo.update { it.copy(photoBackupPhotosAccount = id) }
        repo.schedule()
        _events.send(PhotoEvent.Message(UiText.Res(R.string.pb_photos_ready, id)))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoBackupScreen(onBack: () -> Unit, vm: PhotoBackupViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val canRead by vm.canRead.collectAsState()
    val partial by vm.partial.collectAsState()
    val albums by vm.albums.collectAsState()
    val report by vm.report.collectAsState()
    val drive by vm.driveCounts.collectAsState()
    val photos by vm.photosCounts.collectAsState()
    val browserUrl by vm.browserUrl.collectAsState()
    val context = LocalContext.current
    var askExisting by remember { mutableStateOf(false) }
    var pickPhotos by remember { mutableStateOf(false) }
    var editFolder by remember { mutableStateOf(false) }

    val permissions = buildList {
        if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.READ_MEDIA_IMAGES); add(Manifest.permission.READ_MEDIA_VIDEO) }
        else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshAccess()
        if (vm.canRead.value || it.values.any { g -> g }) askExisting = true
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.onConsentResult(it.resultCode, it.data) }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is PhotoEvent.Message -> Toast.makeText(context, e.text.resolve(context), Toast.LENGTH_LONG).show()
                is PhotoEvent.Consent -> consent.launch(e.request)
                is PhotoEvent.Browser -> openInBrowser(context, e.url)
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.pb_title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.pb_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            SwitchRow(stringResource(R.string.pb_enable), stringResource(R.string.pb_enable_desc), s.photoBackupEnabled && canRead) { on ->
                if (!on) vm.setEnabled(false)
                else if (!canRead) askPermission.launch(permissions)
                else askExisting = true
            }
            if (!canRead) Text(stringResource(R.string.pb_permission_needed), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            if (partial) {
                Text(stringResource(R.string.pb_partial), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
                TextButton(onClick = { askPermission.launch(permissions) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.pb_allow_all)) }
            }

            if (s.photoBackupEnabled && canRead) {
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (s.photoBackupDrive) Text(stringResource(R.string.pb_status_drive, drive["DONE"] ?: 0, drive["QUEUED"] ?: 0))
                        if (s.photoBackupPhotosAccount != null) Text(stringResource(R.string.pb_status_photos, photos["DONE"] ?: 0, (photos["FAILED"] ?: 0) + (photos["SKIPPED"] ?: 0)))
                        report?.let { r ->
                            Text(stringResource(R.string.pb_last, r.scanned, r.queuedToDrive, r.uploadedToPhotos, r.failed), style = MaterialTheme.typography.bodySmall)
                            if (r.photosNeedsPermission) Text(stringResource(R.string.pb_photos_needs_permission), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            r.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        }
                        Button(onClick = { vm.runNow() }) { Text(stringResource(R.string.pb_now)) }
                    }
                }
            }

            SectionHeader(stringResource(R.string.pb_where))
            SwitchRow(stringResource(R.string.pb_drive), stringResource(R.string.pb_drive_desc, s.photoBackupDriveFolder), s.photoBackupDrive) { vm.setDrive(it) }
            TextButton(onClick = { editFolder = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.pb_drive_folder)) }
            ListItem(
                headlineContent = { Text(stringResource(R.string.pb_photos)) },
                supportingContent = { Text(s.photoBackupPhotosAccount?.let { stringResource(R.string.pb_photos_on, it) } ?: stringResource(R.string.pb_photos_off)) },
                trailingContent = { OutlinedButton(onClick = { pickPhotos = true }) { Text(stringResource(R.string.pb_choose)) } },
            )
            Text(stringResource(R.string.pb_photos_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp))

            SectionHeader(stringResource(R.string.pb_what))
            SwitchRow(stringResource(R.string.pb_videos), null, s.photoBackupVideos) { vm.setVideos(it) }
            Text(stringResource(R.string.pb_albums), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.photoBackupBuckets.isEmpty(), onClick = { vm.allAlbums() }, label = { Text(stringResource(R.string.pb_albums_all)) })
                albums.forEach { (name, n) ->
                    FilterChip(selected = name in s.photoBackupBuckets, onClick = { vm.toggleAlbum(name) }, label = { Text("${name.ifEmpty { "—" }} ($n)") })
                }
            }

            SectionHeader(stringResource(R.string.pb_when))
            SwitchRow(stringResource(R.string.pb_wifi), null, s.photoBackupWifiOnly) { vm.setWifi(it) }
            SwitchRow(stringResource(R.string.pb_charging), null, s.photoBackupChargingOnly) { vm.setCharging(it) }
            Text(stringResource(R.string.pb_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
    }

    if (askExisting) AlertDialog(
        onDismissRequest = { askExisting = false },
        title = { Text(stringResource(R.string.pb_enable)) },
        text = { Text(stringResource(R.string.pb_existing_q)) },
        confirmButton = { TextButton(onClick = { askExisting = false; vm.setEnabled(true, includeExisting = true) }) { Text(stringResource(R.string.pb_existing_all)) } },
        dismissButton = { TextButton(onClick = { askExisting = false; vm.setEnabled(true, includeExisting = false) }) { Text(stringResource(R.string.pb_existing_new)) } },
    )
    if (pickPhotos) AlertDialog(
        onDismissRequest = { pickPhotos = false },
        title = { Text(stringResource(R.string.pb_photos)) },
        text = {
            Column {
                ListItem(headlineContent = { Text(stringResource(R.string.pb_photos_off)) },
                    leadingContent = { RadioButton(s.photoBackupPhotosAccount == null, onClick = { pickPhotos = false; vm.setPhotosAccount(null) }) })
                accounts.forEach { a ->
                    ListItem(headlineContent = { Text(a.displayName) }, supportingContent = { Text(a.email) },
                        leadingContent = { RadioButton(s.photoBackupPhotosAccount == a.id, onClick = { pickPhotos = false; vm.setPhotosAccount(a) }) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { pickPhotos = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (editFolder) TextInputDialog(stringResource(R.string.pb_drive_folder), initial = s.photoBackupDriveFolder, label = stringResource(R.string.name),
        onDismiss = { editFolder = false }) { vm.setFolder(it); editFolder = false }
    browserUrl?.let { url -> BrowserWaitDialog(onReopen = { openInBrowser(context, url) }, onCancel = { vm.cancelBrowser() }) }
}
