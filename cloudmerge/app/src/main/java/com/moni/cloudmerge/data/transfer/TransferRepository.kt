package com.moni.cloudmerge.data.transfer

import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.db.TransferEntity
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.DriveApi.Companion.q
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.settings.NetworkPolicy
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.model.MimeKinds
import com.moni.cloudmerge.domain.transfer.EndpointType
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.domain.transfer.TransferStatus
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** Queue API used by the UI, backups and storage tools. All jobs run in [TransferWorker]. */
@Singleton
class TransferRepository @Inject constructor(
    private val dao: TransferDao,
    private val drive: DriveApi,
    private val local: LocalFileRepository,
    private val settings: SettingsRepository,
    private val scheduler: TransferScheduler,
) {
    val all: Flow<List<TransferEntity>> = dao.observeAll()
    val active: Flow<List<TransferEntity>> = dao.observeActive()
    val totals = dao.observeTotals()

    /**
     * Queues [items] to be copied or moved to [destination]. Folders are expanded recursively into
     * one child job per file (the folder structure is recreated at the destination).
     * [scheduledAt] > now = scheduled transfer.
     */
    suspend fun enqueue(
        items: List<FileItem>,
        destination: Location,
        operation: TransferOperation,
        scheduledAt: Long = 0,
        manualAccountId: String? = null,
        origin: String = "USER",
        forceChunked: Boolean = false,
        startQueue: Boolean = true,
        /** null = the user's "encrypt uploads" setting. Sync tasks pass false so names stay comparable. */
        encrypt: Boolean? = null,
    ): List<Long> {
        val s = settings.current()
        val wifi = s.network == NetworkPolicy.WIFI_ONLY
        val now = System.currentTimeMillis()
        val (destType, destAccount, destParent, destTree) = when (destination) {
            is Location.Drive -> Quad(EndpointType.DRIVE, destination.accountId, destination.folderId, null)
            is Location.Unified -> Quad(EndpointType.UNIFIED, manualAccountId, destination.path.joinToString("/"), null)
            is Location.Local -> Quad(EndpointType.LOCAL, null, destination.documentUri, destination.treeUri)
        }
        val ids = mutableListOf<Long>()
        for (item in items) {
            val base = TransferEntity(
                operation = operation.name,
                sourceType = EndpointType.LOCAL.name, sourceAccountId = null, sourceRef = "", sourceParentRef = null, sourceTreeUri = null,
                name = item.name, mimeType = item.mimeType, totalBytes = item.size,
                destType = destType.name, destAccountId = destAccount, destParentRef = destParent, destTreeUri = destTree,
                status = TransferStatus.QUEUED.name, wifiOnly = wifi, scheduledAt = scheduledAt,
                encrypt = (encrypt ?: s.encryptUploads) && destType != EndpointType.LOCAL, chunked = forceChunked,
                createdAt = now, updatedAt = now, origin = origin,
            )
            val rows: List<TransferEntity> = when (val src = item.source) {
                is FileSource.Local -> if (item.isFolder) expandLocal(base, src, item.name) else listOf(base.copy(
                    sourceType = EndpointType.LOCAL.name, sourceRef = src.documentUri, sourceTreeUri = src.treeUri, sourceParentRef = parentOfLocal(src)))
                is FileSource.Drive -> {
                    if (item.chunkManifestId != null) listOf(base.copy(sourceType = EndpointType.CHUNKED.name, sourceAccountId = src.accountId, sourceRef = src.fileId,
                        manifestId = item.chunkManifestId, encrypt = false))
                    else if (item.isFolder && item.mergedSources.isNotEmpty()) item.mergedSources.flatMap { expandDrive(base, it.accountId, it.fileId, item.name) }
                    else if (item.isFolder) expandDrive(base, src.accountId, src.fileId, item.name)
                    else listOf(base.copy(sourceType = EndpointType.DRIVE.name, sourceAccountId = src.accountId, sourceRef = src.fileId, sourceParentRef = src.parentId, encrypt = false))
                }
                is FileSource.Chunked -> listOf(base.copy(sourceType = EndpointType.CHUNKED.name, sourceRef = src.manifestId, manifestId = src.manifestId, encrypt = false))
            }
            if (rows.size > 1 || item.isFolder) {
                val parentId = dao.insert(base.copy(isFolder = true, sourceRef = item.key, totalBytes = rows.sumOf { it.totalBytes.coerceAtLeast(0) }))
                ids += dao.insertAll(rows.map { it.copy(parentJobId = parentId) })
            } else ids += dao.insertAll(rows)
        }
        if (startQueue) scheduler.kick(scheduledAt)
        return ids
    }

    private data class Quad(val type: EndpointType, val account: String?, val parent: String, val tree: String?)

    private fun parentOfLocal(src: FileSource.Local): String? = null // SAF does not expose parents; native move is skipped.

    private suspend fun expandLocal(base: TransferEntity, src: FileSource.Local, folderName: String): List<TransferEntity> =
        local.walk(src.treeUri, src.documentUri, "$folderName/").map { (path, file) ->
            val f = file.source as FileSource.Local
            base.copy(sourceType = EndpointType.LOCAL.name, sourceRef = f.documentUri, sourceTreeUri = f.treeUri, name = file.name,
                mimeType = file.mimeType, totalBytes = file.size, relativeDir = path.substringBeforeLast('/', ""))
        }

    private suspend fun expandDrive(base: TransferEntity, account: String, folderId: String, prefix: String): List<TransferEntity> {
        val out = mutableListOf<TransferEntity>()
        suspend fun walk(id: String, path: String) {
            var token: String? = null
            do {
                val page = drive.listFiles(account, "${q(id)} in parents and trashed = false", token, pageSize = 1000, orderBy = null,
                    fields = "nextPageToken,files(id,name,mimeType,size,parents)")
                for (f in page.files) {
                    if (f.mimeType == MimeKinds.FOLDER) walk(f.id, "$path/${f.name}")
                    else if (f.mimeType != MimeKinds.SHORTCUT) out += base.copy(sourceType = EndpointType.DRIVE.name, sourceAccountId = account, sourceRef = f.id,
                        sourceParentRef = id, name = f.name, mimeType = f.mimeType, totalBytes = f.sizeBytes, relativeDir = path, encrypt = false)
                }
                token = page.nextPageToken
            } while (token != null)
        }
        walk(folderId, prefix)
        return out
    }

    suspend fun pause(id: Long) = dao.setStatusTree(id, TransferStatus.PAUSED.name, listOf("QUEUED", "RUNNING", "WAITING"), System.currentTimeMillis())

    suspend fun resume(id: Long) {
        dao.setStatusTree(id, TransferStatus.QUEUED.name, listOf("PAUSED", "WAITING"), System.currentTimeMillis())
        scheduler.kick()
    }

    suspend fun retry(id: Long) {
        dao.setStatusTree(id, TransferStatus.QUEUED.name, listOf("FAILED", "CANCELLED"), System.currentTimeMillis())
        scheduler.kick()
    }

    suspend fun cancel(id: Long) = dao.setStatusTree(id, TransferStatus.CANCELLED.name, listOf("QUEUED", "RUNNING", "PAUSED", "WAITING", "FAILED"), System.currentTimeMillis())

    suspend fun clearFinished() = dao.clearFinished()

    suspend fun startQueue() = scheduler.kick()
}
