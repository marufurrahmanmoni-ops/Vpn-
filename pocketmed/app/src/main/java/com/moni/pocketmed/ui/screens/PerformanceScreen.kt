package com.moni.pocketmed.ui.screens

import android.os.Process
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.core.device.DeviceInfo
import com.moni.pocketmed.core.device.formatBytes
import com.moni.pocketmed.inference.EngineState
import com.moni.pocketmed.ui.components.KeyValue
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard
import kotlinx.coroutines.delay

/** Only measured values are shown; anything Android does not expose is labelled "not available". */
@Composable
fun PerformanceScreen(c: AppContainer, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var snap by remember { mutableStateOf(DeviceInfo.snapshot(ctx)) }
    var cpu by remember { mutableStateOf<Double?>(null) }
    val engine by c.engine.state.collectAsState()
    val stats by c.engine.lastStats.collectAsState()
    val installed by c.models.installed.collectAsState()
    val na = stringResource(R.string.not_available)

    LaunchedEffect(Unit) {
        var lastCpu = Process.getElapsedCpuTime()
        var lastWall = SystemClock.elapsedRealtime()
        while (true) {
            delay(2000)
            val nowCpu = Process.getElapsedCpuTime()
            val nowWall = SystemClock.elapsedRealtime()
            val cores = Runtime.getRuntime().availableProcessors()
            cpu = (nowCpu - lastCpu).toDouble() / ((nowWall - lastWall).coerceAtLeast(1) * cores) * 100
            lastCpu = nowCpu; lastWall = nowWall
            snap = DeviceInfo.snapshot(ctx)
        }
    }

    ScreenScaffold(stringResource(R.string.performance), onBack) {
        SectionCard(stringResource(R.string.model)) {
            val r = engine as? EngineState.Ready
            KeyValue(stringResource(R.string.loaded_model), r?.model?.meta?.displayName ?: stringResource(R.string.model_not_loaded))
            KeyValue(stringResource(R.string.model_size), r?.let { formatBytes(it.model.meta.sizeBytes) } ?: na)
            KeyValue(stringResource(R.string.format), r?.model?.spec?.format ?: na)
            KeyValue(stringResource(R.string.integrity), r?.model?.meta?.integrity ?: na)
            KeyValue(stringResource(R.string.backend), r?.let { it.backend + (it.visionBackend?.let { v -> " · vision $v" } ?: "") + (it.audioBackend?.let { a -> " · audio $a" } ?: "") } ?: na)
            KeyValue(stringResource(R.string.context_window), r?.let { "${it.maxTokens} tokens" } ?: na)
            KeyValue(stringResource(R.string.load_time), r?.let { "%.1f s".format(it.initMs / 1000.0) } ?: na)
            KeyValue(stringResource(R.string.installed_models), installed.size.toString())
        }
        SectionCard(stringResource(R.string.last_generation)) {
            val s = stats
            if (s == null) Text(stringResource(R.string.no_generation_yet), style = MaterialTheme.typography.bodyMedium)
            else {
                KeyValue(stringResource(R.string.ttft), if (s.timeToFirstTokenMs >= 0) "%.2f s".format(s.timeToFirstTokenMs / 1000.0) else na)
                KeyValue(stringResource(R.string.total_time), "%.1f s".format(s.totalMs / 1000.0))
                KeyValue(stringResource(R.string.decode_speed), s.decodeTokensPerSec?.let { "%.1f tokens/s".format(it) } ?: na)
                KeyValue(stringResource(R.string.prefill_speed), s.prefillTokensPerSec?.let { "%.0f tokens/s".format(it) } ?: na)
                KeyValue(stringResource(R.string.decode_tokens), s.decodeTokens?.toString() ?: na)
                KeyValue(stringResource(R.string.context_used), s.contextTokensUsed?.let { "$it / ${s.contextTokensMax}" } ?: na)
            }
        }
        SectionCard(stringResource(R.string.system)) {
            KeyValue(stringResource(R.string.app_cpu), cpu?.let { "%.0f %%".format(it) } ?: "…")
            KeyValue(stringResource(R.string.app_memory), formatBytes(snap.appPssBytes))
            KeyValue(stringResource(R.string.ram_available), "${formatBytes(snap.availRamBytes)} / %.1f GB".format(snap.totalRamGb))
            KeyValue(stringResource(R.string.model_storage), formatBytes(c.models.modelsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }))
            KeyValue(stringResource(R.string.free_storage), formatBytes(snap.freeStorageBytes))
            KeyValue(stringResource(R.string.battery), snap.batteryPercent?.let { "$it %" + if (snap.charging) " (charging)" else "" } ?: na)
            KeyValue(stringResource(R.string.thermal), DeviceInfo.thermalLabel(snap.thermalStatus))
            Text(stringResource(R.string.perf_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
