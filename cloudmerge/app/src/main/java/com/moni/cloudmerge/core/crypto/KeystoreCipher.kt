package com.moni.cloudmerge.core.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts small secrets (cached access tokens, the file-encryption key, account labels) with an
 * AES-256-GCM key that lives in the Android Keystore and never leaves secure hardware.
 * Output: "v1:" + base64(iv(12) | ciphertext+tag).
 */
@Singleton
class KeystoreCipher @Inject constructor() {

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    private fun key(): SecretKey {
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: ByteArray): String {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain)
        return "v1:" + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(text: String): ByteArray {
        require(text.startsWith("v1:")) { "unknown format" }
        val raw = Base64.decode(text.substring(3), Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        return c.doFinal(raw, 12, raw.size - 12)
    }

    fun encryptString(s: String) = encrypt(s.toByteArray(Charsets.UTF_8))
    fun decryptString(s: String) = String(decrypt(s), Charsets.UTF_8)

    /** Secure logout: destroying the key makes every stored secret unreadable. */
    fun destroyKey() {
        runCatching { keyStore.deleteEntry(ALIAS) }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "cloudmerge.master.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
