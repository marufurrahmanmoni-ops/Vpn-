package com.moni.cloudmerge.ui.analyzer

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.data.db.AccountDao
import com.moni.cloudmerge.data.db.CachedFileDao
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.sync.IndexSync
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.allocation.BalancePlanner
import com.moni.cloudmerge.domain.analysis.AnalysisReport
import com.moni.cloudmerge.domain.analysis.IndexedFile
import com.moni.cloudmerge.domain.analysis.Recommendation
import com.moni.cloudmerge.domain.analysis.StorageAnalyzer
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileKind
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.ui.common.ConfirmDialog
import com.moni.cloudmerge.ui.common.SectionHeader
import com.moni.cloudmerge.ui.common.StorageBar
import com.moni.cloudmerge.ui.common.kindColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AnalyzerViewModel @Inject constructor(
    private val files: CachedFileDao,
    private val accountDao: AccountDao,
    accounts: AccountRepository,
    private val repo: AccountRepository,
    private val sync: IndexSync,
    private val transfers: TransferRepository,
) : ViewModel() {
    val report = MutableStateFlow<AnalysisReport?>(null)
    val indexed = MutableStateFlow(0 to 0)
    val accounts = accounts.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val balancePlan = MutableStateFlow<List<BalancePlanner.Move>?>(null)

    fun load() = viewModelScope.launch {
        val all = accountDao.all()
        indexed.value = all.count { it.indexComplete } to all.size
        val fractions = accounts.value.associate { it.displayName to it.quota.fraction }
        report.value = withContext(Dispatchers.Default) {
            StorageAnalyzer.analyze(files.allForAnalysis().map {
                IndexedFile(it.accountId, it.fileId, it.parentId, it.name, it.mimeType, it.size, it.md5, it.modifiedTime, it.trashed)
            }, fractions)
        }
    }

    fun buildIndex() = sync.syncNow()

    fun planBalance() = viewModelScope.launch {
        val caps = repo.capacities()
        val movable = files.allForAnalysis().filter { !it.trashed && it.size > 0 && it.md5 != null }.map { BalancePlanner.Movable(it.accountId, it.fileId, it.size) }
        balancePlan.value = withContext(Dispatchers.Default) { BalancePlanner.plan(caps, movable) }
    }

    /** Runs only after the user confirmed: verified MOVE transfers (originals go to trash). */
    fun executeBalance() = viewModelScope.launch {
        val plan = balancePlan.value ?: return@launch
        balancePlan.value = null
        val byId = files.allForAnalysis().associateBy { it.accountId + "/" + it.fileId }
        plan.groupBy { it.to }.forEach { (to, moves) ->
            val items = moves.mapNotNull { m -> byId[m.from + "/" + m.fileId]?.let { FileItem(it.accountId + "/" + it.fileId, it.name, it.mimeType, false, it.size, it.modifiedTime, FileSource.Drive(it.accountId, it.fileId, it.parentId)) } }
            transfers.enqueue(items, Location.Drive(to, "root"), TransferOperation.MOVE, origin = "BALANCE")
        }
    }

    fun dismissBalance() { balancePlan.value = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyzerScreen(onBack: () -> Unit, vm: AnalyzerViewModel = hiltViewModel()) {
    val report by vm.report.collectAsState()
    val indexed by vm.indexed.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val plan by vm.balancePlan.collectAsState()
    LaunchedEffect(Unit) { vm.load() }

    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.an_title)) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
    }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Text(stringResource(R.string.an_index_hint, indexed.first, indexed.second), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.buildIndex() }) { Text(stringResource(R.string.an_build_index)) }
                    OutlinedButton(onClick = { vm.load() }) { Text(stringResource(R.string.refresh)) }
                }
            }
            val r = report
            if (r == null) { item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }; return@LazyColumn }

            item { SectionHeader(stringResource(R.string.an_by_type)) }
            item { TypeDonut(r) }

            item { SectionHeader(stringResource(R.string.an_per_account)) }
            items(accounts, key = { it.id }) { a ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row {
                        Text(a.displayName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (a.quota.limit == null) Format.bytes(a.quota.usage) else "${Format.bytes(a.quota.usage)} / ${Format.bytes(a.quota.limit)}", style = MaterialTheme.typography.labelMedium)
                    }
                    StorageBar(a.quota.fraction, height = 8)
                }
            }
            item {
                OutlinedButton(onClick = { vm.planBalance() }, modifier = Modifier.padding(16.dp)) { Text(stringResource(R.string.an_balance)) }
            }

            item { SectionHeader(stringResource(R.string.an_recommendations)) }
            item { Text(stringResource(R.string.an_never_deletes), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
            items(r.recommendations) { rec ->
                val text = when (rec) {
                    is Recommendation.RemoveDuplicates -> stringResource(R.string.an_rec_duplicates, rec.groups, Format.bytes(rec.bytes))
                    is Recommendation.EmptyTrash -> stringResource(R.string.an_rec_trash, Format.bytes(rec.bytes))
                    is Recommendation.ReviewLargeFiles -> stringResource(R.string.an_rec_large, rec.count, Format.bytes(rec.bytes))
                    is Recommendation.RemoveEmptyFolders -> stringResource(R.string.an_rec_empty, rec.count)
                    is Recommendation.AccountNearlyFull -> stringResource(R.string.an_rec_full, rec.accountId, Format.percent(rec.fraction))
                }
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Text(text, Modifier.padding(14.dp))
                }
            }
            item { Text("${stringResource(R.string.an_reclaimable)}: ${Format.bytes(r.reclaimableBytes)}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp)) }

            item { SectionHeader(stringResource(R.string.an_largest)) }
            items(r.largest.take(20), key = { "l" + it.accountId + it.fileId }) { f -> FileLine(f.name, Format.bytes(f.size), accounts.firstOrNull { it.id == f.accountId }?.displayName) }

            item { SectionHeader("${stringResource(R.string.an_duplicates)} (${r.duplicates.size})") }
            items(r.duplicates.take(30), key = { "d" + it.md5 }) { g ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text("${g.files.first().name} × ${g.files.size}" + if (g.crossAccount) " · ${stringResource(R.string.an_cross_account)}" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${stringResource(R.string.an_reclaimable)} ${Format.bytes(g.reclaimable)}", style = MaterialTheme.typography.bodySmall)
                }
            }
            item { SectionHeader("${stringResource(R.string.an_empty_folders)} (${r.emptyFolders.size})") }
            items(r.emptyFolders.take(30), key = { "e" + it.accountId + it.fileId }) { f -> FileLine(f.name, "", accounts.firstOrNull { it.id == f.accountId }?.displayName) }
        }
    }

    plan?.let { moves ->
        if (moves.isEmpty()) ConfirmDialog(stringResource(R.string.an_balance), stringResource(R.string.an_balance_none), stringResource(R.string.ok), onDismiss = vm::dismissBalance) { vm.dismissBalance() }
        else ConfirmDialog(stringResource(R.string.an_balance), stringResource(R.string.an_balance_plan, moves.size, Format.bytes(moves.sumOf { it.size })), stringResource(R.string.ok),
            onDismiss = vm::dismissBalance) { vm.executeBalance() }
    }
}

@Composable
private fun FileLine(name: String, right: String, account: String?) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            account?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text(right, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun TypeDonut(r: AnalysisReport) {
    val entries = r.bytesByKind.entries.filter { it.value > 0 }.sortedByDescending { it.value }
    val total = entries.sumOf { it.value }.coerceAtLeast(1)
    val colors = entries.associate { it.key to kindColor(it.key) }
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(140.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(140.dp)) {
                var start = -90f
                entries.forEach { (k, v) ->
                    val sweep = 360f * v / total
                    drawArc(colors.getValue(k), start, sweep, useCenter = false, style = Stroke(width = 28f), size = Size(size.width, size.height))
                    start += sweep
                }
            }
            Text(Format.bytes(r.totalBytes), style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            entries.take(8).forEach { (k, v) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).let { m -> m }) { Canvas(Modifier.size(10.dp)) { drawCircle(colors.getValue(k)) } }
                    Spacer(Modifier.width(6.dp))
                    Text("${k.label()} · ${Format.bytes(v)} (${r.countByKind[k] ?: 0})", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun FileKind.label() = name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

