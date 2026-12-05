package com.moni.cloudmerge.data.repo

import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.db.AccountDao
import com.moni.cloudmerge.data.db.AccountEntity
import com.moni.cloudmerge.data.db.CachedFileDao
import com.moni.cloudmerge.data.db.TransferDao
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.ReauthRequiredException
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.domain.allocation.AccountCapacity
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.model.DriveAccount
import com.moni.cloudmerge.domain.model.StorageQuota
import com.moni.cloudmerge.domain.model.UnifiedQuota
import com.moni.cloudmerge.core.util.SafeLog
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccountRepository @Inject constructor(
    private val dao: AccountDao,
    private val files: CachedFileDao,
    private val transfers: TransferDao,
    private val drive: DriveApi,
    private val auth: GoogleAuthManager,
    private val settings: SettingsRepository,
) {
    val accounts: Flow<List<DriveAccount>> = dao.observeAll().map { list -> list.map { it.toDomain() } }

    /** Combined capacity of every authenticated account that takes part in unified storage. */
    val unifiedQuota: Flow<UnifiedQuota> = combine(accounts, settings.settings) { list, s ->
        val active = list.filter { it.authState == AuthState.OK && !it.excludedFromUnified && it.quota.updatedAt > 0 }
        val limited = active.filter { it.quota.limit != null }
        UnifiedQuota(
            accounts = active.size,
            total = limited.sumOf { it.quota.limit!! },
            used = limited.sumOf { it.quota.usage },
            reserved = limited.sumOf { minOf(s.reserveBytes, (it.quota.limit!! - it.quota.usage).coerceAtLeast(0)) },
        )
    }

    suspend fun all(): List<DriveAccount> = dao.all().map { it.toDomain() }

    /**
     * Registers an account after a successful authorization. Reads the account e-mail and quota from
     * Drive itself, so no profile data is invented.
     */
    suspend fun addAuthorized(token: String, emailHint: String?, access: com.moni.cloudmerge.domain.model.DriveAccess = com.moni.cloudmerge.domain.model.DriveAccess.FULL): DriveAccount {
        val tempId = "pending:" + System.nanoTime()
        auth.remember(tempId, token)
        val about = drive.about(tempId)
        val email = (about.user?.emailAddress ?: emailHint ?: error("Drive did not return the account e-mail")).lowercase()
        auth.remember(email, token)
        val existing = dao.get(email)
        val now = System.currentTimeMillis()
        val q = about.storageQuota
        val entity = AccountEntity(
            id = email,
            email = email,
            displayName = existing?.displayName ?: about.user?.displayName ?: email,
            photoUrl = about.user?.photoLink,
            quotaLimit = q?.limit?.toLongOrNull(),
            quotaUsage = q?.usage?.toLongOrNull() ?: 0,
            usageInDrive = q?.usageInDrive?.toLongOrNull() ?: 0,
            usageInTrash = q?.usageInDriveTrash?.toLongOrNull() ?: 0,
            quotaUpdatedAt = now,
            authState = AuthState.OK.name,
            preferred = existing?.preferred ?: (dao.count() == 0),
            excludedFromUnified = existing?.excludedFromUnified ?: false,
            addedAt = existing?.addedAt ?: now,
            lastSyncAt = existing?.lastSyncAt ?: 0,
            changesPageToken = existing?.changesPageToken,
            indexComplete = existing?.indexComplete ?: false,
            sortIndex = existing?.sortIndex ?: dao.count(),
            access = access.name,
        )
        dao.upsert(entity)
        return entity.toDomain()
    }

    /** Refreshes quotas of every account (max 6 requests at a time, so 100 accounts stay polite). */
    suspend fun refreshAllQuotas(): Map<String, Throwable?> = coroutineScope {
        val gate = Semaphore(6)
        dao.all().map { a -> async { gate.withPermit { a.id to runCatching { refreshQuota(a.id) }.exceptionOrNull() } } }.awaitAll().toMap()
    }

    suspend fun refreshQuota(accountId: String) {
        try {
            val q = drive.about(accountId).storageQuota
            dao.setQuota(
                accountId,
                q?.limit?.toLongOrNull(),
                q?.usage?.toLongOrNull() ?: 0,
                q?.usageInDrive?.toLongOrNull() ?: 0,
                q?.usageInDriveTrash?.toLongOrNull() ?: 0,
                System.currentTimeMillis(),
            )
            dao.setAuthState(accountId, AuthState.OK.name)
        } catch (e: ReauthRequiredException) {
            dao.setAuthState(accountId, AuthState.NEEDS_REAUTH.name)
            throw e
        } catch (e: Exception) {
            SafeLog.w("quota refresh failed", e)
            throw e
        }
    }

    suspend fun rename(id: String, name: String) = dao.rename(id, name.trim().take(60).ifEmpty { id })
    suspend fun setPreferred(id: String) = dao.setPreferred(id)
    suspend fun setExcluded(id: String, excluded: Boolean) = dao.setExcluded(id, excluded)

    /** Removes the account from the app: revokes the grant, deletes cached metadata. Drive files are untouched. */
    suspend fun remove(id: String) {
        auth.revoke(id)
        files.deleteAccount(id)
        dao.delete(id)
    }

    /** Input for the allocation engine, including bytes already promised to queued uploads. */
    suspend fun capacities(): List<AccountCapacity> {
        val pending = transfers.pendingBytesByAccount().associate { it.accountId to it.bytes }
        return dao.all().map {
            AccountCapacity(
                accountId = it.id,
                limit = it.quotaLimit,
                usage = it.quotaUsage,
                usable = it.authState == AuthState.OK.name && !it.excludedFromUnified && it.quotaUpdatedAt > 0,
                preferred = it.preferred,
                pendingBytes = pending[it.id] ?: 0,
            )
        }
    }
}

fun AccountEntity.toDomain() = DriveAccount(
    id = id,
    email = email,
    displayName = displayName,
    photoUrl = photoUrl,
    quota = StorageQuota(quotaLimit, quotaUsage, usageInDrive, usageInTrash, quotaUpdatedAt),
    authState = runCatching { AuthState.valueOf(authState) }.getOrDefault(AuthState.ERROR),
    preferred = preferred,
    excludedFromUnified = excludedFromUnified,
    addedAt = addedAt,
    lastSyncAt = lastSyncAt,
    access = com.moni.cloudmerge.domain.model.DriveAccess.of(access),
)
