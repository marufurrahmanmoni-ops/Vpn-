package com.moni.cloudmerge.data.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.moni.cloudmerge.MainActivity
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.Format
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.backup.BackupCompletion
import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.drive.DriveException
import com.moni.cloudmerge.data.drive.ReauthRequiredException
import com.moni.cloudmerge.data.settings.NetworkPolicy
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.domain.transfer.TransferInterrupted
import com.moni.cloudmerge.domain.transfer.TransferStatus
import com.moni.cloudmerge.domain.transfer.VerificationFailed
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Starts the queue worker. Unique work chain: one runner at a time, new requests append. */
@Singleton
class TransferScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) {
    suspend fun kick(at: Long = 0) {
        val s = settings.current()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (s.network == NetworkPolicy.WIFI_ONLY) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val delayMs = (at - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setConstraints(constraints)
            .apply { if (delayMs > 0) setInitialDelay(delayMs, TimeUnit.MILLISECONDS) else setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .addTag(TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            if (delayMs > 0) "$UNIQUE-scheduled" else UNIQUE,
            if (delayMs > 0) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }

    /** Waits for Wi-Fi before running jobs that are restricted to unmetered networks. */
    fun kickWhenUnmetered() {
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .addTag(TAG).build()
        WorkManager.getInstance(context).enqueueUniqueWork("$UNIQUE-wifi", ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val UNIQUE = "cloudmerge-transfers"
        const val TAG = "transfers"
    }
}

/**
 * Runs the persisted queue with N parallel transfers, as a foreground (dataSync) worker so long
 * transfers survive the app being closed. Network failures retry with backoff; the queue state
 * lives in Room, so nothing is lost if the process dies.
 */
@HiltWorker
class TransferWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: TransferDao,
    private val engine: TransferEngine,
    private val settings: SettingsRepository,
    private val scheduler: TransferScheduler,
    private val backupCompletion: BackupCompletion,
    private val syncTasks: com.moni.cloudmerge.data.sync.SyncRepository,
    private val photoBackup: com.moni.cloudmerge.data.media.PhotoBackupRepository,
) : CoroutineWorker(context, params) {

    private val nm = context.getSystemService(NotificationManager::class.java)

    override suspend fun doWork(): Result {
        ensureChannels(applicationContext)
        dao.requeueInterrupted()
        runCatching { setForeground(foregroundInfo("Preparing transfers…", 0, 0)) }
            .onFailure { SafeLog.w("foreground not allowed now; continuing in background", it) }

        val s = settings.current()
        val concurrency = s.transferConcurrency.coerceIn(1, 8)
        var skippedForWifi = false
        val completed = java.util.concurrent.atomic.AtomicInteger()
        val failed = java.util.concurrent.atomic.AtomicInteger()
        coroutineScope {
            val gate = Semaphore(concurrency)
            val running = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            while (true) {
                if (isStopped) break
                val now = System.currentTimeMillis()
                val metered = isMetered()
                val candidates = dao.nextQueued(now, concurrency * 4).filter { it.id !in running }
                val runnable = candidates.filter { !(it.wifiOnly && metered) }
                if (candidates.isNotEmpty() && runnable.isEmpty()) skippedForWifi = true
                if (runnable.isEmpty()) {
                    if (running.isEmpty()) break
                    delay(500); continue
                }
                for (job in runnable) {
                    if (!gate.tryAcquire()) break
                    running += job.id
                    launch {
                        try {
                            engine.execute(job)
                            completed.incrementAndGet()
                            backupCompletion.onTransferCompleted(job.id)
                            runCatching { syncTasks.onTransferCompleted(job.id) }.onFailure { SafeLog.w("sync bookkeeping failed", it) }
                            runCatching { photoBackup.engine.onTransferCompleted(job.id) }.onFailure { SafeLog.w("photo backup bookkeeping failed", it) }
                        } catch (e: TransferInterrupted) {
                            // status already set by the user (paused / cancelled)
                        } catch (e: CancellationException) {
                            dao.setStatus(job.id, TransferStatus.QUEUED.name, null, System.currentTimeMillis())
                            throw e
                        } catch (e: Throwable) {
                            failed.incrementAndGet()
                            handleFailure(job.id, job.attempts + 1, e)
                        } finally {
                            running -= job.id
                            gate.release()
                            updateNotification()
                        }
                    }
                }
                delay(300)
            }
        }
        if (skippedForWifi) scheduler.kickWhenUnmetered()
        dao.nextScheduledTime(System.currentTimeMillis())?.let { scheduler.kick(it) }
        if (s.notifyTransfers && (completed.get() + failed.get()) > 0) notifyDone(completed.get(), failed.get())
        return Result.success()
    }

    private suspend fun handleFailure(id: Long, attempts: Int, e: Throwable) {
        val now = System.currentTimeMillis()
        val message = e.message?.take(300) ?: e.javaClass.simpleName
        when {
            e is ReauthRequiredException -> dao.setStatus(id, TransferStatus.FAILED.name, "Account needs to sign in again", now)
            e is VerificationFailed -> dao.setStatus(id, TransferStatus.FAILED.name, "Verification failed: $message (source kept)", now)
            e is DriveException && e.isQuotaFull -> dao.setStatus(id, TransferStatus.FAILED.name, "Destination storage is full", now)
            // Network problem: automatic retry with growing delay (up to 8 attempts).
            (e is IOException && e !is DriveException) && attempts < 8 -> {
                val wait = (30_000L shl (attempts - 1).coerceAtMost(5))
                dao.get(id)?.let { dao.update(it.copy(status = TransferStatus.QUEUED.name, scheduledAt = now + wait, error = "Retrying: $message", attempts = attempts, updatedAt = now)) }
                scheduler.kick(now + wait)
            }
            else -> dao.setStatus(id, TransferStatus.FAILED.name, message, now)
        }
        SafeLog.w("transfer $id failed", e)
    }

    private fun isMetered(): Boolean {
        val cm = applicationContext.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private suspend fun updateNotification() {
        val active = dao.nextQueued(Long.MAX_VALUE, 100).size
        runCatching { setForeground(foregroundInfo("$active transfer(s) remaining", 0, 0)) }
    }

    private fun foregroundInfo(text: String, done: Int, max: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.notif_transfers_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, done, max == 0)
            .setContentIntent(openApp(applicationContext))
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(NOTIF_ID, n)
    }

    private fun notifyDone(completed: Int, failed: Int) {
        val n: Notification = NotificationCompat.Builder(applicationContext, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.notif_done_title))
            .setContentText(applicationContext.getString(R.string.notif_done_text, completed, failed))
            .setAutoCancel(true)
            .setContentIntent(openApp(applicationContext))
            .build()
        runCatching { nm.notify(NOTIF_DONE_ID, n) }
    }

    companion object {
        const val CHANNEL_PROGRESS = "transfers"
        const val CHANNEL_DONE = "transfers_done"
        const val NOTIF_ID = 4101
        const val NOTIF_DONE_ID = 4102

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, context.getString(R.string.channel_transfers_done), NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        @Suppress("unused")
        fun speedText(bps: Long) = Format.speed(bps)
    }
}
