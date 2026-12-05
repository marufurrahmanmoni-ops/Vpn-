package com.moni.pocketmed.model

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.moni.pocketmed.PocketMedApp
import com.moni.pocketmed.R
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Downloads one catalog model with resume (HTTP Range), then verifies it:
 * SHA-256 against the Hugging Face LFS hash when the Hub returns one, otherwise exact byte size,
 * plus the LiteRT-LM file header. Network errors return Result.retry() so WorkManager resumes later.
 */
class DownloadWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private val container get() = (applicationContext as PocketMedApp).container

    override suspend fun doWork(): Result {
        val spec = ModelCatalog.byId(inputData.getString(KEY_MODEL_ID) ?: return Result.failure())
            ?: return Result.failure(workDataOf(KEY_ERROR to "Unknown model"))
        val repo = container.models
        val part = repo.partFile(spec)
        val token = container.settings.hfToken()

        if (spec.gated && token == null) {
            return Result.failure(workDataOf(
                KEY_ERROR to "This model is gated. Add your Hugging Face token and accept the licence at ${spec.pageUrl}",
                KEY_GATED to true,
            ))
        }

        runCatching { setForeground(foregroundInfo(spec, 0, spec.sizeBytes, 0)) }

        // Expected SHA-256: pinned in the catalog (mirrors), else the Hub's LFS metadata.
        // With neither, verification falls back to the exact byte size.
        val remote = if (spec.pinnedSha256 != null) null else runCatching {
            container.hfApi.listFiles(spec.repo, token, spec.revision).firstOrNull { it.path == spec.fileName }
        }
        remote?.exceptionOrNull()?.let { e ->
            if (e is GatedModelException) return gatedFailure(spec)
        }
        val expectedSha = spec.pinnedSha256 ?: remote?.getOrNull()?.sha256
        val expectedSize = remote?.getOrNull()?.size?.takeIf { it > 0 } ?: spec.sizeBytes

        var lastBytes = if (part.exists()) part.length() else 0L
        var lastTime = System.nanoTime()
        var speed = 0L
        try {
            container.downloader.download(spec.url, part, token, expectedSize) { done, total ->
                val now = System.nanoTime()
                val dt = (now - lastTime) / 1e9
                if (dt >= 1.0) {
                    val inst = ((done - lastBytes) / dt).toLong()
                    speed = if (speed == 0L) inst else (speed * 0.7 + inst * 0.3).toLong()
                    lastBytes = done; lastTime = now
                }
                setProgressAsync(workDataOf(
                    KEY_DONE to done, KEY_TOTAL to total, KEY_SPEED to speed, KEY_PHASE to PHASE_DOWNLOAD,
                ))
                notify(spec, done, total, speed)
            }
        } catch (e: CancellationException) {
            throw e // paused by the user: keep the .part file
        } catch (e: GatedModelException) {
            return gatedFailure(spec)
        } catch (e: HttpStatusException) {
            return if (e.code in 500..599 || e.code == 429) retryOrFail(e.message)
            else Result.failure(workDataOf(KEY_ERROR to (e.message ?: "HTTP error")))
        } catch (e: IOException) {
            return retryOrFail(e.message ?: "Network error")
        }

        // ---- Verification ----
        setProgress(workDataOf(KEY_DONE to 0L, KEY_TOTAL to expectedSize, KEY_PHASE to PHASE_VERIFY))
        try {
            ModelRepository.checkLiteRtLmHeader(part)
        } catch (e: IOException) {
            return Result.failure(workDataOf(KEY_ERROR to (e.message ?: "Corrupted file")))
        }
        var integrity = "size-only"
        var actualSha: String? = null
        if (expectedSha != null) {
            actualSha = FileHash.sha256(part) { d, t ->
                setProgressAsync(workDataOf(KEY_DONE to d, KEY_TOTAL to t, KEY_PHASE to PHASE_VERIFY))
            }
            if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                part.delete()
                return Result.failure(workDataOf(KEY_ERROR to "Integrity check failed (SHA-256 mismatch). The corrupted file was deleted; please download again."))
            }
            integrity = "verified"
        }
        val dest = repo.finalFile(spec)
        if (!part.renameTo(dest)) return Result.failure(workDataOf(KEY_ERROR to "Could not move the model into place"))
        repo.writeMeta(
            ModelMeta(
                id = spec.id, displayName = spec.displayName, fileName = spec.fileName,
                sizeBytes = dest.length(), sha256 = actualSha, integrity = integrity,
                source = spec.pageUrl, installedAt = System.currentTimeMillis(),
                modalities = spec.modalities.map { it.name }, medical = spec.medical,
            )
        )
        return Result.success()
    }

    private fun gatedFailure(spec: ModelSpec) = Result.failure(workDataOf(
        KEY_ERROR to "Access denied by Hugging Face. Open ${spec.pageUrl}, accept the licence with the same account as your token, then try again.",
        KEY_GATED to true,
    ))

    private suspend fun retryOrFail(msg: String?): Result =
        if (runAttemptCount < 8) {
            setProgress(workDataOf(KEY_ERROR to (msg ?: "Network error")))
            Result.retry()
        } else Result.failure(workDataOf(KEY_ERROR to "Download interrupted: $msg. Tap Resume to continue."))

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val spec = ModelCatalog.byId(inputData.getString(KEY_MODEL_ID) ?: "") ?: ModelCatalog.MEDGEMMA_2_E4B
        return foregroundInfo(spec, 0, spec.sizeBytes, 0)
    }

    private var lastNotify = 0L
    private fun notify(spec: ModelSpec, done: Long, total: Long, speed: Long) {
        val now = System.currentTimeMillis()
        if (now - lastNotify < 1000) return
        lastNotify = now
        runCatching { setForegroundAsync(foregroundInfo(spec, done, total, speed)) }
    }

    private fun foregroundInfo(spec: ModelSpec, done: Long, total: Long, speed: Long): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Model downloads", NotificationManager.IMPORTANCE_LOW)
        )
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val cancel = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Downloading ${spec.displayName}")
            .setContentText("$pct% · ${com.moni.pocketmed.core.device.formatBytes(speed)}/s")
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Pause", cancel)
            .build()
        return ForegroundInfo(NOTIFICATION_ID + spec.id.hashCode() % 1000, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val KEY_MODEL_ID = "model_id"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SPEED = "speed"
        const val KEY_PHASE = "phase"
        const val KEY_ERROR = "error"
        const val KEY_GATED = "gated"
        const val PHASE_DOWNLOAD = "download"
        const val PHASE_VERIFY = "verify"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 4200
    }
}
