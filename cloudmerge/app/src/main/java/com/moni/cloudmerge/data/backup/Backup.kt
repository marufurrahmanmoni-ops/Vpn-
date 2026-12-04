package com.moni.cloudmerge.data.backup

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.db.BackupDao
import com.moni.cloudmerge.data.db.BackupFolderEntity
import com.moni.cloudmerge.data.db.BackupRecordEntity
import com.moni.cloudmerge.data.db.BackupRunEntity
import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileKind
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.transfer.TransferOperation
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Pure decision: which scanned files still need a backup (incremental + duplicate prevention). */
object BackupPlanner {
    fun include(folder: BackupFolderEntity, item: FileItem): Boolean = when (item.kind) {
        FileKind.IMAGE -> folder.includeImages
        FileKind.VIDEO -> folder.includeVideos
        FileKind.PDF, FileKind.DOCUMENT, FileKind.SPREADSHEET, FileKind.PRESENTATION, FileKind.TEXT -> folder.includeDocuments
        else -> folder.includeOther
    }

    /** A file is new or changed when no record matches its size AND modification time. */
    fun needsBackup(record: BackupRecordEntity?, size: Long, modified: Long): Boolean =
        record == null || record.size != size || record.lastModified != modified
}

@Singleton
class BackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: BackupDao,
    private val settings: SettingsRepository,
    private val local: LocalFileRepository,
) {
    val folders = dao.observeFolders()
    val runs = dao.observeRuns()

    suspend fun addFolder(treeUri: String, label: String, destPath: String): Long {
        local.persistAccess(android.net.Uri.parse(treeUri))
        return dao.insertFolder(BackupFolderEntity(treeUri = treeUri, label = label, destUnifiedPath = destPath, destAccountId = null))
    }

    suspend fun updateFolder(f: BackupFolderEntity) = dao.updateFolder(f)
    suspend fun removeFolder(id: Long) { dao.deleteRecords(id); dao.deleteFolder(id) }

    /** (Re)schedules periodic backup according to settings; cancels it when disabled. */
    suspend fun reschedule(s: AppSettings? = null) {
        val cfg = s ?: settings.current()
        val wm = WorkManager.getInstance(context)
        if (!cfg.backupEnabled) { wm.cancelUniqueWork(PERIODIC); return }
        val request = PeriodicWorkRequestBuilder<BackupWorker>(cfg.backupIntervalHours.coerceIn(1, 168).toLong(), TimeUnit.HOURS)
            .setConstraints(constraints(cfg))
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    suspend fun runNow() {
        val request = OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(constraints(settings.current())).build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, request)
    }

    private fun constraints(cfg: AppSettings) = Constraints.Builder()
        .setRequiredNetworkType(if (cfg.backupWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(cfg.backupChargingOnly)
        .setRequiresBatteryNotLow(true)
        .build()

    companion object {
        const val PERIODIC = "cloudmerge-backup"
        const val ONE_SHOT = "cloudmerge-backup-now"
    }
}

/** Marks backup records as done when their transfer completes. */
@Singleton
class BackupCompletion @Inject constructor(private val dao: BackupDao, private val transfers: TransferDao) {
    suspend fun onTransferCompleted(transferId: Long) {
        val t = transfers.get(transferId) ?: return
        if (t.origin != "BACKUP") return
        val fileId = t.resultRef ?: return
        dao.completeRecord(transferId, fileId, t.destAccountId ?: return)
    }
}

/**
 * One-way, incremental backup of the selected local folders to the unified drive. Deletions on the
 * phone are never propagated to Drive (the setting is shown, but this worker only ever adds files).
 */
@HiltWorker
class BackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: BackupDao,
    private val local: LocalFileRepository,
    private val transfers: TransferRepository,
    private val settings: SettingsRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val cfg = settings.settings.first()
        for (folder in dao.enabledFolders()) {
            val started = System.currentTimeMillis()
            var scanned = 0; var queued = 0; var skipped = 0
            val error = runCatching {
                val records = dao.records(folder.id).associateBy { it.documentUri }
                val files = local.walk(folder.treeUri, local.rootDocumentUri(folder.treeUri))
                for ((path, item) in files) {
                    scanned++
                    if (!BackupPlanner.include(folder, item)) { skipped++; continue }
                    val src = item.source as FileSource.Local
                    val record = records[src.documentUri]
                    if (!BackupPlanner.needsBackup(record, item.size, item.modifiedTime)) { skipped++; continue }
                    val dir = path.substringBeforeLast('/', "")
                    val dest = Location.Unified((folder.destUnifiedPath.split('/') + dir.split('/')).filter { it.isNotEmpty() })
                    val transferId = transfers.enqueue(listOf(item), dest, TransferOperation.COPY, manualAccountId = folder.destAccountId, origin = "BACKUP", startQueue = false).firstOrNull()
                    dao.upsertRecord(BackupRecordEntity(folder.id, src.documentUri, path, item.size, item.modifiedTime, null, null, transferId, System.currentTimeMillis()))
                    queued++
                }
            }.exceptionOrNull()
            error?.let { SafeLog.w("backup of folder ${folder.id} failed", it) }
            dao.insertRun(BackupRunEntity(folderId = folder.id, startedAt = started, finishedAt = System.currentTimeMillis(), scanned = scanned, queued = queued, skipped = skipped, error = error?.message))
            dao.updateFolder(folder.copy(lastRunAt = started, lastResult = error?.message ?: "$queued new, $skipped up to date"))
        }
        transfers.startQueue()
        if (cfg.backupPropagateDeletes) SafeLog.d("delete propagation requested but disabled by design in this version")
        return Result.success()
    }
}
