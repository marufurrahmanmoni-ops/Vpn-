package com.moni.cloudmerge.data.rclone

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.auth.KeystoreSecretStore
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.data.transfer.TransferWorker
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.model.MimeKinds
import com.moni.cloudmerge.domain.transfer.TransferOperation
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** A provider the user can add, and the fields rclone needs for it. */
data class CloudType(val type: String, val label: String, val oauth: Boolean, val fields: List<Field>) {
    data class Field(val key: String, val labelRes: Int, val secret: Boolean = false, val optional: Boolean = false, val default: String = "")
}

@Singleton
class RcloneRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: KeystoreSecretStore,
) {
    private val base get() = File(context.noBackupFilesDir, "rclone")

    val client: RcloneClient by lazy {
        RcloneClient(
            binary = File(context.applicationInfo.nativeLibraryDir, "librclone.so"),
            configFile = File(base, "rclone.conf"),
            configPassword = ::configPassword,
            workDir = File(base, "work"),
        )
    }

    /** Folder for files on their way between a cloud and the phone (cleared after each job). */
    fun stagingDir(): File = File(context.cacheDir, "rclone-staging").apply { mkdirs() }

    private fun configPassword(): String = secrets.read(PASS) ?: run {
        val p = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        secrets.write(PASS, p); p
    }

    /** Secure logout: delete every remote (with its tokens) and the password. */
    fun wipe() {
        base.deleteRecursively()
        stagingDir().deleteRecursively()
        secrets.write(PASS, null)
    }

    fun enqueue(job: RcloneJob) {
        val request = OneTimeWorkRequestBuilder<RcloneWorker>().setInputData(job.toData()).addTag(RcloneWorker.TAG).build()
        WorkManager.getInstance(context).enqueue(request)
    }

    companion object {
        private const val PASS = "rclone-config-password"

        val TYPES = listOf(
            CloudType("onedrive", "Microsoft OneDrive", oauth = true, fields = emptyList()),
            CloudType("dropbox", "Dropbox", oauth = true, fields = emptyList()),
            CloudType("pcloud", "pCloud", oauth = true, fields = emptyList()),
            CloudType("box", "Box", oauth = true, fields = emptyList()),
            CloudType("mega", "MEGA", oauth = false, fields = listOf(
                CloudType.Field("user", R.string.rc_email), CloudType.Field("pass", R.string.rc_password, secret = true))),
            CloudType("sftp", "SFTP", oauth = false, fields = listOf(
                CloudType.Field("host", R.string.rc_host), CloudType.Field("user", R.string.rc_user),
                CloudType.Field("pass", R.string.rc_password, secret = true), CloudType.Field("port", R.string.rc_port, optional = true, default = "22"))),
            CloudType("ftp", "FTP", oauth = false, fields = listOf(
                CloudType.Field("host", R.string.rc_host), CloudType.Field("user", R.string.rc_user),
                CloudType.Field("pass", R.string.rc_password, secret = true), CloudType.Field("port", R.string.rc_port, optional = true, default = "21"),
                CloudType.Field("explicit_tls", R.string.rc_explicit_tls, optional = true, default = "true"))),
            CloudType("webdav", "WebDAV / Nextcloud", oauth = false, fields = listOf(
                CloudType.Field("url", R.string.rc_url), CloudType.Field("user", R.string.rc_user, optional = true),
                CloudType.Field("pass", R.string.rc_password, secret = true, optional = true))),
        )
    }
}

/** A queued copy between an rclone remote and the phone or the Unified Drive. */
data class RcloneJob(
    val kind: Kind,
    val remote: String,
    val remotePath: String,
    val name: String,
    val localTreeUri: String? = null,
    val localDocumentUri: String? = null,     // download: target folder; upload: source file
    val unifiedPath: String? = null,          // TO_UNIFIED: destination folder ("a/b")
) {
    enum class Kind { DOWNLOAD_TO_PHONE, UPLOAD_FROM_PHONE, TO_UNIFIED }

    fun toData(): Data = workDataOf(
        "kind" to kind.name, "remote" to remote, "remotePath" to remotePath, "name" to name,
        "tree" to localTreeUri, "doc" to localDocumentUri, "unified" to unifiedPath,
    )

    companion object {
        fun from(d: Data) = RcloneJob(
            Kind.valueOf(d.getString("kind")!!), d.getString("remote")!!, d.getString("remotePath")!!, d.getString("name")!!,
            d.getString("tree"), d.getString("doc"), d.getString("unified"),
        )
    }
}

/**
 * Runs one [RcloneJob] in the foreground. Files pass through the app's private staging folder:
 * rclone verifies the cloud side (size and hash), then CloudMerge copies to the phone folder or
 * queues a verified upload to the Unified Drive. Staging copies are always deleted.
 */
@HiltWorker
class RcloneWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repo: RcloneRepository,
    private val local: LocalFileRepository,
    private val transfers: TransferRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val job = RcloneJob.from(inputData)
        TransferWorker.ensureChannels(applicationContext)
        runCatching { setForeground(info(job.name, 0, 0)) }
        val staging = File(repo.stagingDir(), "${id}_${LocalFileRepository.sanitize(job.name)}")
        val rc = repo.client
        // rclone reports progress from its log-reader thread; publish it from this worker's scope.
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext())
        val progress: (RcloneProgress) -> Unit = { p -> scope.launch { report(job, p) } }
        return try {
            val remote = RcloneClient.target(job.remote, job.remotePath)
            when (job.kind) {
                RcloneJob.Kind.DOWNLOAD_TO_PHONE -> {
                    rc.copyFile(remote, staging.absolutePath, progress)
                    val parent = job.localDocumentUri ?: error("No folder")
                    val target = local.createFile(parent, job.name, MimeKinds.guessMime(job.name))
                    staging.inputStream().use { input -> local.openOutput(target).use { input.copyTo(it, 256 * 1024) } }
                }
                RcloneJob.Kind.UPLOAD_FROM_PHONE -> {
                    val src = job.localDocumentUri ?: error("No file")
                    local.openInput(src).use { input -> staging.outputStream().use { input.copyTo(it, 256 * 1024) } }
                    rc.copyFile(staging.absolutePath, remote, progress)
                }
                RcloneJob.Kind.TO_UNIFIED -> {
                    // Downloaded into the inbox; the transfer engine uploads, verifies and then deletes it.
                    val inbox = local.newInboxFile(job.name)
                    rc.copyFile(remote, inbox.absolutePath, progress)
                    val uri = android.net.Uri.fromFile(inbox).toString()
                    val item = FileItem(uri, job.name, MimeKinds.guessMime(job.name), false, inbox.length(), inbox.lastModified(), FileSource.Local(uri, uri))
                    transfers.enqueue(listOf(item), Location.Unified(job.unifiedPath.orEmpty().split('/').filter { it.isNotEmpty() }), TransferOperation.COPY, origin = "RCLONE")
                }
            }
            Result.success(workDataOf("name" to job.name))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            SafeLog.w("rclone job failed", e)
            Result.failure(workDataOf("name" to job.name, "error" to (e.message ?: e.javaClass.simpleName)))
        } finally {
            staging.delete()
        }
    }

    private suspend fun report(job: RcloneJob, p: RcloneProgress) {
        setProgress(workDataOf("name" to job.name, "bytes" to p.bytes, "total" to p.totalBytes, "speed" to p.speed))
        runCatching { setForeground(info(job.name, p.bytes, p.totalBytes)) }
    }

    private fun info(name: String, done: Long, total: Long): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, TransferWorker.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name)
            .setOngoing(true)
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0)
            .setContentIntent(TransferWorker.openApp(applicationContext))
            .build()
        return ForegroundInfo(NOTIFICATION + (id.hashCode() and 0xffff), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val TAG = "rclone"
        private const val NOTIFICATION = 40_000
    }
}
