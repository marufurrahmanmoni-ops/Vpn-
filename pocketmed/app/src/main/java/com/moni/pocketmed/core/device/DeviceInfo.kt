package com.moni.pocketmed.core.device

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.StatFs
import java.io.File

data class DeviceSnapshot(
    val manufacturer: String,
    val model: String,
    val soc: String,
    val androidRelease: String,
    val sdkInt: Int,
    val abis: List<String>,
    val cpuCores: Int,
    /** Physical RAM as reported by the kernel. Swap / "virtual RAM" is NOT included. */
    val totalRamBytes: Long,
    val availRamBytes: Long,
    val lowMemory: Boolean,
    val freeStorageBytes: Long,
    val totalStorageBytes: Long,
    val appPssBytes: Long,
    val batteryPercent: Int?,
    val charging: Boolean,
    val thermalStatus: Int,
    val openClPresent: Boolean,
) {
    val isArm64: Boolean get() = abis.any { it == "arm64-v8a" }
    val totalRamGb: Double get() = totalRamBytes / GB
    val tier: RamTier get() = when {
        // The kernel reserves some memory, so an "8 GB" phone reports ~7.3 GB.
        totalRamBytes >= 14.5 * GB -> RamTier.HIGH
        totalRamBytes >= 10.5 * GB -> RamTier.STANDARD
        totalRamBytes >= 7.0 * GB -> RamTier.EXPERIMENTAL
        else -> RamTier.UNSUPPORTED
    }
    val isGoogleTensorG6: Boolean get() = soc.contains("Tensor G6", ignoreCase = true) ||
        soc.equals("Tensor G6", true) || (manufacturer.equals("Google", true) && soc.contains("G6"))

    companion object { const val GB = 1024.0 * 1024 * 1024 }
}

enum class RamTier { UNSUPPORTED, EXPERIMENTAL, STANDARD, HIGH }

object DeviceInfo {

    fun snapshot(context: Context): DeviceSnapshot {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(context.filesDir.absolutePath)
        val pm = context.getSystemService(PowerManager::class.java)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val pss = runCatching {
            val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            info.totalPss.toLong() * 1024
        }.getOrDefault(0L)
        val soc = if (Build.VERSION.SDK_INT >= 31) {
            listOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL).filter { it.isNotBlank() && it != Build.UNKNOWN }
                .joinToString(" ").ifBlank { Build.HARDWARE }
        } else Build.HARDWARE
        return DeviceSnapshot(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            soc = soc,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(),
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamBytes = mi.totalMem,
            availRamBytes = mi.availMem,
            lowMemory = mi.lowMemory,
            freeStorageBytes = stat.availableBytes,
            totalStorageBytes = stat.totalBytes,
            appPssBytes = pss,
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = plugged,
            thermalStatus = pm.currentThermalStatus,
            openClPresent = openClPresent(),
        )
    }

    fun freeBytes(dir: File): Long = StatFs(dir.absolutePath).availableBytes

    /** The GPU backend needs a vendor OpenCL driver; its presence is a hint, not a guarantee. */
    private fun openClPresent(): Boolean = listOf(
        "/vendor/lib64/libOpenCL.so", "/system/vendor/lib64/libOpenCL.so", "/system/lib64/libOpenCL.so",
        "/vendor/lib64/egl/libGLES_mali.so",
    ).any { File(it).exists() }

    fun thermalLabel(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "Normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "Light"
        PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
        else -> "Unknown"
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (v >= 100) "%.0f %s".format(v, units[i]) else "%.1f %s".format(v, units[i])
}
