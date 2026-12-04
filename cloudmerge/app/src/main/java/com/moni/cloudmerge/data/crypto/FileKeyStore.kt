package com.moni.cloudmerge.data.crypto

import android.content.Context
import com.moni.cloudmerge.core.crypto.KeystoreCipher
import com.moni.cloudmerge.core.crypto.StreamCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the 256-bit key used for optional client-side file encryption. On disk it is only ever
 * stored wrapped by the Android Keystore key. The user can export it as a passphrase-protected
 * recovery key (needed to decrypt files on a new phone) and import it again.
 */
@Singleton
class FileKeyStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keystore: KeystoreCipher,
) {
    private val file get() = File(context.noBackupFilesDir, "filekey.v1")
    @Volatile private var cached: ByteArray? = null

    fun hasKey(): Boolean = file.exists()

    @Synchronized
    fun key(): ByteArray {
        cached?.let { return it }
        val k = if (file.exists()) keystore.decrypt(file.readText()) else StreamCrypto.newKey().also { file.writeText(keystore.encrypt(it)) }
        cached = k
        return k
    }

    fun exportRecoveryKey(passphrase: CharArray): String {
        require(passphrase.size >= 10) { "Use a passphrase of at least 10 characters" }
        return StreamCrypto.exportKey(key(), passphrase)
    }

    @Synchronized
    fun importRecoveryKey(recovery: String, passphrase: CharArray) {
        val k = StreamCrypto.importKey(recovery, passphrase)
        file.writeText(keystore.encrypt(k))
        cached = k
    }

    @Synchronized
    fun wipe() {
        cached?.fill(0)
        cached = null
        file.delete()
    }
}
