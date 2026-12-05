package com.moni.cloudmerge.ui.accounts

import com.moni.cloudmerge.ui.common.UiText
import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.auth.OwnClientAuth
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.sync.IndexSync
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.model.DriveAccount
import com.moni.cloudmerge.domain.model.DriveAccess
import com.moni.cloudmerge.ui.common.ConfirmDialog
import com.moni.cloudmerge.ui.common.StorageBar
import com.moni.cloudmerge.ui.common.TextInputDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface AccountsEvent {
    data class LaunchAuth(val request: IntentSenderRequest) : AccountsEvent
    data class Message(val text: UiText) : AccountsEvent
    data class OpenBrowser(val url: String) : AccountsEvent
}

@HiltViewModel
class AccountsViewModel @Inject constructor(
    private val repo: AccountRepository,
    private val auth: GoogleAuthManager,
    private val indexSync: IndexSync,
    private val own: OwnClientAuth,
) : ViewModel() {
    val ownClient = own.client
    /** True when accounts can be signed in through the browser instead of the phone's account list. */
    val browserAvailable get() = own.builtIn != null || own.client.value != null
    /** Non-null while the browser sign-in with the user's own client is in progress. */
    val browserSignIn = MutableStateFlow<String?>(null)
    private var browserJob: kotlinx.coroutines.Job? = null

    fun saveOwnClient(id: String, secret: String) = viewModelScope.launch {
        runCatching { own.saveClient(id, secret) }
            .onSuccess { _events.send(AccountsEvent.Message(UiText.Res(R.string.own_saved))) }
            .onFailure { _events.send(AccountsEvent.Message(UiText.of(it))) }
    }

    fun clearOwnClient() = own.clearClient()

    /** Access preselected in the add-account dialog (set by the build, see docs/PUBLISHING.md). */
    val defaultAccess = DriveAccess.of(com.moni.cloudmerge.BuildConfig.DEFAULT_DRIVE_ACCESS)
    /** Access asked for in the Google Play services flow that is waiting for its result. */
    private var pendingAccess = defaultAccess

    /** Sign-in in the system browser with the user's own OAuth client (loopback redirect + PKCE). */
    fun addWithOwnClient(loginHint: String? = null, access: DriveAccess = defaultAccess) {
        browserJob?.cancel()
        browserJob = viewModelScope.launch {
            val session = runCatching { own.begin(loginHint, OwnClientAuth.scopesFor(access)) }.getOrElse { _events.send(AccountsEvent.Message(UiText.of(it))); return@launch }
            try {
                browserSignIn.value = session.authorizationUrl
                _events.send(AccountsEvent.OpenBrowser(session.authorizationUrl))
                val tokens = session.awaitTokens()
                busy.value = true
                val account = repo.addAuthorized(tokens.accessToken, null, access)
                own.saveCredential(account.id, session.client, tokens, OwnClientAuth.scopesFor(access))
                _events.send(AccountsEvent.Message(UiText.Res(R.string.acc_added, account.email)))
                indexSync.syncNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(AccountsEvent.Message(UiText.Res(R.string.acc_auth_failed, e.message ?: e.javaClass.simpleName)))
            } finally {
                session.close()
                browserSignIn.value = null
                busy.value = false
            }
        }
    }

    fun cancelBrowserSignIn() { browserJob?.cancel(); browserSignIn.value = null }

    val accounts = repo.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val busy = MutableStateFlow(false)
    private val _events = Channel<AccountsEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    fun refresh() = viewModelScope.launch {
        busy.value = true
        repo.refreshAllQuotas()
        busy.value = false
    }

    fun addAccount(access: DriveAccess = defaultAccess) { pendingAccess = access; start { auth.beginAddAccount(access) } }

    /** Signs in again, optionally switching between full and limited access. */
    fun reconnect(account: DriveAccount, access: DriveAccess = account.access) {
        if (own.hasCredential(account.id)) addWithOwnClient(account.email, access)
        else { pendingAccess = access; start { auth.beginReauthorize(account.email, access) } }
    }

    private fun start(block: suspend () -> GoogleAuthManager.Outcome) = viewModelScope.launch {
        busy.value = true
        runCatching { block() }
            .onSuccess { outcome ->
                when (outcome) {
                    is GoogleAuthManager.Outcome.NeedsUi -> _events.send(AccountsEvent.LaunchAuth(IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build()))
                    is GoogleAuthManager.Outcome.Authorized -> register(outcome)
                }
            }
            .onFailure { _events.send(AccountsEvent.Message(UiText.Res(R.string.acc_auth_failed, it.message ?: it.javaClass.simpleName))) }
        busy.value = false
    }

    fun onAuthResult(resultCode: Int, data: android.content.Intent?) = viewModelScope.launch {
        if (resultCode != Activity.RESULT_OK) { _events.send(AccountsEvent.Message(UiText.Res(R.string.msg_sign_in_cancelled))); return@launch }
        busy.value = true
        runCatching { register(auth.completeFromIntent(data)) }.onFailure { _events.send(AccountsEvent.Message(UiText.Res(R.string.acc_auth_failed, it.message ?: it.javaClass.simpleName))) }
        busy.value = false
    }

    private suspend fun register(outcome: GoogleAuthManager.Outcome.Authorized) {
        val account = repo.addAuthorized(outcome.accessToken, outcome.email, pendingAccess)
        _events.send(AccountsEvent.Message(UiText.Res(R.string.acc_added, account.email)))
        indexSync.syncNow()
    }

    fun rename(a: DriveAccount, name: String) = viewModelScope.launch { repo.rename(a.id, name) }
    fun remove(a: DriveAccount) = viewModelScope.launch { runCatching { repo.remove(a.id) }.onFailure { _events.send(AccountsEvent.Message(UiText.of(it))) } }
    fun setPreferred(a: DriveAccount) = viewModelScope.launch { repo.setPreferred(a.id) }
    fun setExcluded(a: DriveAccount, excluded: Boolean) = viewModelScope.launch { repo.setExcluded(a.id, excluded) }
    fun syncIndex() = indexSync.syncNow()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(onOwnClientGuide: () -> Unit = {}, vm: AccountsViewModel = hiltViewModel()) {
    val accounts by vm.accounts.collectAsState()
    val busy by vm.busy.collectAsState()
    val context = LocalContext.current
    var renameTarget by remember { mutableStateOf<DriveAccount?>(null) }
    var removeTarget by remember { mutableStateOf<DriveAccount?>(null) }
    val ownClient by vm.ownClient.collectAsState()
    val browserUrl by vm.browserSignIn.collectAsState()
    var chooseMethod by remember { mutableStateOf(false) }
    var switchTarget by remember { mutableStateOf<DriveAccount?>(null) }
    var editOwnClient by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.onAuthResult(it.resultCode, it.data) }

    LaunchedEffect(Unit) {
        vm.refresh()
        vm.events.collect { e ->
            when (e) {
                is AccountsEvent.LaunchAuth -> launcher.launch(e.request)
                is AccountsEvent.Message -> Toast.makeText(context, e.text.resolve(context), Toast.LENGTH_LONG).show()
                is AccountsEvent.OpenBrowser -> openInBrowser(context, e.url)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.acc_title)) }, actions = {
                IconButton(onClick = { vm.refresh() }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.refresh)) }
                // Own client is an advanced, optional setting: normal sign-in needs nothing from the user.
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.own_menu)) }, onClick = { menu = false; editOwnClient = true })
                }
            })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { chooseMethod = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.acc_add)) })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                item {
                    Text(stringResource(if (ownClient != null || vm.browserAvailable) R.string.acc_browser_note else R.string.acc_device_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 12.dp))
                }
                if (ownClient != null) item {
                    OwnClientCard(ownClient, onEdit = { editOwnClient = true }, onGuide = onOwnClientGuide, onClear = { vm.clearOwnClient() })
                    Spacer(Modifier.height(12.dp))
                }
                items(accounts, key = { it.id }) { a ->
                    AccountCard(a, onReconnect = { vm.reconnect(a) }, onSwitchAccess = { switchTarget = a }, onRename = { renameTarget = a }, onRemove = { removeTarget = a },
                        onPreferred = { vm.setPreferred(a) }, onExclude = { vm.setExcluded(a, !a.excludedFromUnified) }, onSync = { vm.syncIndex() })
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    renameTarget?.let { a ->
        TextInputDialog(stringResource(R.string.rename), initial = a.displayName, label = stringResource(R.string.name), onDismiss = { renameTarget = null }) {
            vm.rename(a, it); renameTarget = null
        }
    }
    if (chooseMethod) AddMethodDialog(vm.defaultAccess, browser = ownClient != null || vm.browserAvailable, onDismiss = { chooseMethod = false },
        onPlay = { chooseMethod = false; vm.addAccount(it) }, onOwn = { chooseMethod = false; vm.addWithOwnClient(access = it) })
    switchTarget?.let { a ->
        val to = if (a.access == DriveAccess.FULL) DriveAccess.LIMITED else DriveAccess.FULL
        ConfirmDialog(stringResource(if (to == DriveAccess.FULL) R.string.access_switch_full else R.string.access_switch_limited),
            stringResource(if (to == DriveAccess.FULL) R.string.access_full_desc else R.string.access_limited_desc),
            stringResource(R.string.acc_reconnect), onDismiss = { switchTarget = null }) {
            vm.reconnect(a, to); switchTarget = null
        }
    }
    if (editOwnClient) OwnClientDialog(ownClient, onDismiss = { editOwnClient = false }, onGuide = onOwnClientGuide) { id, secret ->
        vm.saveOwnClient(id, secret); editOwnClient = false
    }
    browserUrl?.let { url -> BrowserWaitDialog(onReopen = { openInBrowser(context, url) }, onCancel = { vm.cancelBrowserSignIn() }) }
    removeTarget?.let { a ->
        ConfirmDialog(stringResource(R.string.remove), stringResource(R.string.acc_remove_confirm, a.email), stringResource(R.string.remove), onDismiss = { removeTarget = null }) {
            vm.remove(a); removeTarget = null
        }
    }
}

@Composable
private fun AccountCard(
    a: DriveAccount, onReconnect: () -> Unit, onSwitchAccess: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit,
    onPreferred: () -> Unit, onExclude: () -> Unit, onSync: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (a.photoUrl != null) AsyncImage(a.photoUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(44.dp).clip(CircleShape))
                else Icon(Icons.Outlined.AccountCircle, null, Modifier.size(44.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(a.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                        if (a.preferred) Icon(Icons.Outlined.Star, stringResource(R.string.acc_preferred), Modifier.padding(start = 4.dp).size(18.dp), tint = Color(0xFFF2B600))
                    }
                    Text(a.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (a.access == DriveAccess.LIMITED) Text(stringResource(R.string.access_limited_badge), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.acc_set_preferred)) }, onClick = { menu = false; onPreferred() })
                    DropdownMenuItem(text = { Text(stringResource(if (a.excludedFromUnified) R.string.acc_include else R.string.acc_exclude)) }, onClick = { menu = false; onExclude() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.acc_reconnect)) }, onClick = { menu = false; onReconnect() })
                    DropdownMenuItem(text = { Text(stringResource(if (a.access == DriveAccess.FULL) R.string.access_switch_limited else R.string.access_switch_full)) }, onClick = { menu = false; onSwitchAccess() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.acc_sync_index)) }, onClick = { menu = false; onSync() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.remove)) }, onClick = { menu = false; onRemove() })
                }
            }
            Spacer(Modifier.height(12.dp))
            StorageBar(a.quota.fraction)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val usage = if (a.quota.limit == null) "${Format.bytes(a.quota.usage)} · ${stringResource(R.string.acc_unlimited)}"
                    else stringResource(R.string.home_used_of, Format.bytes(a.quota.usage), Format.bytes(a.quota.limit))
                Text(usage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                when (a.authState) {
                    AuthState.OK -> StatusChip(Icons.Outlined.CheckCircle, stringResource(R.string.acc_ok), MaterialTheme.colorScheme.secondary)
                    else -> StatusChip(Icons.Outlined.ErrorOutline, stringResource(if (a.authState == AuthState.NEEDS_REAUTH) R.string.acc_needs_reauth else R.string.acc_error), MaterialTheme.colorScheme.error)
                }
            }
            if (a.authState != AuthState.OK) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = onReconnect) { Text(stringResource(R.string.acc_reconnect)) }
            }
        }
    }
}

@Composable
private fun StatusChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}
