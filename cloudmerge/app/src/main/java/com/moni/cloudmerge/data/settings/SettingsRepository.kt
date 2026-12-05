package com.moni.cloudmerge.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.moni.cloudmerge.domain.allocation.AllocationPolicy
import com.moni.cloudmerge.domain.allocation.TypeRule
import com.moni.cloudmerge.domain.model.SortOrder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK, AMOLED }

@Serializable
enum class NetworkPolicy { ANY, WIFI_ONLY }

/** Every user preference. Serialized as one JSON document (also used for export/import). */
@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val language: String = "",                       // "" = system, "en", "bn"
    val allocationPolicy: AllocationPolicy = AllocationPolicy.MOST_FREE,
    val reserveMb: Long = 512,                        // kept free in every account
    val typeRules: List<TypeRule> = emptyList(),
    val transferConcurrency: Int = 2,
    val network: NetworkPolicy = NetworkPolicy.ANY,
    val speedLimitKbps: Long = 0,                     // 0 = unlimited
    val uploadChunkMb: Int = 8,                       // resumable upload chunk (multiple of 256 KiB)
    val serverSideCrossAccountCopy: Boolean = true,   // temporarily share the file with the target account
    val verifyMoves: Boolean = true,                  // always on for moves; kept for display
    val moveDeletesToTrash: Boolean = true,           // moved originals go to Drive trash (recoverable)
    val chunkingEnabled: Boolean = false,             // optional large-file chunking
    val chunkSizeMb: Int = 1024,
    val encryptUploads: Boolean = false,              // optional client-side AES-256-GCM
    val showHidden: Boolean = false,
    val gridView: Boolean = false,
    val sort: SortOrder = SortOrder(),
    val backupEnabled: Boolean = false,
    val backupWifiOnly: Boolean = true,
    val backupChargingOnly: Boolean = false,
    val backupIntervalHours: Int = 12,
    val backupPropagateDeletes: Boolean = false,      // never by default
    val appLock: Boolean = false,
    val lockTimeoutSeconds: Int = 30,
    val notifyTransfers: Boolean = true,
    val onboardingDone: Boolean = false,
    val filesAppEnabled: Boolean = true,              // show CloudMerge in the system Files app (hidden while app lock is on)
    val webdavPort: Int = 8080,
    val webdavReadOnly: Boolean = false,
    // Automatic photo backup (like Google Photos "Backup")
    val photoBackupEnabled: Boolean = false,
    val photoBackupDrive: Boolean = true,              // to the Unified Drive
    val photoBackupDriveFolder: String = "Photos",     // <folder>/<year>/<month>
    val photoBackupPhotosAccount: String? = null,      // also to this account's Google Photos library
    val photoBackupVideos: Boolean = true,
    val photoBackupWifiOnly: Boolean = true,
    val photoBackupChargingOnly: Boolean = false,
    val photoBackupBuckets: Set<String> = emptySet(),  // empty = every album on the phone
    val photoBackupSince: Long = 0,                    // 0 = include photos already on the phone
) {
    val reserveBytes: Long get() = reserveMb.coerceAtLeast(0) * 1024 * 1024
    val uploadChunkBytes: Int get() = (uploadChunkMb.coerceIn(1, 64) * 4) * 256 * 1024
    val chunkSizeBytes: Long get() = chunkSizeMb.coerceIn(64, 10_240).toLong() * 1024 * 1024
    val speedLimitBytes: Long get() = speedLimitKbps.coerceAtLeast(0) * 1024
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val key = stringPreferencesKey("settings_json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        prefs[key]?.let { runCatching { json.decodeFromString(AppSettings.serializer(), it) }.getOrNull() } ?: AppSettings()
    }

    suspend fun current(): AppSettings = settings.first()

    /** Synchronous read for app start-up (a small local file); prefer [settings] elsewhere. */
    fun currentBlocking(): AppSettings = kotlinx.coroutines.runBlocking { current() }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val now = prefs[key]?.let { runCatching { json.decodeFromString(AppSettings.serializer(), it) }.getOrNull() } ?: AppSettings()
            prefs[key] = json.encodeToString(AppSettings.serializer(), transform(now))
        }
    }

    fun export(s: AppSettings): String = json.encodeToString(AppSettings.serializer(), s)
    fun parse(text: String): AppSettings = json.decodeFromString(AppSettings.serializer(), text)
}
