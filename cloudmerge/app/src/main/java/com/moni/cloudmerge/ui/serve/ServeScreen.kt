package com.moni.cloudmerge.ui.serve

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import com.moni.cloudmerge.data.serve.CloudDocumentsProvider
import com.moni.cloudmerge.data.serve.ServeController
import com.moni.cloudmerge.data.serve.ServeState
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.settings.SwitchRow
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ServeViewModel @Inject constructor(
    private val controller: ServeController,
    private val settings: SettingsRepository,
    @ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    val state = controller.state
    val config = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val user get() = controller.user
    fun password() = controller.password()
    fun newPassword(): String = controller.newPassword()
    fun start() = controller.start()
    fun stop() = controller.stop()
    fun setReadOnly(v: Boolean) = viewModelScope.launch { settings.update { it.copy(webdavReadOnly = v) } }
    fun setFilesApp(v: Boolean) = viewModelScope.launch {
        settings.update { it.copy(filesAppEnabled = v) }
        CloudDocumentsProvider.notifyRootsChanged(context)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServeScreen(onBack: () -> Unit, vm: ServeViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val cfg by vm.config.collectAsState()
    val context = LocalContext.current
    // Null if the Android Keystore can't be used (the share then refuses to start).
    var password by remember { mutableStateOf(runCatching { vm.password() }.getOrNull()) }
    var show by remember { mutableStateOf(false) }
    fun copy(text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("cloudmerge", text))

    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.serve_screen_title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionHeader(stringResource(R.string.serve_files_app))
            SwitchRow(stringResource(R.string.serve_files_app_switch), stringResource(R.string.serve_files_app_desc), cfg.filesAppEnabled) { vm.setFilesApp(it) }
            if (cfg.appLock) Text(stringResource(R.string.serve_files_app_locked), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))

            SectionHeader(stringResource(R.string.serve_title))
            Card(Modifier.fillMaxWidth().padding(16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (val s = state) {
                        is ServeState.Running -> {
                            Text(stringResource(R.string.serve_running), style = MaterialTheme.typography.titleMedium)
                            SelectionContainer { Text(s.url, style = MaterialTheme.typography.headlineSmall) }
                            Text(stringResource(R.string.serve_user_x, vm.user))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { copy(s.url) }) { Text(stringResource(R.string.serve_copy_url)) }
                                Button(onClick = { vm.stop() }) { Text(stringResource(R.string.serve_stop)) }
                            }
                        }
                        is ServeState.Failed -> {
                            Text(s.message, color = MaterialTheme.colorScheme.error)
                            Button(onClick = { vm.start() }) { Text(stringResource(R.string.serve_start)) }
                        }
                        ServeState.Stopped -> {
                            Text(stringResource(R.string.serve_stopped), style = MaterialTheme.typography.titleMedium)
                            Button(onClick = { vm.start() }) { Text(stringResource(R.string.serve_start)) }
                        }
                    }
                    val pw = password
                    if (pw == null) Text(stringResource(R.string.serve_keystore_error), color = MaterialTheme.colorScheme.error)
                    else {
                        Text(stringResource(R.string.serve_password_x, if (show) pw else "••••••••••••"))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { show = !show }) { Text(stringResource(if (show) R.string.serve_hide else R.string.serve_show)) }
                            TextButton(onClick = { copy(pw) }) { Text(stringResource(R.string.files_copy)) }
                            TextButton(onClick = { password = runCatching { vm.newPassword() }.getOrNull() }) { Text(stringResource(R.string.serve_new_password)) }
                        }
                    }
                    if (state is ServeState.Running) Text(stringResource(R.string.serve_restart_note), style = MaterialTheme.typography.bodySmall)
                }
            }
            SwitchRow(stringResource(R.string.serve_read_only), null, cfg.webdavReadOnly) { vm.setReadOnly(it) }
            Text(stringResource(R.string.serve_help), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
        }
    }
}
