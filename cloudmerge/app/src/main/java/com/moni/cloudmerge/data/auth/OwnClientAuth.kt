package com.moni.cloudmerge.data.auth

import android.content.Context
import com.moni.cloudmerge.core.crypto.KeystoreCipher
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.drive.DriveJson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Small named secrets. The Android implementation encrypts each one with the Keystore. */
interface SecretStore {
    fun read(name: String): String?
    fun write(name: String, value: String?)
    fun names(prefix: String): List<String>
}

@Singleton
class KeystoreSecretStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cipher: KeystoreCipher,
) : SecretStore {
    // noBackupFilesDir: excluded from Android backup and device transfer.
    private val dir get() = File(context.noBackupFilesDir, "oauth").apply { mkdirs() }

    override fun read(name: String): String? {
        val f = File(dir, name)
        if (!f.exists()) return null
        return runCatching { cipher.decryptString(f.readText()) }
            .onFailure { SafeLog.w("secret unreadable", it) }
            .getOrNull()
    }

    override fun write(name: String, value: String?) {
        val f = File(dir, name)
        if (value == null) { f.delete(); return }
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(cipher.encryptString(value))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    override fun names(prefix: String): List<String> = dir.list()?.filter { it.startsWith(prefix) && !it.endsWith(".tmp") }.orEmpty()
}

/**
 * Sign-in with the user's **own** Google OAuth client ("Desktop app" type in their own Google
 * Cloud project), the way rclone and Round Sync let every user bring their own client.
 *
 * Why: an unverified app is limited to 100 Google accounts in total. With their own client every
 * user has their own limit and quota, and needs no verification for personal use.
 *
 * Unlike the default mode, this flow needs a **refresh token**, which is stored encrypted with the
 * Android Keystore in no-backup storage. It is sent only to oauth2.googleapis.com.
 */
@Singleton
class OwnClientAuth(
    private val oauth: LoopbackOAuth,
    private val store: SecretStore,
    /** CloudMerge's built-in browser client (from the build), used when the user has none of their own. */
    val builtIn: OAuthClient? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(http: OkHttpClient, store: KeystoreSecretStore) : this(LoopbackOAuth(http), store, builtIn = fromBuild())

    @Serializable
    data class Credential(val clientId: String, val clientSecret: String? = null, val refreshToken: String, val scopes: List<String> = SCOPES)

    @Serializable
    private data class ClientConfig(val clientId: String, val clientSecret: String? = null)

    private data class Cached(val token: String, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, Cached>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val _client = MutableStateFlow(loadClient())

    /** The client used for new sign-ins, or null when the user has not set one up. */
    val client: StateFlow<OAuthClient?> = _client

    private fun loadClient(): OAuthClient? = store.read(CLIENT)?.let {
        runCatching { DriveJson.decodeFromString(ClientConfig.serializer(), it) }.getOrNull()
    }?.let { OAuthClient(it.clientId, it.clientSecret) }

    fun saveClient(clientId: String, clientSecret: String?) {
        val c = OAuthClient(clientId.trim(), clientSecret?.trim()?.ifEmpty { null })
        require(c.looksValid) { "This does not look like a Google client ID (…apps.googleusercontent.com)" }
        store.write(CLIENT, DriveJson.encodeToString(ClientConfig.serializer(), ClientConfig(c.clientId, c.clientSecret)))
        _client.value = c
    }

    /** Forgets the client for new sign-ins. Accounts already connected keep their own copy. */
    fun clearClient() {
        store.write(CLIENT, null)
        _client.value = null
    }

    /** The client for browser sign-in: the user's own if set up, otherwise the built-in one. */
    fun browserClient(): OAuthClient? = _client.value ?: builtIn

    fun begin(loginHint: String?, scopes: List<String> = SCOPES): LoopbackOAuth.Session {
        val c = browserClient() ?: error("Browser sign-in is not set up in this build")
        return oauth.start(c, scopes, loginHint)
    }

    fun hasCredential(accountId: String): Boolean = store.read(key(accountId)) != null

    fun hasScope(accountId: String, scope: String): Boolean = credential(accountId)?.scopes?.contains(scope) == true

    /** Saves the long-lived grant for [accountId] and caches the access token. */
    fun saveCredential(accountId: String, client: OAuthClient, tokens: OAuthTokens, scopes: List<String> = SCOPES) {
        val refresh = tokens.refreshToken ?: error("Google returned no refresh token. Remove CloudMerge at myaccount.google.com/connections and try again.")
        // include_granted_scopes: a new grant also carries the scopes granted earlier.
        val all = (scopes + (credential(accountId)?.scopes ?: emptyList())).distinct()
        val cred = Credential(client.clientId, client.clientSecret, refresh, all)
        store.write(key(accountId), DriveJson.encodeToString(Credential.serializer(), cred))
        remember(accountId, tokens)
    }

    fun remember(accountId: String, tokens: OAuthTokens) {
        // Refresh a little early so long transfers never start with an almost-expired token.
        cache[accountId] = Cached(tokens.accessToken, clock() + (tokens.expiresInSec - 300).coerceAtLeast(60) * 1000)
    }

    private fun credential(accountId: String): Credential? = store.read(key(accountId))?.let {
        runCatching { DriveJson.decodeFromString(Credential.serializer(), it) }.getOrNull()
    }

    /**
     * A valid access token for [accountId], refreshing it with the stored grant when needed.
     * @throws InvalidGrantException when Google has revoked or expired the grant.
     */
    suspend fun accessToken(accountId: String): String {
        cache[accountId]?.takeIf { it.expiresAt > clock() }?.let { return it.token }
        return locks.getOrPut(accountId) { Mutex() }.withLock {
            cache[accountId]?.takeIf { it.expiresAt > clock() }?.let { return@withLock it.token }
            val cred = credential(accountId) ?: throw InvalidGrantException("No stored sign-in for this account")
            val tokens = oauth.refresh(OAuthClient(cred.clientId, cred.clientSecret), cred.refreshToken)
            // Google may rotate the refresh token; keep the newest one.
            if (tokens.refreshToken != null && tokens.refreshToken != cred.refreshToken) {
                store.write(key(accountId), DriveJson.encodeToString(Credential.serializer(), cred.copy(refreshToken = tokens.refreshToken)))
            }
            remember(accountId, tokens)
            tokens.accessToken
        }
    }

    fun invalidate(accountId: String) { cache.remove(accountId) }

    /** Revokes the grant at Google (best effort) and deletes it from the phone. */
    suspend fun revoke(accountId: String) {
        cache.remove(accountId)
        val cred = credential(accountId)
        store.write(key(accountId), null)
        if (cred != null) runCatching { oauth.revoke(cred.refreshToken) }.onFailure { SafeLog.w("revoke failed", it) }
    }

    /** Secure logout: delete every stored grant and the client configuration. */
    fun wipe() {
        cache.clear()
        store.names(PREFIX).forEach { store.write(it, null) }
        clearClient()
    }

    fun clearMemory() = cache.clear()

    companion object {
        fun fromBuild(): OAuthClient? = com.moni.cloudmerge.BuildConfig.BROWSER_CLIENT_ID.takeIf { it.isNotEmpty() }?.let { id ->
            runCatching { OAuthClient(id, com.moni.cloudmerge.BuildConfig.BROWSER_CLIENT_SECRET.ifEmpty { null }) }.getOrNull()?.takeIf { it.looksValid }
        }

        /** Only Drive: the account e-mail is read from Drive's `about` endpoint. */
        val SCOPES = listOf(GoogleAuthManager.DRIVE_SCOPE)

        fun scopesFor(access: com.moni.cloudmerge.domain.model.DriveAccess) = listOf(access.scope)
        private const val CLIENT = "client.v1"
        private const val PREFIX = "acct-"

        /** File names never contain the e-mail address. */
        fun key(accountId: String): String = PREFIX + MessageDigest.getInstance("SHA-256")
            .digest(accountId.lowercase().toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
}
