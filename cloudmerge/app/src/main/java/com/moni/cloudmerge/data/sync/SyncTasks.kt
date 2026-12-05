package com.moni.cloudmerge.data.sync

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
import androidx.work.workDataOf
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.db.SyncDao
import com.moni.cloudmerge.data.db.SyncRunEntity
import com.moni.cloudmerge.data.db.SyncStateEntity
import com.moni.cloudmerge.data.db.SyncTaskEntity
import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.repo.APP_PROP_CHUNK
import com.moni.cloudmerge.data.repo.APP_PROP_ENCRYPTED
import com.moni.cloudmerge.data.repo.APP_PROP_MANIFEST
import com.moni.cloudmerge.data.repo.CHUNK_FOLDER
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.repo.toItem
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.model.MimeKinds
import com.moni.cloudmerge.domain.sync.Baseline
import com.moni.cloudmerge.domain.sync.LocalEntry
import com.moni.cloudmerge.domain.sync.RemoteEntry
import com.moni.cloudmerge.domain.sync.SyncAction
import com.moni.cloudmerge.domain.sync.SyncDirection
import com.moni.cloudmerge.domain.sync.SyncMode
import com.moni.cloudmerge.domain.sync.SyncPlanner
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.domain.transfer.TransferStatus
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Sync tasks: a phone folder and a Drive folder kept in step on a schedule.
 *
 * Safety rules:
 * - Nothing is deleted unless the task has "delete" switched on. Drive files go to Drive trash.
 * - A changed file is replaced only after the new copy has been transferred and verified (MD5)
 *   by the normal transfer engine; the old version is then removed.
 * - If a file changed on both sides, nothing is touched and the run reports a conflict.
 * - Google Docs/Sheets/Slides, encrypted and chunked CloudMerge files are skipped: their Drive
 *   name and phone name differ, so they cannot be compared.
 */
@Singleton
class SyncRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: SyncDao,
    private val transferDao: TransferDao,
    private val local: LocalFileRepository,
    private val cloud: CloudFileRepository,
    private val drive: DriveApi,
    private val transfers: TransferRepository,
) {
    val tasks = dao.observeTasks()
    val runs = dao.observeRuns()
    private val locks = ConcurrentHashMap<Long, Mutex>()

    suspend fun add(task: SyncTaskEntity): Long {
        local.persistAccess(android.net.Uri.parse(task.localTreeUri))
        val id = dao.insertTask(task.copy(id = 0, createdAt = System.currentTimeMillis()))
        schedule(task.copy(id = id))
        return id
    }

    suspend fun update(task: SyncTaskEntity) {
        dao.updateTask(task)
        schedule(task)
    }

    suspend fun delete(task: SyncTaskEntity) {
        WorkManager.getInstance(context).cancelUniqueWork(periodicName(task.id))
        dao.deleteStates(task.id); dao.deleteRuns(task.id); dao.deleteTask(task.id)
    }

    fun schedule(task: SyncTaskEntity) {
        val wm = WorkManager.getInstance(context)
        if (!task.enabled || task.intervalMinutes <= 0) { wm.cancelUniqueWork(periodicName(task.id)); return }
        val request = PeriodicWorkRequestBuilder<SyncWorker>(task.intervalMinutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .setConstraints(constraints(task))
            .setInputData(workDataOf(SyncWorker.KEY_TASK to task.id))
            .addTag(SyncWorker.TAG)
            .build()
        wm.enqueueUniquePeriodicWork(periodicName(task.id), ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun runNow(task: SyncTaskEntity) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (task.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .setInputData(workDataOf(SyncWorker.KEY_TASK to task.id))
            .addTag(SyncWorker.TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("cloudmerge-sync-now-${task.id}", ExistingWorkPolicy.KEEP, request)
    }

    private fun constraints(task: SyncTaskEntity) = Constraints.Builder()
        .setRequiredNetworkType(if (task.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(task.chargingOnly)
        .setRequiresBatteryNotLow(true)
        .build()

    /** Scans both sides, plans and queues the work. Transfers then run in the normal transfer queue. */
    suspend fun run(taskId: Long): SyncRunEntity? = locks.getOrPut(taskId) { Mutex() }.withLock {
        val task = dao.task(taskId) ?: return@withLock null
        val started = System.currentTimeMillis()
        var result = SyncRunEntity(taskId = taskId, startedAt = started, finishedAt = 0, uploads = 0, downloads = 0, deletions = 0, conflicts = 0)
        try {
            result = execute(task, result)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            SafeLog.w("sync task $taskId failed", e)
            result = result.copy(error = e.message ?: e.javaClass.simpleName)
        }
        result = result.copy(finishedAt = System.currentTimeMillis())
        dao.insertRun(result)
        dao.updateTask(task.copy(lastRunAt = started, lastResult = summary(result)))
        result
    }

    private fun summary(r: SyncRunEntity) = r.error ?: buildString {
        append("↑${r.uploads} ↓${r.downloads}")
        if (r.deletions > 0) append(" ✕${r.deletions}")
        if (r.conflicts > 0) append(" ⚠${r.conflicts}")
    }

    private suspend fun execute(task: SyncTaskEntity, run: SyncRunEntity): SyncRunEntity {
        val busy = resolvePending(task)
        val states = dao.states(task.id).associateBy { it.path }

        val localFiles = local.walk(task.localTreeUri, local.rootDocumentUri(task.localTreeUri)).associate { it.first to it.second }
        val remoteFiles = walkRemote(task.accountId, task.remoteFolderId)

        val plan = SyncPlanner.plan(
            SyncDirection.valueOf(task.direction), SyncMode.valueOf(task.mode), task.deleteExtras,
            local = localFiles.map { (p, f) -> LocalEntry(p, f.size, f.modifiedTime, (f.source as FileSource.Local).documentUri) },
            remote = remoteFiles.map { (p, f) -> RemoteEntry(p, f.size, f.modifiedTime, f.md5, (f.source as FileSource.Drive).fileId) },
            baseline = states.values.filter { it.synced }.map { it.toBaseline() },
        )

        var up = 0; var down = 0; var del = 0
        val conflicts = mutableListOf<String>()
        for (action in plan.actions) {
            coroutineContext.ensureActive()
            if (action.path in busy) continue
            val state = states[action.path] ?: SyncStateEntity(task.id, action.path)
            when (action) {
                is SyncAction.Adopt -> dao.upsertState(state.copy(
                    synced = true, localSize = action.local.size, localModified = action.local.modified,
                    remoteId = action.remote.id, remoteMd5 = action.remote.md5, remoteSize = action.remote.size, remoteModified = action.remote.modified))
                is SyncAction.Forget -> dao.deleteState(task.id, action.path)
                is SyncAction.Conflict -> conflicts += action.path
                is SyncAction.TrashRemote -> { drive.trash(task.accountId, action.remote.id); dao.deleteState(task.id, action.path); del++ }
                is SyncAction.DeleteLocal -> { local.delete(action.local.ref); dao.deleteState(task.id, action.path); del++ }
                is SyncAction.Upload -> {
                    val dirs = action.path.split('/').dropLast(1)
                    val folderId = cloud.ensureUnder(task.accountId, task.remoteFolderId, dirs)
                    val id = transfers.enqueue(listOf(localFiles.getValue(action.path)), Location.Drive(task.accountId, folderId), TransferOperation.COPY,
                        origin = ORIGIN, startQueue = false, encrypt = false).single()
                    dao.upsertState(state.copy(pendingTransferId = id, pendingKind = KIND_UP,
                        pendingLocalSize = action.local.size, pendingLocalModified = action.local.modified, replaceRef = action.replaceRemoteId))
                    up++
                }
                is SyncAction.Download -> {
                    val dirs = action.path.split('/').dropLast(1)
                    val parent = ensureLocalDir(task.localTreeUri, dirs)
                    val id = transfers.enqueue(listOf(remoteFiles.getValue(action.path)), Location.Local(task.localTreeUri, parent), TransferOperation.COPY,
                        origin = ORIGIN, startQueue = false).single()
                    dao.upsertState(state.copy(pendingTransferId = id, pendingKind = KIND_DOWN, pendingRemoteId = action.remote.id,
                        pendingRemoteMd5 = action.remote.md5, pendingRemoteSize = action.remote.size, pendingRemoteModified = action.remote.modified,
                        replaceRef = action.replaceLocalRef))
                    down++
                }
            }
        }
        if (up + down > 0) transfers.startQueue()
        return run.copy(uploads = up, downloads = down, deletions = del, conflicts = conflicts.size,
            conflictPaths = conflicts.take(10).joinToString("\n").ifEmpty { null })
    }

    /**
     * Settles transfers queued by earlier runs. Returns paths whose transfer is still in progress:
     * they are left alone this run.
     */
    private suspend fun resolvePending(task: SyncTaskEntity): Set<String> {
        val busy = mutableSetOf<String>()
        for (s in dao.states(task.id)) {
            val id = s.pendingTransferId ?: continue
            val t = transferDao.get(id)
            val status = t?.status?.let { runCatching { TransferStatus.valueOf(it) }.getOrNull() }
            when {
                status == TransferStatus.COMPLETED -> complete(s, t!!.resultRef)
                status == null || status == TransferStatus.FAILED || status == TransferStatus.CANCELLED -> clearPending(s)
                else -> busy += s.path // queued, running, paused, waiting
            }
        }
        return busy
    }

    private suspend fun clearPending(s: SyncStateEntity) {
        val cleared = s.copy(pendingTransferId = null, pendingKind = null, pendingLocalSize = null, pendingLocalModified = null, pendingRemoteId = null,
            pendingRemoteMd5 = null, pendingRemoteSize = null, pendingRemoteModified = null, replaceRef = null)
        if (cleared.synced) dao.upsertState(cleared) else dao.deleteState(s.taskId, s.path)
    }

    /** Called by the transfer worker when a sync transfer finished (and again, idempotently, at the next run). */
    suspend fun onTransferCompleted(transferId: Long) {
        val s = dao.stateByTransfer(transferId) ?: return
        val t = transferDao.get(transferId) ?: return
        if (t.status != TransferStatus.COMPLETED.name) return
        locks.getOrPut(s.taskId) { Mutex() }.withLock {
            dao.stateByTransfer(transferId)?.let { complete(it, t.resultRef) }
        }
    }

    private suspend fun complete(s: SyncStateEntity, resultRef: String?) {
        val task = dao.task(s.taskId) ?: return
        if (resultRef == null) { clearPending(s); return }
        when (s.pendingKind) {
            KIND_UP -> {
                // The new upload is verified by the engine; now the old Drive version can go (to trash).
                s.replaceRef?.takeIf { it != resultRef }?.let { old -> runCatching { drive.trash(task.accountId, old) }.onFailure { SafeLog.w("old version not trashed", it) } }
                dao.upsertState(s.copy(synced = true, localSize = s.pendingLocalSize, localModified = s.pendingLocalModified,
                    remoteId = resultRef, remoteMd5 = null, remoteSize = null, remoteModified = null).withoutPending())
            }
            KIND_DOWN -> {
                // The download went to a new file ("name (1)" if the name was taken). Replace the old one.
                val old = s.replaceRef?.takeIf { it != resultRef }
                if (old != null) {
                    val replaced = runCatching { local.delete(old); local.rename(resultRef, s.path.substringAfterLast('/')) }
                    if (replaced.isFailure) {
                        // Both copies stay on the phone. Forget the baseline so the next run copies instead of deleting.
                        SafeLog.w("old local version not replaced", replaced.exceptionOrNull())
                        dao.deleteState(s.taskId, s.path)
                        return
                    }
                }
                dao.upsertState(s.copy(synced = true, localSize = null, localModified = null,
                    remoteId = s.pendingRemoteId, remoteMd5 = s.pendingRemoteMd5, remoteSize = s.pendingRemoteSize, remoteModified = s.pendingRemoteModified).withoutPending())
            }
            else -> clearPending(s)
        }
    }

    private fun SyncStateEntity.withoutPending() = copy(pendingTransferId = null, pendingKind = null, pendingLocalSize = null, pendingLocalModified = null,
        pendingRemoteId = null, pendingRemoteMd5 = null, pendingRemoteSize = null, pendingRemoteModified = null, replaceRef = null)

    private suspend fun ensureLocalDir(tree: String, dirs: List<String>): String {
        var parent = local.rootDocumentUri(tree)
        for (d in dirs) {
            parent = local.findChild(tree, parent, d)?.takeIf { it.isFolder }?.let { (it.source as FileSource.Local).documentUri }
                ?: local.createFolder(parent, d)
        }
        return parent
    }

    /** Every syncable file below [folderId], by relative path. Duplicate names: the newest wins. */
    private suspend fun walkRemote(account: String, folderId: String): Map<String, FileItem> {
        val out = HashMap<String, FileItem>()
        suspend fun walk(id: String, prefix: String) {
            var page: String? = null
            do {
                coroutineContext.ensureActive()
                val list = drive.listFiles(account, "'${id.replace("'", "\\'")}' in parents and trashed = false", pageToken = page, pageSize = 1000, orderBy = null)
                for (f in list.files) {
                    val props = f.appProperties.orEmpty()
                    when {
                        f.mimeType == MimeKinds.FOLDER -> if (f.name != CHUNK_FOLDER) walk(f.id, prefix + f.name + "/")
                        MimeKinds.isWorkspace(f.mimeType) || f.mimeType == MimeKinds.SHORTCUT -> Unit
                        APP_PROP_ENCRYPTED in props || APP_PROP_MANIFEST in props || APP_PROP_CHUNK in props -> Unit
                        else -> {
                            val item = f.toItem(account, id)
                            val path = prefix + f.name
                            val prev = out[path]
                            if (prev == null || item.modifiedTime > prev.modifiedTime) out[path] = item
                        }
                    }
                }
                page = list.nextPageToken
            } while (page != null)
        }
        walk(folderId, "")
        return out
    }

    companion object {
        const val ORIGIN = "SYNC"
        private const val KIND_UP = "UPLOAD"
        private const val KIND_DOWN = "DOWNLOAD"
        fun periodicName(id: Long) = "cloudmerge-sync-$id"
    }
}

private fun SyncStateEntity.toBaseline() = Baseline(path, localSize, localModified, remoteId, remoteMd5, remoteSize, remoteModified)

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repo: SyncRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_TASK, -1)
        if (id < 0) return Result.failure()
        repo.run(id)
        return Result.success()
    }

    companion object {
        const val KEY_TASK = "task"
        const val TAG = "sync"
    }
}
