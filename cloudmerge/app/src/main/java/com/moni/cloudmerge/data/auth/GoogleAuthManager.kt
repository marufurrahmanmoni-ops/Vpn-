package com.moni.cloudmerge.data.auth

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.db.AccountDao
import com.moni.cloudmerge.data.drive.ReauthRequiredException
import com.moni.cloudmerge.data.drive.TokenProvider
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.model.DriveAccess
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google OAuth 2.0 through Google Play services' AuthorizationClient (the officially supported
 * Android flow; no client secret, no password, no backend). The app never sees a password and
 * never stores a refresh token: Play services keeps the grant and hands out short-lived access
 * tokens, which are cached in memory only.
 *
 * Accounts must exist on the device (Settings > Accounts) for the chooser to offer them.
 */
@Singleton
class GoogleAuthManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountDao: AccountDao,
    private val own: OwnClientAuth,
) : TokenProvider {

    private data class CachedToken(val token: String, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, CachedToken>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val client get() = Identity.getAuthorizationClient(context)

    sealed interface Outcome {
        data class Authorized(val accessToken: String, val email: String?) : Outcome
        /** The user must interact (choose account / consent): launch with an IntentSender launcher. */
        data class NeedsUi(val pendingIntent: PendingIntent) : Outcome
    }

    private fun request(email: String?, selectAccount: Boolean, access: DriveAccess): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(scopesFor(access))
            .apply {
                email?.let { setAccount(Account(it, "com.google")) }
                if (selectAccount) setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            }
            .build()

    /** Starts adding a new account: always shows the account chooser so a different account can be picked. */
    suspend fun beginAddAccount(access: DriveAccess): Outcome = toOutcome(client.authorize(request(email = null, selectAccount = true, access)).await())

    /** Starts re-authorization for a known account (shows consent if needed). */
    suspend fun beginReauthorize(email: String, access: DriveAccess): Outcome = toOutcome(client.authorize(request(email, selectAccount = false, access)).await())

    /** Completes a flow after the IntentSender returned. */
    fun completeFromIntent(data: Intent?): Outcome.Authorized {
        val result = client.getAuthorizationResultFromIntent(data)
        val token = result.accessToken ?: error("Google returned no access token")
        return Outcome.Authorized(token, result.toGoogleSignInAccount()?.email)
    }

    fun remember(accountId: String, token: String) {
        cache[accountId] = CachedToken(token, System.currentTimeMillis() + TOKEN_TTL_MS)
    }

    private fun toOutcome(r: AuthorizationResult): Outcome =
        if (r.hasResolution()) Outcome.NeedsUi(r.pendingIntent!!)
        else Outcome.Authorized(r.accessToken ?: error("no access token"), r.toGoogleSignInAccount()?.email)

    /**
     * Silent token for background work. When Google needs user interaction (consent revoked,
     * password changed, account removed from device) the account is marked NEEDS_REAUTH.
     */
    override suspend fun accessToken(accountId: String): String {
        cache[accountId]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.token }
        if (own.hasCredential(accountId)) return ownToken(accountId)
        val mutex = locks.getOrPut(accountId) { Mutex() }
        return mutex.withLock {
            cache[accountId]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return@withLock it.token }
            val entity = accountDao.get(accountId)
            val email = entity?.email ?: accountId
            val result = try {
                client.authorize(request(email, selectAccount = false, DriveAccess.of(entity?.access))).await()
            } catch (e: Exception) {
                SafeLog.w("silent authorization failed", e)
                throw java.io.IOException("Google authorization unavailable: ${e.javaClass.simpleName}", e)
            }
            if (result.hasResolution() || result.accessToken == null) {
                accountDao.setAuthState(accountId, AuthState.NEEDS_REAUTH.name)
                throw ReauthRequiredException(accountId)
            }
            accountDao.setAuthState(accountId, AuthState.OK.name)
            remember(accountId, result.accessToken!!)
            result.accessToken!!
        }
    }

    /** Accounts connected with the user's own OAuth client refresh through oauth2.googleapis.com. */
    private suspend fun ownToken(accountId: String): String = try {
        own.accessToken(accountId).also { accountDao.setAuthState(accountId, AuthState.OK.name) }
    } catch (e: InvalidGrantException) {
        SafeLog.w("own-client grant rejected", e)
        accountDao.setAuthState(accountId, AuthState.NEEDS_REAUTH.name)
        throw ReauthRequiredException(accountId)
    }

    // ---- Extra scopes (Google Photos upload) ----------------------------------------------------

    private val scopedCache = ConcurrentHashMap<String, CachedToken>()

    /** Starts asking [email] for [scope] (shows Google's consent screen if not granted yet). */
    suspend fun beginScope(email: String, scope: String): Outcome =
        toOutcome(client.authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scope))).setAccount(Account(email, "com.google")).build()).await())

    fun rememberScoped(accountId: String, scope: String, token: String) {
        scopedCache["$scope|${accountId.lowercase()}"] = CachedToken(token, System.currentTimeMillis() + TOKEN_TTL_MS)
    }

    fun dropScoped(accountId: String, scope: String) { scopedCache.remove("$scope|${accountId.lowercase()}") }

    /** True when [scope] can be used for [accountId] without asking the user again (Play services: checked silently). */
    suspend fun hasScope(accountId: String, scope: String): Boolean =
        if (own.hasCredential(accountId)) own.hasScope(accountId, scope) else runCatching { scopedToken(accountId, scope) }.isSuccess

    /**
     * A token for [scope] for background work. Accounts signed in through the browser use their
     * stored grant (which covers every scope granted); others ask Play services silently.
     * @throws ScopeConsentRequired when the user has to allow it first.
     */
    suspend fun scopedToken(accountId: String, scope: String): String {
        if (own.hasCredential(accountId)) {
            if (!own.hasScope(accountId, scope)) throw ScopeConsentRequired(accountId, scope)
            return ownToken(accountId)
        }
        val k = "$scope|${accountId.lowercase()}"
        scopedCache[k]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.token }
        val email = accountDao.get(accountId)?.email ?: accountId
        val r = client.authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scope))).setAccount(Account(email, "com.google")).build()).await()
        if (r.hasResolution() || r.accessToken == null) throw ScopeConsentRequired(accountId, scope)
        rememberScoped(accountId, scope, r.accessToken!!)
        return r.accessToken!!
    }

    /** Token source for one extra scope, for API clients. */
    fun scopedProvider(scope: String) = object : TokenProvider {
        override suspend fun accessToken(accountId: String) = scopedToken(accountId, scope)
        override suspend fun invalidate(accountId: String, token: String) {
            dropScoped(accountId, scope)
            if (own.hasCredential(accountId)) own.invalidate(accountId)
            else runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }
        }
    }

    override suspend fun invalidate(accountId: String, token: String) {
        cache.remove(accountId)
        if (own.hasCredential(accountId)) { own.invalidate(accountId); return }
        runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }
    }

    /** Secure logout for one account: drop cached token and revoke the app's Drive grant. */
    suspend fun revoke(accountId: String) {
        if (own.hasCredential(accountId)) { cache.remove(accountId); own.revoke(accountId); return }
        val entity = accountDao.get(accountId)
        val email = entity?.email ?: accountId
        cache.remove(accountId)?.let { runCatching { client.clearToken(ClearTokenRequest.builder().setToken(it.token).build()).await() } }
        runCatching {
            client.revokeAccess(RevokeAccessRequest.builder().setAccount(Account(email, "com.google")).setScopes(scopesFor(DriveAccess.of(entity?.access))).build()).await()
        }.onFailure { SafeLog.w("revoke failed", it) }
    }

    fun clearMemory() { cache.clear(); scopedCache.clear(); own.clearMemory() }

    companion object {
        /**
         * Full Drive access is required to browse, move and copy existing files. It is a *restricted*
         * scope: public distribution needs Google OAuth verification + a security assessment.
         * [DriveAccess.LIMITED] uses the non-sensitive `drive.file` scope instead. See docs/PUBLISHING.md.
         */
        val DRIVE_SCOPE = DriveAccess.FULL.scope

        /** Scopes requested through Google Play services; `email` and `profile` are non-sensitive. */
        fun scopesFor(access: DriveAccess) = listOf(Scope(access.scope), Scope("email"), Scope("profile"))
        private const val TOKEN_TTL_MS = 45 * 60 * 1000L // Google access tokens live ~60 min
    }
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}

/** The user has to allow an extra permission (for example Google Photos upload) for this account. */
class ScopeConsentRequired(val accountId: String, val scope: String) : java.io.IOException("Permission needed for $accountId")
