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
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.db.AccountDao
import com.moni.cloudmerge.data.db.CachedFileDao
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.DriveException
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.toEntity
import com.moni.cloudmerge.domain.model.AuthState
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the local metadata index (offline browsing, search, analytics, duplicates) current:
 * one full listing per account, then only deltas from the Drive Changes API.
 */
@Singleton
class IndexSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val drive: DriveApi,
    private val accounts: AccountDao,
    private val files: CachedFileDao,
    private val accountRepo: AccountRepository,
) {
    suspend fun syncAccount(accountId: String) {
        val acc = accounts.get(accountId) ?: return
        if (acc.authState != AuthState.OK.name) return
        val token = acc.changesPageToken
        if (token == null || !acc.indexComplete) fullIndex(accountId) else applyChanges(accountId, token)
        runCatching { accountRepo.refreshQuota(accountId) }
    }

    private suspend fun fullIndex(accountId: String) {
        val start = drive.startPageToken(accountId) // taken first so nothing changed during the scan is missed
        var page: String? = null
        do {
            val list = drive.listFiles(accountId, null, page, pageSize = 1000, orderBy = null, corpora = "user")
            files.upsertAll(list.files.map { it.toEntity(accountId, null) })
            page = list.nextPageToken
        } while (page != null)
        accounts.setSyncState(accountId, start, System.currentTimeMillis(), complete = true)
    }

    private suspend fun applyChanges(accountId: String, startToken: String) {
        var token: String? = startToken
        var newStart: String? = null
        try {
            while (token != null) {
                val list = drive.changes(accountId, token)
                for (c in list.changes) {
                    val id = c.fileId ?: continue
                    if (c.removed == true || c.file == null) files.delete(accountId, id)
                    else files.upsertAll(listOf(c.file.toEntity(accountId, null)))
                }
                newStart = list.newStartPageToken ?: newStart
                token = list.nextPageToken
            }
        } catch (e: DriveException) {
            if (e.code == 400 || e.code == 404) { // token expired: rebuild
                SafeLog.w("change token invalid, re-indexing")
                files.deleteAccount(accountId)
                fullIndex(accountId)
                return
            }
            throw e
        }
        accounts.setSyncState(accountId, newStart ?: startToken, System.currentTimeMillis(), complete = true)
    }

    fun schedulePeriodic() {
        val req = PeriodicWorkRequestBuilder<IndexSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("cloudmerge-index", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun syncNow() {
        val req = OneTimeWorkRequestBuilder<IndexSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniqueWork("cloudmerge-index-now", ExistingWorkPolicy.KEEP, req)
    }
}

@HiltWorker
class IndexSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val sync: IndexSync,
    private val accounts: AccountDao,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        var failures = 0
        for (a in accounts.all()) {
            runCatching { sync.syncAccount(a.id) }.onFailure { failures++; SafeLog.w("index sync failed", it) }
        }
        return if (failures > 0 && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
