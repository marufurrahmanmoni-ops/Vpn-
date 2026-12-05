package com.moni.pocketmed.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.core.device.DeviceInfo
import com.moni.pocketmed.core.device.DeviceSnapshot
import com.moni.pocketmed.core.device.RamTier
import com.moni.pocketmed.core.device.formatBytes
import com.moni.pocketmed.ui.components.KeyValue
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard

@Composable
fun DeviceCheckScreen(c: AppContainer, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val d = remember { DeviceInfo.snapshot(ctx) }
    ScreenScaffold(stringResource(R.string.device_check), onBack) { DeviceSummary(d) }
}

@Composable
fun DeviceSummary(d: DeviceSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.verdict)) {
            val (text, bad) = when {
                !d.isArm64 -> stringResource(R.string.verdict_not_arm64) to true
                d.tier == RamTier.UNSUPPORTED -> stringResource(R.string.verdict_low_ram) to true
                d.tier == RamTier.EXPERIMENTAL -> stringResource(R.string.verdict_experimental) to false
                d.tier == RamTier.STANDARD -> stringResource(R.string.verdict_standard) to false
                else -> stringResource(R.string.verdict_high) to false
            }
            Text(text, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.targets_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SectionCard(stringResource(R.string.hardware)) {
            KeyValue(stringResource(R.string.device), "${d.manufacturer} ${d.model}")
            KeyValue(stringResource(R.string.chipset), d.soc)
            KeyValue("Android", "${d.androidRelease} (API ${d.sdkInt})")
            KeyValue("ABI", d.abis.joinToString())
            KeyValue(stringResource(R.string.cpu_cores), d.cpuCores.toString())
            KeyValue(stringResource(R.string.ram_physical), "%.1f GB".format(d.totalRamGb))
            KeyValue(stringResource(R.string.ram_available), formatBytes(d.availRamBytes))
            KeyValue(stringResource(R.string.free_storage), "${formatBytes(d.freeStorageBytes)} / ${formatBytes(d.totalStorageBytes)}")
            KeyValue(stringResource(R.string.gpu_driver), stringResource(if (d.openClPresent) R.string.opencl_found else R.string.opencl_not_found))
            KeyValue(stringResource(R.string.thermal), DeviceInfo.thermalLabel(d.thermalStatus))
            Text(stringResource(R.string.virtual_ram_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
