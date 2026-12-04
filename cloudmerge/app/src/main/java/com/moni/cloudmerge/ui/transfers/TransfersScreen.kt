package com.moni.cloudmerge.ui.transfers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.db.TransferEntity
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.transfer.TransferStatus
import com.moni.cloudmerge.ui.common.EmptyState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TransfersViewModel @Inject constructor(private val repo: TransferRepository) : ViewModel() {
    val transfers = repo.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun pause(t: TransferEntity) = viewModelScope.launch { repo.pause(t.id) }
    fun resume(t: TransferEntity) = viewModelScope.launch { repo.resume(t.id) }
    fun cancel(t: TransferEntity) = viewModelScope.launch { repo.cancel(t.id) }
    fun retry(t: TransferEntity) = viewModelScope.launch { repo.retry(t.id) }
    fun clearFinished() = viewModelScope.launch { repo.clearFinished() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(vm: TransfersViewModel = hiltViewModel()) {
    val all by vm.transfers.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val leaf = all.filter { !it.isFolder }
    val tabs = listOf(
        R.string.tr_active to leaf.filter { it.status == TransferStatus.RUNNING.name },
        R.string.tr_pending to leaf.filter { it.status in setOf("QUEUED", "PAUSED", "WAITING") },
        R.string.tr_completed to leaf.filter { it.status == TransferStatus.COMPLETED.name },
        R.string.tr_failed to leaf.filter { it.status in setOf("FAILED", "CANCELLED") },
    )
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.nav_transfers)) }, actions = {
            IconButton(onClick = vm::clearFinished) { Icon(Icons.Outlined.ClearAll, stringResource(R.string.tr_clear_finished)) }
        })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 12.dp) {
                tabs.forEachIndexed { i, (res, list) -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text("${stringResource(res)} (${list.size})") }) }
            }
            val list = tabs[tab].second
            if (list.isEmpty()) EmptyState(Icons.Outlined.SwapVert, stringResource(R.string.tr_empty))
            else LazyColumn(contentPadding = PaddingValues(16.dp)) {
                items(list, key = { it.id }) { t -> TransferCard(t, vm); Spacer(Modifier.height(10.dp)) }
            }
        }
    }
}

@Composable
private fun TransferCard(t: TransferEntity, vm: TransfersViewModel) {
    val status = TransferStatus.valueOf(t.status)
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(describe(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                when (status) {
                    TransferStatus.RUNNING, TransferStatus.QUEUED, TransferStatus.WAITING -> {
                        IconButton(onClick = { vm.pause(t) }) { Icon(Icons.Outlined.Pause, stringResource(R.string.tr_pause)) }
                        IconButton(onClick = { vm.cancel(t) }) { Icon(Icons.Outlined.Close, stringResource(R.string.tr_cancel)) }
                    }
                    TransferStatus.PAUSED -> {
                        IconButton(onClick = { vm.resume(t) }) { Icon(Icons.Outlined.PlayArrow, stringResource(R.string.tr_resume)) }
                        IconButton(onClick = { vm.cancel(t) }) { Icon(Icons.Outlined.Close, stringResource(R.string.tr_cancel)) }
                    }
                    TransferStatus.FAILED, TransferStatus.CANCELLED -> IconButton(onClick = { vm.retry(t) }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.tr_retry)) }
                    TransferStatus.COMPLETED -> Unit
                }
            }
            if (!status.isFinished) {
                Spacer(Modifier.height(8.dp))
                val fraction = if (t.totalBytes > 0) (t.bytesDone.toFloat() / t.totalBytes).coerceIn(0f, 1f) else 0f
                if (status == TransferStatus.RUNNING && t.totalBytes <= 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Row {
                    Text("${Format.bytes(t.bytesDone)} / ${Format.bytes(t.totalBytes)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (status == TransferStatus.RUNNING && t.speedBps > 0) {
                        Text(Format.speed(t.speedBps), style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(8.dp))
                        val eta = if (t.totalBytes > 0) (t.totalBytes - t.bytesDone) / t.speedBps else null
                        Text(stringResource(R.string.tr_eta, Format.duration(eta)), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            val statusText = when {
                t.scheduledAt > System.currentTimeMillis() && status == TransferStatus.QUEUED -> stringResource(R.string.tr_scheduled, Format.date(t.scheduledAt))
                else -> stringResource(statusRes(status))
            }
            Text(statusText + (t.error?.let { " — $it" } ?: ""), style = MaterialTheme.typography.labelSmall,
                color = if (status == TransferStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, maxLines = 3)
        }
    }
}

@Composable
private fun describe(t: TransferEntity): String {
    val op = stringResource(if (t.operation == "MOVE") R.string.tr_move else R.string.tr_copy)
    val phone = stringResource(R.string.files_local)
    val unified = stringResource(R.string.files_unified)
    val chunked = stringResource(R.string.tr_chunked)
    fun end(type: String, account: String?) = when (type) {
        "LOCAL" -> phone
        "UNIFIED" -> unified + (account?.let { " ($it)" } ?: "")
        "CHUNKED" -> chunked
        else -> account ?: "Drive"
    }
    return "$op · ${end(t.sourceType, t.sourceAccountId)} → ${end(t.destType, t.destAccountId)}" + (if (t.encrypt) " · 🔒" else "") + (if (t.chunked) " · $chunked" else "")
}

private fun statusRes(s: TransferStatus) = when (s) {
    TransferStatus.QUEUED -> R.string.tr_status_QUEUED
    TransferStatus.RUNNING -> R.string.tr_status_RUNNING
    TransferStatus.PAUSED -> R.string.tr_status_PAUSED
    TransferStatus.COMPLETED -> R.string.tr_status_COMPLETED
    TransferStatus.FAILED -> R.string.tr_status_FAILED
    TransferStatus.CANCELLED -> R.string.tr_status_CANCELLED
    TransferStatus.WAITING -> R.string.tr_status_WAITING
}
