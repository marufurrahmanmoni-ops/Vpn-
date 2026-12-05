package com.moni.pocketmed.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.moni.pocketmed.core.device.DeviceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class ModelMeta(
    val id: String,
    val displayName: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String? = null,
    /** "verified" (SHA-256 matched the Hub), "size-only" (no hash published/available), "imported". */
    val integrity: String,
    val source: String,
    val installedAt: Long,
    val modalities: List<String>,
    val medical: Boolean,
)

data class InstalledModel(val meta: ModelMeta, val file: File) {
    val id get() = meta.id
    val modalities: Set<Modality> get() = meta.modalities.mapNotNull { m -> Modality.entries.firstOrNull { it.name == m } }.toSet()
    val spec: ModelSpec? get() = ModelCatalog.byId(meta.id)
}

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Queued(val partBytes: Long) : DownloadState
    data class Running(val downloaded: Long, val total: Long, val bytesPerSec: Long, val phase: String) : DownloadState {
        val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
        val etaSeconds: Long get() = if (bytesPerSec > 0) (total - downloaded) / bytesPerSec else -1
    }
    data class Paused(val partBytes: Long) : DownloadState
    data class Failed(val message: String, val gated: Boolean, val partBytes: Long) : DownloadState
}

class ModelRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val workManager get() = WorkManager.getInstance(context)

    private val _installed = MutableStateFlow(scanInstalled())
    val installed: StateFlow<List<InstalledModel>> = _installed

    fun refresh() { _installed.value = scanInstalled() }

    fun partFile(spec: ModelSpec) = File(modelsDir, spec.fileName + ".part")
    fun finalFile(spec: ModelSpec) = File(modelsDir, spec.fileName)
    private fun metaFile(id: String) = File(modelsDir, "$id.json")

    private fun scanInstalled(): List<InstalledModel> =
        modelsDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { mf ->
            runCatching {
                val meta = json.decodeFromString(ModelMeta.serializer(), mf.readText())
                val file = File(modelsDir, meta.fileName)
                if (file.exists() && file.length() == meta.sizeBytes) InstalledModel(meta, file) else null
            }.getOrNull()
        }.sortedBy { it.meta.displayName }

    fun get(id: String?): InstalledModel? = id?.let { i -> _installed.value.firstOrNull { it.id == i } }

    fun writeMeta(meta: ModelMeta) {
        metaFile(meta.id).writeText(json.encodeToString(ModelMeta.serializer(), meta))
        refresh()
    }

    // ---- Downloads -------------------------------------------------------------------------------

    private fun workName(id: String) = "model-download-$id"

    fun downloadState(spec: ModelSpec): Flow<DownloadState> =
        workManager.getWorkInfosForUniqueWorkFlow(workName(spec.id)).map { infos ->
            val info = infos.lastOrNull()
            val part = partFile(spec).let { if (it.exists()) it.length() else 0L }
            when (info?.state) {
                null -> if (part > 0) DownloadState.Paused(part) else DownloadState.Idle
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                    val err = info.progress.getString(DownloadWorker.KEY_ERROR)
                    if (err != null) DownloadState.Failed("$err — retrying automatically", false, part)
                    else DownloadState.Queued(part)
                }
                WorkInfo.State.RUNNING -> DownloadState.Running(
                    downloaded = info.progress.getLong(DownloadWorker.KEY_DONE, part),
                    total = info.progress.getLong(DownloadWorker.KEY_TOTAL, spec.sizeBytes),
                    bytesPerSec = info.progress.getLong(DownloadWorker.KEY_SPEED, 0),
                    phase = info.progress.getString(DownloadWorker.KEY_PHASE) ?: DownloadWorker.PHASE_DOWNLOAD,
                )
                WorkInfo.State.FAILED -> DownloadState.Failed(
                    info.outputData.getString(DownloadWorker.KEY_ERROR) ?: "Download failed",
                    info.outputData.getBoolean(DownloadWorker.KEY_GATED, false), part,
                )
                WorkInfo.State.CANCELLED -> if (part > 0) DownloadState.Paused(part) else DownloadState.Idle
                WorkInfo.State.SUCCEEDED -> DownloadState.Idle
            }
        }

    /** Checks free space before queuing. Returns an error message, or null when queued. */
    fun startDownload(spec: ModelSpec, wifiOnly: Boolean): String? {
        val remaining = spec.sizeBytes - partFile(spec).let { if (it.exists()) it.length() else 0L }
        val free = DeviceInfo.freeBytes(modelsDir)
        if (free < remaining + SAFETY_MARGIN) {
            return "Not enough storage: needs %.1f GB free, %.1f GB available."
                .format((remaining + SAFETY_MARGIN) / 1e9, free / 1e9)
        }
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_MODEL_ID to spec.id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("model-download")
            .build()
        workManager.enqueueUniqueWork(workName(spec.id), ExistingWorkPolicy.KEEP, req)
        return null
    }

    /** Stops the transfer; the partial file stays so the download resumes where it left off. */
    fun pauseDownload(spec: ModelSpec) { workManager.cancelUniqueWork(workName(spec.id)) }

    fun cancelAndDiscard(spec: ModelSpec) {
        workManager.cancelUniqueWork(workName(spec.id))
        partFile(spec).delete()
    }

    fun delete(id: String) {
        val meta = get(id)?.meta
        ModelCatalog.byId(id)?.let { cancelAndDiscard(it); finalFile(it).delete() }
        meta?.let { File(modelsDir, it.fileName).delete() }
        metaFile(id).delete()
        refresh()
    }

    // ---- Import -----------------------------------------------------------------------------------

    /** Copies a user-picked .litertlm file into private storage. */
    suspend fun import(uri: Uri, onProgress: (Long, Long) -> Unit): InstalledModel = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = "imported.litertlm"
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: name
                size = if (c.isNull(1)) -1 else c.getLong(1)
            }
        }
        if (!name.endsWith(".litertlm", ignoreCase = true)) {
            throw IOException("Only LiteRT-LM model files (.litertlm) can be imported.")
        }
        if (size > 0 && DeviceInfo.freeBytes(modelsDir) < size + SAFETY_MARGIN) {
            throw IOException("Not enough storage to import this model.")
        }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val catalog = ModelCatalog.all.firstOrNull { it.fileName == name }
        val id = catalog?.id ?: ("imported-" + safe.removeSuffix(".litertlm").lowercase())
        val dest = File(modelsDir, catalog?.fileName ?: "imported_$safe")
        val tmp = File(dest.path + ".importing")
        cr.openInputStream(uri)?.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1024 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onProgress(done, size)
                }
            }
        } ?: throw IOException("Cannot open the selected file.")
        checkLiteRtLmHeader(tmp)
        if (!tmp.renameTo(dest)) throw IOException("Could not store the model file.")
        val sha = if (catalog != null) FileHash.sha256(dest) else null
        writeMeta(
            ModelMeta(
                id = id,
                displayName = catalog?.displayName ?: name.removeSuffix(".litertlm"),
                fileName = dest.name,
                sizeBytes = dest.length(),
                sha256 = sha,
                integrity = "imported",
                source = "Imported from device storage",
                installedAt = System.currentTimeMillis(),
                // Unknown files: assume text only; image/audio are enabled only for catalog models.
                modalities = (catalog?.modalities ?: setOf(Modality.TEXT)).map { it.name },
                medical = catalog?.medical ?: false,
            )
        )
        get(id)!!
    }

    companion object {
        const val SAFETY_MARGIN = 512L * 1024 * 1024

        /** .litertlm files start with the ASCII magic "LITERTLM". Rejects obviously wrong files early. */
        fun checkLiteRtLmHeader(f: File) {
            val head = ByteArray(8)
            val n = f.inputStream().use { it.read(head) }
            if (n < 8 || String(head, Charsets.US_ASCII) != "LITERTLM") {
                f.delete()
                throw IOException("This file is not a LiteRT-LM model (.litertlm header missing).")
            }
        }
    }
}
