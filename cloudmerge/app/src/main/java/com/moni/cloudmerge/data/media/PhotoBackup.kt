package com.moni.cloudmerge.data.media

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.auth.ScopeConsentRequired
import com.moni.cloudmerge.data.db.MediaBackupDao
import com.moni.cloudmerge.data.db.MediaBackupEntity
import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.drive.ReauthRequiredException
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.data.transfer.TransferWorker
import com.moni.cloudmerge.domain.media.BackupTarget
import com.moni.cloudmerge.domain.media.CameraBackupConfig
import com.moni.cloudmerge.domain.media.CameraBackupPlanner
import com.moni.cloudmerge.domain.media.MediaEntry
import com.moni.cloudmerge.domain.media.MediaRecord
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.domain.transfer.TransferStatus
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The phone's photos and videos. Faked in tests. */
interface MediaSource {
    fun scan(includeVideos: Boolean): List<MediaEntry>
    fun open(uri: String, offset: Long): InputStream
}

/** Reads the phone's media library through MediaStore (no folder picking needed). */
@Singleton
class MediaStoreSource @Inject constructor(@ApplicationContext private val context: Context) : MediaSource {

    /** True when CloudMerge may read photos (all, or the ones the user selected on Android 14+). */
    fun canRead(): Boolean = when {
        Build.VERSION.SDK_INT >= 33 -> granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) ||
            (Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Android 14+: the user allowed only some photos, so new ones are not backed up automatically. */
    fun partialAccess(): Boolean = Build.VERSION.SDK_INT >= 34 && !granted(Manifest.permission.READ_MEDIA_IMAGES) &&
        granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    /** Keeps the location stored in photos (Android removes it otherwise). */
    private val original get() = granted(Manifest.permission.ACCESS_MEDIA_LOCATION)

    override fun scan(includeVideos: Boolean): List<MediaEntry> {
        if (!canRead()) return emptyList()
        val out = ArrayList<MediaEntry>()
        query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, out)
        if (includeVideos) query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, out)
        return out
    }

    private fun query(collection: Uri, video: Boolean, out: MutableList<MediaEntry>) {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        context.contentResolver.query(collection, cols, "${MediaStore.MediaColumns.IS_PENDING} = 0", null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                var uri = ContentUris.withAppendedId(collection, id)
                if (original) uri = runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
                val added = c.getLong(5) * 1000
                val taken = c.getLong(4).takeIf { it > 0 } ?: added
                out += MediaEntry(
                    // Images and videos have separate id spaces; keep them apart.
                    id = if (video) -id else id,
                    uri = uri.toString(), name = c.getString(1) ?: "media-$id", mime = c.getString(2) ?: if (video) "video/mp4" else "image/jpeg",
                    size = c.getLong(3), dateTaken = taken, modified = c.getLong(6) * 1000, bucket = c.getString(7) ?: "", isVideo = video,
                )
            }
        }
    }

    override fun open(uri: String, offset: Long): InputStream {
        val input = context.contentResolver.openInputStream(Uri.parse(uri)) ?: throw IOException("Cannot read photo")
        var left = offset
        while (left > 0) { val s = input.skip(left); if (s <= 0) break; left -= s }
        return input
    }

    /** Phone albums ("Camera", "Screenshots", "WhatsApp Images"…) with item counts. */
    fun albums(includeVideos: Boolean): List<Pair<String, Int>> =
        scan(includeVideos).groupingBy { it.bucket }.eachCount().toList().sortedByDescending { it.second }
}

data class PhotoBackupReport(
    val scanned: Int = 0,
    val queuedToDrive: Int = 0,
    val uploadedToPhotos: Int = 0,
    val failed: Int = 0,
    val photosNeedsPermission: Boolean = false,
    val error: String? = null,
)

/**
 * One backup pass: scans the media library, queues Drive uploads through the verified transfer
 * queue (origin PHOTOS) and uploads straight to the chosen Google Photos library.
 */
class PhotoBackupEngine(
    private val media: MediaSource,
    private val dao: MediaBackupDao,
    private val transfers: TransferRepository,
    private val transferDao: TransferDao,
    private val photos: PhotosLibraryApi?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(cfg: CameraBackupConfig, driveFolder: String, onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> }): PhotoBackupReport {
        val entries = media.scan(cfg.includeVideos)
        val records = dao.all().associate { (it.mediaId to it.target) to MediaRecord(it.mediaId, it.target, it.size, it.modified, MediaRecord.State.valueOf(it.state), it.transferId) }
        val lost = records.values.mapNotNull { it.transferId }.filter { id ->
            val s = transferDao.get(id)?.status
            s == null || s == TransferStatus.FAILED.name || s == TransferStatus.CANCELLED.name
        }.toSet()
        val work = CameraBackupPlanner.plan(cfg, entries, records) { it in lost }
        var queued = 0; var uploaded = 0; var failed = 0; var needsPermission = false; var done = 0

        for (w in work.filter { it.target == BackupTarget.Drive }) {
            val e = w.entry
            val item = FileItem(e.uri, e.name, e.mime, false, e.size, e.modified, FileSource.Local(e.uri, e.uri))
            val id = transfers.enqueue(listOf(item), Location.Unified(CameraBackupPlanner.drivePath(driveFolder, e)), TransferOperation.COPY,
                origin = ORIGIN, startQueue = false).firstOrNull()
            dao.upsert(MediaBackupEntity(e.id, w.target.key, e.name, e.size, e.modified, MediaRecord.State.QUEUED.name, transferId = id, updatedAt = clock()))
            queued++
        }
        if (queued > 0) transfers.startQueue()

        val toPhotos = work.filter { it.target is BackupTarget.Photos }
        for (w in toPhotos) {
            val account = (w.target as BackupTarget.Photos).accountId
            val e = w.entry
            val api = photos ?: break
            try {
                val token = api.upload(account, e.name, e.mime, e.size, { off -> media.open(e.uri, off) })
                val itemId = api.create(account, token, e.name)
                dao.upsert(MediaBackupEntity(e.id, w.target.key, e.name, e.size, e.modified, MediaRecord.State.DONE.name, remoteId = itemId, updatedAt = clock()))
                uploaded++
            } catch (x: ScopeConsentRequired) {
                needsPermission = true; break
            } catch (x: ReauthRequiredException) {
                needsPermission = true; break
            } catch (x: PhotosException) {
                // 4xx: Google refuses this file (format, size): don't retry it forever.
                val state = if (x.code in 400..499 && x.code != 429) MediaRecord.State.SKIPPED else MediaRecord.State.FAILED
                dao.upsert(MediaBackupEntity(e.id, w.target.key, e.name, e.size, e.modified, state.name, error = x.message, updatedAt = clock()))
                failed++
            } catch (x: IOException) {
                dao.upsert(MediaBackupEntity(e.id, w.target.key, e.name, e.size, e.modified, MediaRecord.State.FAILED.name, error = x.message, updatedAt = clock()))
                failed++
            }
            onProgress(++done, toPhotos.size)
        }
        return PhotoBackupReport(entries.size, queued, uploaded, failed, needsPermission)
    }

    /** Called by the transfer worker: a Drive backup upload finished and was verified. */
    suspend fun onTransferCompleted(transferId: Long) {
        val r = dao.byTransfer(transferId) ?: return
        val t = transferDao.get(transferId) ?: return
        if (t.origin != ORIGIN) return
        dao.upsert(r.copy(state = MediaRecord.State.DONE.name, remoteId = t.resultRef, updatedAt = clock()))
    }

    companion object { const val ORIGIN = "PHOTOS" }
}

@Singleton
class PhotoBackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    val source: MediaStoreSource,
    private val dao: MediaBackupDao,
    private val transfers: TransferRepository,
    private val transferDao: TransferDao,
    private val auth: GoogleAuthManager,
    http: OkHttpClient,
) {
    private val photos = PhotosLibraryApi(http, auth.scopedProvider(PhotosLibraryApi.SCOPE))
    val engine = PhotoBackupEngine(source, dao, transfers, transferDao, photos)

    private val _last = MutableStateFlow<PhotoBackupReport?>(null)
    val lastReport: StateFlow<PhotoBackupReport?> = _last
    internal fun report(r: PhotoBackupReport) { _last.value = r }

    fun counts(target: String) = dao.observeCounts(target)

    fun config(s: AppSettings) = CameraBackupConfig(
        includeVideos = s.photoBackupVideos, buckets = s.photoBackupBuckets, since = s.photoBackupSince,
        drive = s.photoBackupDrive, photosAccountId = s.photoBackupPhotosAccount,
    )

    private fun constraints(s: AppSettings) = Constraints.Builder()
        .setRequiredNetworkType(if (s.photoBackupWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(s.photoBackupChargingOnly)
        .setRequiresBatteryNotLow(true)
        .build()

    /** Watches for new photos (MediaStore change trigger) and also runs every few hours as a fallback. */
    suspend fun schedule(s: AppSettings? = null) {
        val cfg = s ?: settings.current()
        val wm = WorkManager.getInstance(context)
        if (!cfg.photoBackupEnabled || !source.canRead()) {
            wm.cancelUniqueWork(PERIODIC); wm.cancelUniqueWork(WATCH); return
        }
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<PhotoBackupWorker>(6, TimeUnit.HOURS).setConstraints(constraints(cfg)).addTag(TAG).build())
        watch(cfg, ExistingWorkPolicy.REPLACE)
    }

    internal fun watch(cfg: AppSettings, policy: ExistingWorkPolicy) {
        val c = Constraints.Builder()
            .setRequiredNetworkType(if (cfg.photoBackupWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(cfg.photoBackupChargingOnly)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .apply { if (cfg.photoBackupVideos) addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true) }
            .setTriggerContentUpdateDelay(20, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(10, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WATCH, policy,
            OneTimeWorkRequestBuilder<PhotoBackupWorker>().setConstraints(c).addTag(TAG).addTag(WATCH).build())
    }

    suspend fun runNow() {
        val cfg = settings.current()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<PhotoBackupWorker>().setConstraints(constraints(cfg)).addTag(TAG).build())
    }

    /** Secure logout / reset: forget what was backed up (files in the cloud stay). */
    suspend fun reset() {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(PERIODIC); wm.cancelUniqueWork(WATCH); wm.cancelUniqueWork(NOW)
        dao.clear()
    }

    companion object {
        const val TAG = "photo-backup"
        const val PERIODIC = "photo-backup-periodic"
        const val WATCH = "photo-backup-watch"
        const val NOW = "photo-backup-now"
    }
}

@HiltWorker
class PhotoBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repo: PhotoBackupRepository,
    private val settings: SettingsRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val s = settings.current()
        if (!s.photoBackupEnabled || !repo.source.canRead()) return Result.success()
        TransferWorker.ensureChannels(applicationContext)
        runCatching { setForeground(info(0, 0)) }
        val report = try {
            repo.engine.run(repo.config(s), s.photoBackupDriveFolder) { done, total -> runCatching { setForeground(info(done, total)) } }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            SafeLog.w("photo backup failed", e)
            PhotoBackupReport(error = e.message ?: e.javaClass.simpleName)
        }
        repo.report(report)
        // Keep watching for the next new photo.
        if (tags.contains(PhotoBackupRepository.WATCH)) repo.watch(s, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    private fun info(done: Int, total: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, TransferWorker.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.pb_notification))
            .apply { if (total > 0) setContentText("$done / $total").setProgress(total, done, false) else setProgress(0, 0, true) }
            .setOngoing(true)
            .setContentIntent(TransferWorker.openApp(applicationContext))
            .build()
        return ForegroundInfo(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object { private const val NOTIFICATION = 41_000 }
}
