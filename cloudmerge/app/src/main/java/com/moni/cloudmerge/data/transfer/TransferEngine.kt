package com.moni.cloudmerge.data.transfer

import com.moni.cloudmerge.core.crypto.DigestingInputStream
import com.moni.cloudmerge.core.crypto.Hashes
import com.moni.cloudmerge.core.crypto.StreamCrypto
import com.moni.cloudmerge.core.net.SpeedMeter
import com.moni.cloudmerge.core.net.Throttle
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.crypto.FileKeyStore
import com.moni.cloudmerge.data.db.ChunkDao
import com.moni.cloudmerge.data.db.ChunkManifestEntity
import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.db.TransferEntity
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.DriveException
import com.moni.cloudmerge.data.drive.DriveFile
import com.moni.cloudmerge.data.drive.DriveFileMetadata
import com.moni.cloudmerge.data.drive.DrivePermission
import com.moni.cloudmerge.data.drive.readUpTo
import com.moni.cloudmerge.data.repo.APP_PROP_CHUNK
import com.moni.cloudmerge.data.repo.APP_PROP_ENCRYPTED
import com.moni.cloudmerge.data.repo.APP_PROP_MANIFEST
import com.moni.cloudmerge.data.repo.APP_PROP_SIZE
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CHUNK_FOLDER
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.domain.allocation.AllocationEngine
import com.moni.cloudmerge.domain.allocation.AllocationRequest
import com.moni.cloudmerge.domain.allocation.AllocationResult
import com.moni.cloudmerge.domain.chunking.ChunkManifest
import com.moni.cloudmerge.domain.chunking.ChunkPlanner
import com.moni.cloudmerge.domain.model.MimeKinds
import com.moni.cloudmerge.domain.transfer.EndpointType
import com.moni.cloudmerge.domain.transfer.TransferInterrupted
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.domain.transfer.TransferStatus
import com.moni.cloudmerge.domain.transfer.VerificationFailed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes one transfer row. Guarantees:
 *  - uploads are resumable (session URI + offset are persisted after every chunk),
 *  - content never has to fit in memory or on local storage (streams + bounded buffer),
 *  - a MOVE deletes (trashes) the source only after the destination exists AND its checksum/size
 *    matches; on any failure the source is untouched,
 *  - Google Docs/Sheets/Slides are copied server-side when possible, otherwise exported.
 */
@Singleton
class TransferEngine @Inject constructor(
    private val drive: DriveApi,
    private val cloud: CloudFileRepository,
    private val local: LocalFileRepository,
    private val accounts: AccountRepository,
    private val dao: TransferDao,
    private val chunks: ChunkDao,
    private val settingsRepo: SettingsRepository,
    private val keys: FileKeyStore,
    private val throttle: Throttle,
    private val allocator: AllocationEngine,
) {
    private val allocationLock = Mutex()

    private class Ctx(var job: TransferEntity, val settings: AppSettings) {
        val meter = SpeedMeter()
        var lastSave = 0L
    }

    suspend fun execute(initial: TransferEntity) {
        val settings = settingsRepo.current()
        throttle.setRate(settings.speedLimitBytes)
        val ctx = Ctx(initial.copy(status = TransferStatus.RUNNING.name, attempts = initial.attempts + 1, error = null, updatedAt = now()), settings)
        dao.update(ctx.job)
        val src = EndpointType.valueOf(ctx.job.sourceType)
        val dst = EndpointType.valueOf(ctx.job.destType)
        when {
            src == EndpointType.CHUNKED && dst == EndpointType.LOCAL -> downloadChunked(ctx)
            src == EndpointType.LOCAL && dst != EndpointType.LOCAL -> upload(ctx)
            src == EndpointType.DRIVE && dst != EndpointType.LOCAL -> driveToDrive(ctx)
            src == EndpointType.DRIVE && dst == EndpointType.LOCAL -> download(ctx)
            src == EndpointType.LOCAL && dst == EndpointType.LOCAL -> localToLocal(ctx)
            else -> throw IOException("Unsupported transfer $src -> $dst")
        }
        finish(ctx)
    }

    private suspend fun finish(ctx: Ctx) {
        ctx.job = ctx.job.copy(status = TransferStatus.COMPLETED.name, bytesDone = maxOf(ctx.job.bytesDone, ctx.job.totalBytes), speedBps = 0, error = null, finishedAt = now(), updatedAt = now())
        dao.update(ctx.job)
    }

    // ---- Destination resolution ------------------------------------------------------------------

    private sealed interface DriveTarget {
        data class Folder(val accountId: String, val folderId: String) : DriveTarget
        data object NeedsChunking : DriveTarget
    }

    private suspend fun resolveDriveTarget(ctx: Ctx, size: Long): DriveTarget {
        val job = ctx.job
        val rel = job.relativeDir.split('/').filter { it.isNotEmpty() }
        if (EndpointType.valueOf(job.destType) == EndpointType.DRIVE) {
            val account = job.destAccountId ?: throw IOException("No destination account")
            return DriveTarget.Folder(account, if (rel.isEmpty()) job.destParentRef else cloud.ensureUnder(account, job.destParentRef, rel))
        }
        // Unified: allocate once and remember the account so retries/resumes go to the same place.
        val path = job.destParentRef.split('/').filter { it.isNotEmpty() } + rel
        val account = job.destAccountId ?: run {
            if (job.chunked) return DriveTarget.NeedsChunking
            // The allocator holds the round-robin cursor; serialize decisions across parallel jobs.
            val pick = allocationLock.withLock {
                allocator.choose(
                    AllocationRequest(size, MimeKinds.kindOf(job.mimeType, job.name)),
                    accounts.capacities(), ctx.settings.allocationPolicy, ctx.settings.reserveBytes, ctx.settings.typeRules,
                )
            }
            when (pick) {
                is AllocationResult.Account -> pick.accountId
                is AllocationResult.NoSingleAccount ->
                    if (ctx.settings.chunkingEnabled && pick.totalFree >= size) return DriveTarget.NeedsChunking
                    else throw IOException("No account has ${size / 1_048_576} MB free (unified free: ${pick.totalFree / 1_048_576} MB). Enable large-file chunking or free space.")
                AllocationResult.NoAccounts -> throw IOException("No connected account is available")
            }
        }
        ctx.job = ctx.job.copy(destAccountId = account)
        dao.update(ctx.job)
        return DriveTarget.Folder(account, cloud.ensurePath(account, path))
    }

    // ---- LOCAL -> DRIVE ----------------------------------------------------------------------------

    private suspend fun upload(ctx: Ctx) {
        val job = ctx.job
        val size = if (job.totalBytes >= 0) job.totalBytes else local.stat(job.sourceRef)?.size ?: -1
        when (val target = resolveDriveTarget(ctx, size)) {
            DriveTarget.NeedsChunking -> uploadChunked(ctx, size)
            is DriveTarget.Folder -> {
                val result = uploadStream(
                    ctx, target.accountId, target.folderId, job.name, job.mimeType, size,
                    open = { offset -> local.openInput(job.sourceRef).also { s -> skipFully(s, offset) } },
                )
                if (job.operation == TransferOperation.MOVE.name) {
                    verifyLocalAgainst(ctx, result)
                    local.delete(job.sourceRef)
                } else if (local.isInboxCopy(job.sourceRef)) {
                    // Private copy of a file shared from another app: no longer needed once uploaded.
                    local.delete(job.sourceRef)
                }
            }
        }
    }

    /**
     * Resumable upload of a stream. Returns the created Drive file. [open] must return the plain
     * content positioned at the given offset.
     */
    private suspend fun uploadStream(
        ctx: Ctx,
        accountId: String,
        folderId: String,
        name: String,
        mime: String,
        plainSize: Long,
        open: suspend (Long) -> InputStream,
        convertTo: String? = null,
        extraProps: Map<String, String> = emptyMap(),
    ): DriveFile {
        val encrypt = ctx.job.encrypt && convertTo == null
        val total: Long? = when {
            plainSize < 0 -> null
            encrypt -> StreamCrypto.encryptedSize(plainSize)
            else -> plainSize
        }
        val props = extraProps + (if (encrypt) mapOf(APP_PROP_ENCRYPTED to "1") else emptyMap())
        val uploadName = if (encrypt) "$name.cme" else name
        val contentType = if (encrypt) "application/octet-stream" else mime

        var session = ctx.job.uploadSessionUri
        var offset = 0L
        if (session != null && !encrypt) {
            when (val status = runCatching { drive.queryUpload(accountId, session, total) }.getOrElse { e ->
                if (e is DriveException && (e.code == 404 || e.code == 410)) null else throw e
            }) {
                is DriveApi.UploadStatus.Complete -> return status.file
                is DriveApi.UploadStatus.Incomplete -> offset = status.nextOffset
                null -> session = null // session expired: start again
            }
        } else session = null
        if (session == null) {
            val meta = DriveFileMetadata(name = uploadName, parents = listOf(folderId), mimeType = convertTo, appProperties = props.ifEmpty { null })
            session = drive.startResumableUpload(accountId, meta, contentType, total)
            offset = 0
            ctx.job = ctx.job.copy(uploadSessionUri = session, destAccountId = ctx.job.destAccountId ?: accountId)
            dao.update(ctx.job)
        }

        val raw = open(if (encrypt) 0 else offset)
        val digesting = DigestingInputStream(raw, "MD5")
        val stream = PushbackInputStream(if (encrypt) StreamCrypto.encrypting(digesting, keys.key()) else digesting, 1)
        // MD5 of what Drive stores is only known when the upload covered every byte in this run.
        val trackMd5 = offset == 0L && !encrypt
        val buffer = ByteArray(ctx.settings.uploadChunkBytes)
        stream.use { input ->
            while (true) {
                checkInterrupt(ctx)
                val n = withContext(Dispatchers.IO) { input.readUpTo(buffer, buffer.size) }
                val isLast = if (n < buffer.size) true else withContext(Dispatchers.IO) {
                    val peek = input.read(); if (peek < 0) true else { input.unread(peek); false }
                }
                pace(n)
                when (val r = drive.uploadChunk(accountId, session!!, buffer, n, offset, total, isLast)) {
                    is DriveApi.UploadStatus.Complete -> {
                        val file = r.file
                        val written = offset + n
                        if (total != null && file.sizeBytes >= 0 && file.sizeBytes != total && convertTo == null)
                            throw VerificationFailed("Uploaded size ${file.sizeBytes} != expected $total")
                        if (trackMd5 && convertTo == null) {
                            val md5 = digesting.hex("MD5")
                            if (file.md5Checksum != null && !file.md5Checksum.equals(md5, ignoreCase = true))
                                throw VerificationFailed("Checksum mismatch after upload")
                            ctx.job = ctx.job.copy(sourceMd5 = ctx.job.sourceMd5 ?: md5)
                        }
                        ctx.job = ctx.job.copy(resultRef = file.id, destAccountId = accountId, bytesDone = plainSize.coerceAtLeast(written))
                        dao.update(ctx.job)
                        return file
                    }
                    is DriveApi.UploadStatus.Incomplete -> {
                        if (r.nextOffset != offset + n) {
                            // Server kept fewer bytes than sent: re-open the source at its offset.
                            SafeLog.w("upload offset drift ${offset + n} -> ${r.nextOffset}")
                            if (encrypt) throw IOException("Encrypted upload interrupted; it will restart")
                            ctx.job = ctx.job.copy(bytesDone = r.nextOffset)
                            dao.update(ctx.job)
                            return uploadStream(ctx, accountId, folderId, name, mime, plainSize, open, convertTo, extraProps)
                        }
                        offset = r.nextOffset
                        progress(ctx, if (encrypt) StreamCrypto.plainSize(offset).coerceAtLeast(0) else offset)
                    }
                }
                if (isLast) throw IOException("Drive did not finalize the upload")
            }
        }
        error("upload loop ended without result")
    }

    // ---- DRIVE -> DRIVE -------------------------------------------------------------------------

    private suspend fun driveToDrive(ctx: Ctx) {
        val job = ctx.job
        val srcAccount = job.sourceAccountId ?: throw IOException("No source account")
        val source = drive.getFile(srcAccount, job.sourceRef)
        val size = source.sizeBytes
        val target = resolveDriveTarget(ctx, size.coerceAtLeast(0)) as? DriveTarget.Folder
            ?: throw IOException("Drive-to-drive transfers of files larger than one account are not supported; download and upload with chunking instead")
        val isMove = job.operation == TransferOperation.MOVE.name

        // Same account: metadata-only move, or server-side copy.
        if (target.accountId == srcAccount) {
            val result = if (isMove) {
                drive.update(srcAccount, source.id, addParents = target.folderId, removeParents = source.parents?.joinToString(","))
            } else {
                drive.copy(srcAccount, source.id, source.name, target.folderId)
            }
            ctx.job = ctx.job.copy(resultRef = result.id, bytesDone = size.coerceAtLeast(0))
            dao.update(ctx.job)
            return
        }

        val created: DriveFile = crossAccountServerCopy(ctx, source, srcAccount, target)
            ?: if (MimeKinds.isWorkspace(source.mimeType)) {
                val (exportMime, ext) = MimeKinds.exportTarget(source.mimeType) ?: throw IOException("Cannot export ${source.mimeType}")
                // Export (max 10 MB, Drive limit) and convert back to the same Google type on upload.
                val bytes = drive.export(srcAccount, source.id, exportMime).use { it.body.bytes() }
                val convert = source.mimeType.takeIf { it == MimeKinds.GDOC || it == MimeKinds.GSHEET || it == MimeKinds.GSLIDES }
                uploadStream(ctx, target.accountId, target.folderId, if (convert != null) source.name else "${source.name}.$ext", exportMime, bytes.size.toLong(),
                    open = { off -> bytes.inputStream().also { it.skip(off) } }, convertTo = convert)
            } else {
                if (source.capabilities?.canDownload == false) throw IOException("The owner does not allow downloading this file")
                uploadStream(ctx, target.accountId, target.folderId, source.name, source.mimeType, size,
                    open = { off -> drive.download(srcAccount, source.id, off).body.byteStream() },
                    extraProps = source.appProperties?.filterKeys { it == APP_PROP_ENCRYPTED } ?: emptyMap())
            }

        if (isMove) {
            verifyDriveCopy(source, created, target.accountId)
            if (ctx.settings.moveDeletesToTrash) drive.trash(srcAccount, source.id) else drive.delete(srcAccount, source.id)
        }
    }

    /**
     * Server-side cross-account copy: share the file read-only with the destination account (no
     * e-mail), let the destination account copy it, then remove the share again. Returns null when
     * not possible (setting off, no share right, policy blocks) so the caller streams instead.
     */
    private suspend fun crossAccountServerCopy(ctx: Ctx, source: DriveFile, srcAccount: String, target: DriveTarget.Folder): DriveFile? {
        if (!ctx.settings.serverSideCrossAccountCopy || source.capabilities?.canShare == false || source.capabilities?.canCopy == false) return null
        val destEmail = accounts.all().firstOrNull { it.id == target.accountId }?.email ?: return null
        var permissionId: String? = null
        return try {
            permissionId = drive.createPermission(srcAccount, source.id, DrivePermission(type = "user", role = "reader", emailAddress = destEmail), notify = false).id
            val copy = drive.copy(target.accountId, source.id, source.name, target.folderId, source.appProperties?.filterKeys { it == APP_PROP_ENCRYPTED })
            ctx.job = ctx.job.copy(resultRef = copy.id, bytesDone = source.sizeBytes.coerceAtLeast(0))
            dao.update(ctx.job)
            copy
        } catch (e: DriveException) {
            if (e.isQuotaFull) throw e
            SafeLog.w("server-side cross-account copy unavailable, streaming instead", e)
            null
        } finally {
            permissionId?.let { id -> runCatching { drive.deletePermission(srcAccount, source.id, id) }.onFailure { SafeLog.w("could not remove temporary share", it) } }
        }
    }

    private suspend fun verifyDriveCopy(source: DriveFile, created: DriveFile, destAccount: String) {
        if (MimeKinds.isWorkspace(source.mimeType)) {
            // Google files have no checksum; require that the copy exists and is readable.
            drive.getFile(destAccount, created.id, "id,mimeType,trashed").let { if (it.trashed == true) throw VerificationFailed("Copy is missing") }
            return
        }
        val check = drive.getFile(destAccount, created.id, "id,size,md5Checksum")
        if (source.sizeBytes >= 0 && check.sizeBytes != source.sizeBytes && created.appProperties?.get(APP_PROP_ENCRYPTED) == null)
            throw VerificationFailed("Size mismatch: ${check.sizeBytes} != ${source.sizeBytes}")
        if (source.md5Checksum != null && check.md5Checksum != null && !source.md5Checksum.equals(check.md5Checksum, true))
            throw VerificationFailed("Checksum mismatch")
        if (source.md5Checksum != null && check.md5Checksum == null) throw VerificationFailed("Destination checksum unavailable")
    }

    private suspend fun verifyLocalAgainst(ctx: Ctx, uploaded: DriveFile) {
        if (ctx.job.encrypt) {
            if (uploaded.sizeBytes != StreamCrypto.encryptedSize(local.stat(ctx.job.sourceRef)?.size ?: -1)) throw VerificationFailed("Encrypted size mismatch")
            return
        }
        val localMd5 = ctx.job.sourceMd5 ?: withContext(Dispatchers.IO) { local.openInput(ctx.job.sourceRef).use { Hashes.hashStream(it, "MD5") } }
        val remote = drive.getFile(ctx.job.destAccountId!!, uploaded.id, "id,md5Checksum,size")
        if (remote.md5Checksum == null || !remote.md5Checksum.equals(localMd5, true)) throw VerificationFailed("Checksum mismatch; the local file was kept")
    }

    // ---- DRIVE -> LOCAL ---------------------------------------------------------------------------

    private suspend fun download(ctx: Ctx) {
        val job = ctx.job
        val account = job.sourceAccountId ?: throw IOException("No source account")
        val source = drive.getFile(account, job.sourceRef)
        val parent = localTargetFolder(ctx)
        val workspace = MimeKinds.isWorkspace(source.mimeType)
        val encrypted = source.appProperties?.get(APP_PROP_ENCRYPTED) == "1"
        val exportTarget = if (workspace) MimeKinds.exportTarget(source.mimeType) else null
        val outName = when {
            exportTarget != null -> "${source.name}.${exportTarget.second}"
            encrypted -> source.name.removeSuffix(".cme")
            else -> source.name
        }
        // Resume only plain binary downloads into an existing partial file.
        val canResume = !workspace && !encrypted && job.resultRef != null && job.bytesDone > 0
        val target = if (canResume) job.resultRef!! else uniqueLocalFile(job.destTreeUri!!, parent, outName, source.mimeType.takeUnless { workspace } ?: exportTarget!!.first)
        ctx.job = ctx.job.copy(resultRef = target, bytesDone = if (canResume) job.bytesDone else 0)
        dao.update(ctx.job)
        val start = ctx.job.bytesDone

        val response = if (exportTarget != null) drive.export(account, source.id, exportTarget.first) else drive.download(account, source.id, start)
        val md5Inline = start == 0L && !workspace
        response.use { r ->
            if (start > 0 && r.code != 206) throw IOException("Server ignored the resume range")
            val digesting = DigestingInputStream(r.body.byteStream(), "MD5")
            val input = if (encrypted) StreamCrypto.decrypting(digesting, keys.key()) else digesting
            copyStream(ctx, input, start) { local.openOutput(target, append = start > 0) }
            if (md5Inline && source.md5Checksum != null && !digesting.hex("MD5").equals(source.md5Checksum, true))
                throw VerificationFailed("Downloaded data does not match Drive's checksum")
        }
        if (!md5Inline && !workspace && !encrypted && source.md5Checksum != null) {
            val md5 = withContext(Dispatchers.IO) { local.openInput(target).use { Hashes.hashStream(it, "MD5") } }
            if (!md5.equals(source.md5Checksum, true)) throw VerificationFailed("Resumed download is corrupted")
        }
        if (job.operation == TransferOperation.MOVE.name) {
            if (workspace) throw VerificationFailed("Google Docs/Sheets/Slides are exported, not moved; the original was kept")
            if (ctx.settings.moveDeletesToTrash) drive.trash(account, source.id) else drive.delete(account, source.id)
        }
    }

    private suspend fun localTargetFolder(ctx: Ctx): String {
        var parent = ctx.job.destParentRef
        val tree = ctx.job.destTreeUri ?: throw IOException("No destination folder")
        for (d in ctx.job.relativeDir.split('/').filter { it.isNotEmpty() }) {
            parent = local.findChild(tree, parent, d)?.takeIf { it.isFolder }?.let { (it.source as com.moni.cloudmerge.domain.model.FileSource.Local).documentUri }
                ?: local.createFolder(parent, d)
        }
        return parent
    }

    /** Never overwrites: "name (1).ext" when the name is taken. */
    private suspend fun uniqueLocalFile(tree: String, parent: String, name: String, mime: String): String {
        val existing = local.list(tree, parent, showHidden = true).map { it.name }.toSet()
        var candidate = LocalFileRepository.sanitize(name)
        var i = 1
        val base = candidate.substringBeforeLast('.', candidate)
        val ext = candidate.substringAfterLast('.', "").let { if (it.isEmpty() || it == candidate) "" else ".$it" }
        while (candidate in existing) candidate = "$base (${i++})$ext"
        return local.createFile(parent, candidate, mime)
    }

    // ---- LOCAL -> LOCAL ---------------------------------------------------------------------------

    private suspend fun localToLocal(ctx: Ctx) {
        val job = ctx.job
        val parent = localTargetFolder(ctx)
        if (job.operation == TransferOperation.MOVE.name && job.sourceParentRef != null) {
            local.moveNative(job.sourceRef, job.sourceParentRef, parent)?.let { ctx.job = ctx.job.copy(resultRef = it); return }
        }
        val target = uniqueLocalFile(job.destTreeUri!!, parent, job.name, job.mimeType)
        ctx.job = ctx.job.copy(resultRef = target, bytesDone = 0)
        val srcHash = local.openInput(job.sourceRef).use { DigestingInputStream(it, "MD5").let { d -> copyStream(ctx, d, 0) { local.openOutput(target) }; d.hex("MD5") } }
        if (job.operation == TransferOperation.MOVE.name) {
            val dstHash = withContext(Dispatchers.IO) { local.openInput(target).use { Hashes.hashStream(it, "MD5") } }
            if (srcHash != dstHash) throw VerificationFailed("Copy verification failed; the original was kept")
            local.delete(job.sourceRef)
        }
    }

    // ---- Chunked files ----------------------------------------------------------------------------

    private suspend fun uploadChunked(ctx: Ctx, size: Long) {
        if (size < 0) throw IOException("Chunking needs a known file size")
        if (ctx.job.encrypt) throw IOException("Encryption and chunking cannot be combined yet; turn one off")
        val job = ctx.job
        val existing = job.manifestId?.let { chunks.get(it) }
        var manifest = existing?.let { ChunkManifest.fromJson(it.json) } ?: run {
            val plan = ChunkPlanner.plan(size, ctx.settings.chunkSizeBytes, accounts.capacities(), ctx.settings.reserveBytes)
            if (plan !is ChunkPlanner.Plan.Ok) throw IOException("Not enough unified free space for this file")
            ChunkManifest(id = UUID.randomUUID().toString().take(12), fileName = job.name, mimeType = job.mimeType, totalSize = size,
                sha256 = null, chunkSize = ctx.settings.chunkSizeBytes, createdAt = now(), chunks = plan.chunks)
        }
        val unifiedPath = (job.destParentRef.split('/') + job.relativeDir.split('/')).filter { it.isNotEmpty() }
        suspend fun save(m: ChunkManifest) = chunks.upsert(ChunkManifestEntity(m.id, m.fileName, m.totalSize, m.toJson(), m.isComplete(), unifiedPath.joinToString("/"), m.createdAt))
        save(manifest)
        ctx.job = ctx.job.copy(manifestId = manifest.id, chunked = true)
        dao.update(ctx.job)

        for (chunk in manifest.chunks) {
            if (chunk.fileId != null && chunk.sha256 != null) continue
            checkInterrupt(ctx)
            val folder = cloud.ensurePath(chunk.accountId, listOf(CHUNK_FOLDER))
            val sha = java.security.MessageDigest.getInstance("SHA-256")
            val meta = DriveFileMetadata(
                name = ChunkPlanner.chunkFileName(manifest.id, manifest.fileName, chunk.index), parents = listOf(folder),
                appProperties = mapOf(APP_PROP_MANIFEST to manifest.id, APP_PROP_CHUNK to chunk.index.toString()),
            )
            val session = drive.startResumableUpload(chunk.accountId, meta, "application/octet-stream", chunk.length)
            val buffer = ByteArray(ctx.settings.uploadChunkBytes)
            var sent = 0L
            var created: DriveFile? = null
            local.openInput(job.sourceRef).use { raw ->
                skipFully(raw, chunk.offset)
                while (created == null) {
                    checkInterrupt(ctx)
                    val want = minOf(buffer.size.toLong(), chunk.length - sent).toInt()
                    val n = withContext(Dispatchers.IO) { raw.readUpTo(buffer, want) }
                    if (n < want) throw IOException("Source file changed size during upload")
                    sha.update(buffer, 0, n)
                    pace(n)
                    when (val r = drive.uploadChunk(chunk.accountId, session, buffer, n, sent, chunk.length, sent + n == chunk.length)) {
                        is DriveApi.UploadStatus.Complete -> created = r.file
                        is DriveApi.UploadStatus.Incomplete -> {
                            if (r.nextOffset != sent + n) throw IOException("Chunk upload drift; retrying chunk")
                            sent = r.nextOffset
                        }
                    }
                    progress(ctx, chunk.offset + sent)
                }
            }
            if (created!!.sizeBytes != chunk.length) throw VerificationFailed("Chunk ${chunk.index} size mismatch")
            manifest = manifest.copy(chunks = manifest.chunks.map { if (it.index == chunk.index) it.copy(fileId = created!!.id, sha256 = sha.digest().joinToString("") { b -> "%02x".format(b) }) else it })
            save(manifest)
        }

        // Publish the manifest: visible entry in the target folder + backup copies next to the chunks.
        val json = manifest.toJson().toByteArray()
        val props = mapOf(APP_PROP_MANIFEST to manifest.id, APP_PROP_SIZE to manifest.totalSize.toString())
        val primary = manifest.chunks.first().accountId
        val visible = drive.uploadSmall(primary, DriveFileMetadata(name = ChunkPlanner.manifestFileName(manifest.fileName), parents = listOf(cloud.ensurePath(primary, unifiedPath)),
            appProperties = props, description = "CloudMerge chunked file manifest. Open with CloudMerge to rebuild ${manifest.fileName}."), "application/json", json)
        manifest.chunks.map { it.accountId }.distinct().forEach { acc ->
            runCatching {
                drive.uploadSmall(acc, DriveFileMetadata(name = "${manifest.id}.cmmanifest.backup.json", parents = listOf(cloud.ensurePath(acc, listOf(CHUNK_FOLDER))),
                    appProperties = mapOf(APP_PROP_MANIFEST to manifest.id, APP_PROP_CHUNK to "manifest")), "application/json", json)
            }.onFailure { SafeLog.w("manifest backup failed", it) }
        }
        ctx.job = ctx.job.copy(resultRef = visible.id, destAccountId = primary, bytesDone = size)
        dao.update(ctx.job)
        if (job.operation == TransferOperation.MOVE.name) {
            val localSha = withContext(Dispatchers.IO) { local.openInput(job.sourceRef).use { raw ->
                // Verify every chunk hash against the local file before deleting it.
                val buf = ByteArray(256 * 1024)
                for (c in manifest.chunks) {
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    var left = c.length
                    while (left > 0) { val n = raw.readUpTo(buf, minOf(buf.size.toLong(), left).toInt()); if (n <= 0) throw VerificationFailed("short read"); md.update(buf, 0, n); left -= n }
                    if (md.digest().joinToString("") { "%02x".format(it) } != c.sha256) throw VerificationFailed("Chunk ${c.index} verification failed; the local file was kept")
                }
                true
            } }
            if (localSha) local.delete(job.sourceRef)
        }
    }

    private suspend fun downloadChunked(ctx: Ctx) {
        val job = ctx.job
        val manifest = loadManifest(job)
        val problems = manifest.validate()
        if (problems.isNotEmpty() || !manifest.isComplete()) throw IOException("Manifest is incomplete: ${problems.joinToString()}")
        val parent = localTargetFolder(ctx)
        val target = uniqueLocalFile(job.destTreeUri!!, parent, manifest.fileName, manifest.mimeType)
        ctx.job = ctx.job.copy(resultRef = target, bytesDone = 0, totalBytes = manifest.totalSize)
        dao.update(ctx.job)
        local.openOutput(target).use { out ->
            val buf = ByteArray(256 * 1024)
            var done = 0L
            for (c in manifest.chunks) {
                val md = java.security.MessageDigest.getInstance("SHA-256")
                val response = try { drive.download(c.accountId, c.fileId!!) } catch (e: DriveException) {
                    if (e.isNotFound) throw IOException("Chunk ${c.index} is missing from ${c.accountId}") else throw e
                }
                response.use { r ->
                    val input = r.body.byteStream()
                    var got = 0L
                    while (true) {
                        checkInterrupt(ctx)
                        val n = withContext(Dispatchers.IO) { input.read(buf) }
                        if (n < 0) break
                        md.update(buf, 0, n)
                        pace(n)
                        withContext(Dispatchers.IO) { out.write(buf, 0, n) }
                        got += n; done += n
                        progress(ctx, done)
                    }
                    if (got != c.length) throw IOException("Chunk ${c.index} has $got of ${c.length} bytes")
                }
                if (md.digest().joinToString("") { "%02x".format(it) } != c.sha256) throw VerificationFailed("Chunk ${c.index} is corrupted (SHA-256 mismatch)")
            }
        }
    }

    private suspend fun loadManifest(job: TransferEntity): ChunkManifest {
        job.manifestId?.let { id -> chunks.get(id)?.let { return ChunkManifest.fromJson(it.json) } }
        // Recover from the manifest file stored in Drive.
        val account = job.sourceAccountId ?: throw IOException("Manifest not found")
        val text = drive.download(account, job.sourceRef).use { it.body.string() }
        val m = ChunkManifest.fromJson(text)
        chunks.upsert(ChunkManifestEntity(m.id, m.fileName, m.totalSize, m.toJson(), m.isComplete(), "", m.createdAt))
        return m
    }

    // ---- Shared helpers ---------------------------------------------------------------------------

    private suspend fun copyStream(ctx: Ctx, input: InputStream, startOffset: Long, output: () -> java.io.OutputStream) {
        val buf = ByteArray(256 * 1024)
        var done = startOffset
        withContext(Dispatchers.IO) { output() }.use { out ->
            while (true) {
                checkInterrupt(ctx)
                val n = withContext(Dispatchers.IO) { input.read(buf) }
                if (n < 0) break
                pace(n)
                withContext(Dispatchers.IO) { out.write(buf, 0, n) }
                done += n
                progress(ctx, done)
            }
        }
        ctx.job = ctx.job.copy(bytesDone = done)
    }

    private suspend fun pace(bytes: Int) {
        val wait = throttle.acquire(bytes)
        if (wait > 0) delay(wait)
    }

    private suspend fun progress(ctx: Ctx, done: Long) {
        ctx.meter.record(done)
        val t = now()
        if (t - ctx.lastSave < 700) return
        ctx.lastSave = t
        ctx.job = ctx.job.copy(bytesDone = done, speedBps = ctx.meter.bytesPerSecond(), updatedAt = t)
        dao.setProgress(ctx.job.id, done, ctx.job.speedBps, t)
    }

    /** Pause/cancel are requested by changing the row status; checked between buffers. */
    private suspend fun checkInterrupt(ctx: Ctx) {
        when (val s = dao.status(ctx.job.id)?.let { TransferStatus.valueOf(it) }) {
            TransferStatus.PAUSED, TransferStatus.CANCELLED -> throw TransferInterrupted(s)
            null -> throw TransferInterrupted(TransferStatus.CANCELLED)
            else -> Unit
        }
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var left = bytes
        val scratch = ByteArray(64 * 1024)
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) { left -= skipped; continue }
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (n < 0) throw IOException("Source is shorter than expected")
            left -= n
        }
    }

    private fun now() = System.currentTimeMillis()
}
