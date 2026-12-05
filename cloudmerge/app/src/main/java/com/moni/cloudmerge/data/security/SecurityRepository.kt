package com.moni.cloudmerge.data.security

import android.content.Context
import androidx.work.WorkManager
import com.moni.cloudmerge.core.crypto.KeystoreCipher
import com.moni.cloudmerge.core.crypto.toHex
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.crypto.FileKeyStore
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.repo.FileOpener
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App lock state and the PIN. The PIN is never stored: only a salted PBKDF2 hash, itself encrypted
 * with the Keystore key. After 5 wrong PINs the lock waits 30 s (grows with each failure).
 */
@Singleton
class SecurityRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keystore: KeystoreCipher,
    private val fileKeys: FileKeyStore,
    private val auth: GoogleAuthManager,
    private val db: AppDatabase,
    private val opener: FileOpener,
    private val ownClient: com.moni.cloudmerge.data.auth.OwnClientAuth,
    private val rclone: com.moni.cloudmerge.data.rclone.RcloneRepository,
    private val photoBackup: com.moni.cloudmerge.data.media.PhotoBackupRepository,
) {
    private val pinFile get() = File(context.noBackupFilesDir, "pin.v1")
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked
    private var failures = 0
    private var lockedUntil = 0L
    @Volatile var lastBackground = 0L

    fun hasPin() = pinFile.exists()

    fun lock() { _locked.value = true }
    fun unlock() { _locked.value = false; failures = 0 }

    fun setPin(pin: String) {
        require(pin.length in 4..12 && pin.all(Char::isDigit)) { "PIN must be 4–12 digits" }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        pinFile.writeText(keystore.encryptString(salt.toHex() + ":" + hash(pin, salt).toHex()))
    }

    fun clearPin() { pinFile.delete() }

    /** Returns null on success, or the number of seconds to wait. */
    fun verifyPin(pin: String): Long? {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) return (lockedUntil - now) / 1000 + 1
        val stored = runCatching { keystore.decryptString(pinFile.readText()) }.getOrNull() ?: return 0
        val (saltHex, hashHex) = stored.split(':')
        val salt = saltHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val ok = MessageDigest.isEqual(hash(pin, salt).toHex().toByteArray(), hashHex.toByteArray())
        if (ok) { unlock(); return null }
        failures++
        if (failures >= 5) lockedUntil = now + 30_000L * (failures - 4)
        return 0
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.also { spec.clearPassword() }
    }

    /**
     * Secure logout: revoke every account's grant, cancel background work, erase the database,
     * cached files, encryption keys and the PIN. Drive content is not touched.
     */
    suspend fun secureLogoutAll() = withContext(Dispatchers.IO) {
        WorkManager.getInstance(context).cancelAllWork()
        db.accounts().all().forEach { runCatching { auth.revoke(it.id) } }
        auth.clearMemory()
        ownClient.wipe()
        rclone.wipe()
        runCatching { photoBackup.reset() }
        db.clearAllTables()
        opener.clearCache()
        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        fileKeys.wipe()
        clearPin()
        keystore.destroyKey()
        File(context.filesDir, "datastore").deleteRecursively()
        context.contentResolver.persistedUriPermissions.forEach {
            runCatching { context.contentResolver.releasePersistableUriPermission(it.uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
    }
}
