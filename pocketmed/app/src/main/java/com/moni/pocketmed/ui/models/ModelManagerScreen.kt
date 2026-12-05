package com.moni.pocketmed.ui.models

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.core.net.toUri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.core.device.DeviceInfo
import com.moni.pocketmed.core.device.formatBytes
import com.moni.pocketmed.inference.EngineState
import com.moni.pocketmed.inference.LoadResult
import com.moni.pocketmed.inference.ModelLoader
import com.moni.pocketmed.model.DownloadState
import com.moni.pocketmed.model.InstalledModel
import com.moni.pocketmed.model.ModelCatalog
import com.moni.pocketmed.model.ModelSpec
import com.moni.pocketmed.ui.components.Badge
import com.moni.pocketmed.ui.components.KeyValue
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ModelManagerScreen(c: AppContainer, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val installed by c.models.installed.collectAsState()
    val settings by c.settings.settings.collectAsState(initial = null)
    val engine by c.engine.state.collectAsState()
    val hasToken by c.settings.hasHfToken.collectAsState(initial = false)
    val device = remember { DeviceInfo.snapshot(ctx) }
    var message by remember { mutableStateOf<String?>(null) }
    var importProgress by remember { mutableStateOf<Float?>(null) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            importProgress = 0f
            message = runCatching {
                c.models.import(uri) { d, t -> importProgress = if (t > 0) d.toFloat() / t else 0f }
            }.fold({ res.getString(R.string.import_ok, it.meta.displayName) }, { it.message ?: "Import failed" })
            importProgress = null
        }
    }

    ScreenScaffold(stringResource(R.string.model_manager), onBack) {
        SectionCard(stringResource(R.string.this_device)) {
            KeyValue(stringResource(R.string.ram_physical), "%.1f GB".format(device.totalRamGb))
            KeyValue(stringResource(R.string.free_storage), formatBytes(device.freeStorageBytes))
            KeyValue(stringResource(R.string.chipset), device.soc)
            Text(stringResource(R.string.offline_after_download), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // Loaded model
        SectionCard(stringResource(R.string.runtime)) {
            when (val e = engine) {
                is EngineState.Ready -> {
                    KeyValue(stringResource(R.string.loaded_model), e.model.meta.displayName)
                    KeyValue(stringResource(R.string.backend), e.backend + (e.visionBackend?.let { " · vision $it" } ?: ""))
                    KeyValue(stringResource(R.string.context_window), "${e.maxTokens} tokens")
                    KeyValue(stringResource(R.string.load_time), "%.1f s".format(e.initMs / 1000.0))
                    e.fallbackNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    OutlinedButton(onClick = { scope.launch { c.engine.unload() } }) { Text(stringResource(R.string.unload)) }
                }
                is EngineState.Loading -> { Text(stringResource(R.string.loading_model_on, e.attempt)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                is EngineState.Failed -> Text(e.message, color = MaterialTheme.colorScheme.error)
                EngineState.Unloaded -> Text(stringResource(R.string.model_not_loaded_hint))
            }
        }

        TokenCard(c, hasToken) { message = it }

        Text(stringResource(R.string.available_models), style = MaterialTheme.typography.titleMedium)
        ModelCatalog.all.forEach { spec ->
            if (spec.requiredSoc != null && !device.soc.contains(spec.requiredSoc.removePrefix("Tensor ").trim(), true) &&
                installed.none { it.id == spec.id }) return@forEach
            CatalogCard(c, spec, installed.firstOrNull { it.id == spec.id }, settings?.activeModelId, device.totalRamGb,
                settings?.wifiOnlyDownloads ?: true, hasToken, onMessage = { message = it })
        }

        installed.filter { it.spec == null }.forEach { m ->
            ImportedCard(c, m, settings?.activeModelId) { message = it }
        }

        SectionCard(stringResource(R.string.medgemma_26b)) {
            Text(ModelCatalog.MEDGEMMA_26B_NOTE, style = MaterialTheme.typography.bodyMedium)
        }

        SectionCard(stringResource(R.string.deepseek_latest)) {
            Text(stringResource(R.string.deepseek_latest_body), style = MaterialTheme.typography.bodyMedium)
        }

        SectionCard(stringResource(R.string.import_model)) {
            Text(stringResource(R.string.import_model_body), style = MaterialTheme.typography.bodyMedium)
            importProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
            Button(onClick = { importer.launch(arrayOf("*/*")) }, enabled = importProgress == null) {
                Text(stringResource(R.string.choose_file))
            }
        }
    }

    message?.let { msg ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(msg) },
            confirmButton = { TextButton(onClick = { message = null }) { Text(stringResource(R.string.ok)) } })
    }
}

@Composable
private fun TokenCard(c: AppContainer, hasToken: Boolean, onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    SectionCard(stringResource(R.string.hf_account)) {
        Text(stringResource(if (hasToken) R.string.hf_token_saved else R.string.hf_token_explain), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = token, onValueChange = { token = it.trim() },
            label = { Text(stringResource(R.string.hf_token)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = token.startsWith("hf_") && !busy, onClick = {
                scope.launch {
                    busy = true
                    val r = withContext(Dispatchers.IO) { runCatching { c.hfApi.whoAmI(token) } }
                    r.onSuccess { name ->
                        c.settings.setHfToken(token); token = ""
                        onMessage(res.getString(R.string.hf_token_ok, name))
                    }.onFailure { onMessage(res.getString(R.string.hf_token_bad, it.message ?: "")) }
                    busy = false
                }
            }) { Text(stringResource(R.string.verify_save)) }
            if (hasToken) OutlinedButton(onClick = { scope.launch { c.settings.setHfToken(null) } }) {
                Text(stringResource(R.string.remove))
            }
            TextButton(onClick = {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://huggingface.co/settings/tokens".toUri()))
            }) { Text(stringResource(R.string.get_token)) }
        }
    }
}


@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CatalogCard(
    c: AppContainer, spec: ModelSpec, installed: InstalledModel?, activeId: String?, ramGb: Double,
    wifiOnly: Boolean, hasToken: Boolean, onMessage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val state by c.models.downloadState(spec).collectAsState(initial = DownloadState.Idle)
    var confirmDelete by remember { mutableStateOf(false) }
    var askTerms by remember { mutableStateOf(false) }
    // Medical models: the user accepts Google's HAI-DEF terms in the app before every first download.
    val begin: () -> Unit = {
        if (spec.gated && !hasToken) onMessage(res.getString(R.string.need_token))
        else if (spec.termsUrl != null) askTerms = true
        else c.models.startDownload(spec, wifiOnly)?.let(onMessage)
    }
    SectionCard(spec.displayName) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge(if (spec.medical) stringResource(R.string.badge_medical) else stringResource(R.string.badge_general),
                if (spec.medical) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer)
            if (spec.gated) Badge(stringResource(R.string.badge_gated))
            else if (spec.medical) Badge(stringResource(R.string.badge_free), MaterialTheme.colorScheme.secondaryContainer)
            if (spec.experimental) Badge(stringResource(R.string.badge_experimental), MaterialTheme.colorScheme.errorContainer)
            spec.requiredSoc?.let { Badge("NPU · $it") }
            spec.modalities.forEach { Badge(it.name.lowercase()) }
        }
        KeyValue(stringResource(R.string.download_size), formatBytes(spec.sizeBytes))
        KeyValue(stringResource(R.string.format), spec.format)
        KeyValue(stringResource(R.string.ram_needed), stringResource(R.string.ram_phone, spec.minPhoneGb, spec.recommendedPhoneGb))
        KeyValue(stringResource(R.string.source), spec.repo)
        spec.mirrorOf?.let { KeyValue(stringResource(R.string.mirror_of), it) }
        val compat = when {
            ramGb < spec.minRamGb -> stringResource(R.string.compat_no, ramGb)
            ramGb < spec.recommendedRamGb -> stringResource(R.string.compat_maybe)
            else -> stringResource(R.string.compat_yes)
        }
        Text(compat, style = MaterialTheme.typography.bodySmall,
            color = if (ramGb < spec.minRamGb) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (spec.notes.isNotBlank()) Text(spec.notes, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        spec.warning?.let { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

        if (installed != null) {
            KeyValue(stringResource(R.string.integrity), when (installed.meta.integrity) {
                "verified" -> stringResource(R.string.integrity_verified)
                "size-only" -> stringResource(R.string.integrity_size)
                else -> stringResource(R.string.integrity_imported)
            })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activeId == installed.id) Badge(stringResource(R.string.active), MaterialTheme.colorScheme.primaryContainer)
                else Button(onClick = { scope.launch { activate(c, installed.id) } }) { Text(stringResource(R.string.use_model)) }
                OutlinedButton(onClick = {
                    scope.launch {
                        activate(c, installed.id)
                        when (val r = ModelLoader.ensureLoaded(c)) {
                            LoadResult.Ok -> onMessage(res.getString(R.string.model_loaded))
                            is LoadResult.LowRam -> onMessage(res.getString(R.string.low_ram_body, r.haveGb, r.needGb))
                            is LoadResult.Failed -> onMessage(r.message)
                            is LoadResult.WrongChip -> onMessage(res.getString(R.string.wrong_chip_body, r.required, r.have))
                            LoadResult.NoModel -> {}
                        }
                    }
                }) { Text(stringResource(R.string.load_now)) }
                OutlinedButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.delete)) }
            }
        } else {
            when (val s = state) {
                is DownloadState.Running -> {
                    LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        if (s.phase == "verify") stringResource(R.string.verifying, (s.fraction * 100).toInt())
                        else "%d%% · %s / %s · %s/s · %s".format(
                            (s.fraction * 100).toInt(), formatBytes(s.downloaded), formatBytes(s.total),
                            formatBytes(s.bytesPerSec), eta(s.etaSeconds)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = { c.models.pauseDownload(spec) }) { Text(stringResource(R.string.pause)) }
                }
                is DownloadState.Queued -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(if (wifiOnly) R.string.waiting_wifi else R.string.waiting_network), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { c.models.pauseDownload(spec) }) { Text(stringResource(R.string.pause)) }
                }
                is DownloadState.Paused -> {
                    LinearProgressIndicator(progress = { s.partBytes.toFloat() / spec.sizeBytes }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.paused_at, formatBytes(s.partBytes)), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { c.models.startDownload(spec, wifiOnly)?.let(onMessage) }) { Text(stringResource(R.string.resume)) }
                        OutlinedButton(onClick = { c.models.cancelAndDiscard(spec) }) { Text(stringResource(R.string.cancel)) }
                    }
                }
                is DownloadState.Failed -> {
                    Text(s.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { c.models.startDownload(spec, wifiOnly)?.let(onMessage) }) {
                            Text(stringResource(if (s.partBytes > 0) R.string.resume else R.string.retry))
                        }
                        if (s.gated) TextButton(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, spec.pageUrl.toUri()))
                        }) { Text(stringResource(R.string.open_licence)) }
                    }
                }
                DownloadState.Idle -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = begin) { Text(stringResource(R.string.download)) }
                    if (spec.gated) TextButton(onClick = {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, spec.pageUrl.toUri()))
                    }) { Text(stringResource(R.string.open_licence)) }
                }
            }
        }
    }
    if (askTerms) AlertDialog(
        onDismissRequest = { askTerms = false },
        title = { Text(stringResource(R.string.terms_title)) },
        text = { Text(stringResource(R.string.terms_body)) },
        confirmButton = { TextButton(onClick = {
            askTerms = false
            c.models.startDownload(spec, wifiOnly)?.let(onMessage)
        }) { Text(stringResource(R.string.terms_agree)) } },
        dismissButton = { Row {
            TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, spec.termsUrl!!.toUri())) }) {
                Text(stringResource(R.string.terms_read))
            }
            TextButton(onClick = { askTerms = false }) { Text(stringResource(R.string.cancel)) }
        } },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.delete_model_q)) },
        text = { Text(stringResource(R.string.delete_model_body, formatBytes(spec.sizeBytes))) },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            scope.launch {
                if (c.engine.ready?.model?.id == spec.id) c.engine.unload()
                c.models.delete(spec.id)
            }
        }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ImportedCard(c: AppContainer, m: InstalledModel, activeId: String?, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    SectionCard(m.meta.displayName) {
        KeyValue(stringResource(R.string.download_size), formatBytes(m.meta.sizeBytes))
        KeyValue(stringResource(R.string.source), m.meta.source)
        Text(stringResource(R.string.imported_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (activeId == m.id) Badge(stringResource(R.string.active), MaterialTheme.colorScheme.primaryContainer)
            else Button(onClick = { scope.launch { activate(c, m.id) } }) { Text(stringResource(R.string.use_model)) }
            OutlinedButton(onClick = {
                scope.launch {
                    if (c.engine.ready?.model?.id == m.id) c.engine.unload()
                    c.models.delete(m.id)
                }
            }) { Text(stringResource(R.string.delete)) }
        }
    }
}

private suspend fun activate(c: AppContainer, id: String) {
    c.settings.update { it.copy(activeModelId = id) }
    if (c.engine.ready?.model?.id != id) c.engine.unload()
}

private fun eta(sec: Long): String = when {
    sec < 0 -> "--"
    sec < 60 -> "${sec}s left"
    sec < 3600 -> "${sec / 60}m ${sec % 60}s left"
    else -> "${sec / 3600}h ${(sec % 3600) / 60}m left"
}
