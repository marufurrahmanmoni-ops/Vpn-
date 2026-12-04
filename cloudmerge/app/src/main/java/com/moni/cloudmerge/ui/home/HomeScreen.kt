package com.moni.cloudmerge.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.db.TransferTotals
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.LibraryRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.UnifiedQuota
import com.moni.cloudmerge.ui.OpenFileBus
import com.moni.cloudmerge.ui.common.FileThumb
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.StorageBar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val accounts: AccountRepository,
    library: LibraryRepository,
    transfers: TransferRepository,
    private val bus: OpenFileBus,
) : ViewModel() {
    val quota = accounts.unifiedQuota.stateIn(viewModelScope, SharingStarted.Eagerly, UnifiedQuota(0, 0, 0, 0))
    val accountList = accounts.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val recent = library.recentItems.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val active = transfers.active.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val totals = transfers.totals.stateIn(viewModelScope, SharingStarted.Eagerly, TransferTotals(0, 0, 0, 0))
    fun refresh() = viewModelScope.launch { accounts.refreshAllQuotas() }
    fun open(item: FileItem) = bus.open(item)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onUpload: () -> Unit, onDownload: () -> Unit, onDriveToDrive: () -> Unit, onAnalyzer: () -> Unit,
    onAddAccount: () -> Unit, onTransfers: () -> Unit, onOpenViewer: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val quota by vm.quota.collectAsState()
    val accounts by vm.accountList.collectAsState()
    val recent by vm.recent.collectAsState()
    val active by vm.active.collectAsState()
    val totals by vm.totals.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }

    Scaffold(topBar = { LargeTopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (accounts.isEmpty()) {
                item {
                    Card(Modifier.padding(16.dp), shape = RoundedCornerShape(24.dp)) {
                        Column(Modifier.padding(24.dp)) {
                            Icon(Icons.Outlined.Merge, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(12.dp))
                            Text(stringResource(R.string.home_no_accounts_title), style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.home_no_accounts_body), style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = onAddAccount) { Text(stringResource(R.string.home_add_account)) }
                        }
                    }
                }
                return@LazyColumn
            }
            item { StorageCard(quota) }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Shortcut(Icons.Outlined.CloudUpload, stringResource(R.string.home_upload), Modifier.weight(1f), onUpload)
                    Shortcut(Icons.Outlined.CloudDownload, stringResource(R.string.home_download), Modifier.weight(1f), onDownload)
                    Shortcut(Icons.Outlined.CompareArrows, stringResource(R.string.home_drive_to_drive), Modifier.weight(1f), onDriveToDrive)
                    Shortcut(Icons.Outlined.Analytics, stringResource(R.string.home_analyzer), Modifier.weight(1f), onAnalyzer)
                }
            }
            if (active.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.home_active_transfers)) }
                items(active.take(3), key = { it.id }) { t ->
                    Column(Modifier.fillMaxWidth().clickable(onClick = onTransfers).padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(progress = { if (t.totalBytes > 0) t.bytesDone.toFloat() / t.totalBytes else 0f }, modifier = Modifier.fillMaxWidth())
                    }
                }
                item { TextButton(onClick = onTransfers, modifier = Modifier.padding(horizontal = 8.dp)) { Text("${active.size} · ${stringResource(R.string.nav_transfers)}") } }
            }
            item { SectionHeader(stringResource(R.string.an_per_account)) }
            items(accounts.take(5), key = { it.id }) { a ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row { Text(a.displayName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(Format.percent(a.quota.fraction), style = MaterialTheme.typography.labelMedium) }
                    Spacer(Modifier.height(4.dp))
                    StorageBar(a.quota.fraction, height = 6)
                }
            }
            item {
                SectionHeader(stringResource(R.string.home_stats))
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Stat(stringResource(R.string.home_uploaded), Format.bytes(totals.uploaded ?: 0))
                    Stat(stringResource(R.string.home_downloaded), Format.bytes(totals.downloaded ?: 0))
                    Stat(stringResource(R.string.tr_completed), totals.completed.toString())
                    Stat(stringResource(R.string.tr_failed), totals.failed.toString())
                }
            }
            if (recent.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.home_recent)) }
                items(recent.take(8), key = { "r" + it.key }) { f ->
                    Row(Modifier.fillMaxWidth().clickable { vm.open(f); onOpenViewer() }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FileThumb(f, 40)
                        Spacer(Modifier.size(12.dp))
                        Column { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(Format.date(f.modifiedTime), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageCard(q: UnifiedQuota) {
    Card(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(22.dp)) {
            Text(stringResource(R.string.home_combined_storage), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.height(6.dp))
            Text(Format.bytes(q.total), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(stringResource(R.string.home_accounts_connected, q.accounts), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.height(14.dp))
            StorageBar(q.fraction, height = 12)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Stat(stringResource(R.string.home_used), Format.bytes(q.used))
                Stat(stringResource(R.string.home_available), Format.bytes(q.available))
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.home_quota_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Shortcut(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.clickable(onClick = onClick)) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
