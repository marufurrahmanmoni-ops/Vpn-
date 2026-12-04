package com.moni.cloudmerge.core.crypto

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Client-side file encryption: AES-256-GCM over fixed-size segments, so arbitrarily large files are
 * encrypted and decrypted as streams with constant memory.
 *
 * Format "CME1":
 *   header  = magic "CME1" (4) | segmentSize int (4) | noncePrefix (8)
 *   segment = AES-GCM(key, nonce = noncePrefix(8) || segmentIndex(4), aad = header || lastFlag) -> ciphertext||tag(16)
 * The last segment is authenticated with lastFlag=1, which detects truncation; segment indices
 * detect reordering. Output size is deterministic ([encryptedSize]) so resumable uploads know it.
 */
object StreamCrypto {
    const val MAGIC = "CME1"
    const val HEADER_SIZE = 16
    const val TAG_BYTES = 16
    const val DEFAULT_SEGMENT = 64 * 1024

    fun encryptedSize(plainSize: Long, segment: Int = DEFAULT_SEGMENT): Long {
        val segments = if (plainSize == 0L) 1 else (plainSize + segment - 1) / segment
        return HEADER_SIZE + plainSize + segments * TAG_BYTES
    }

    fun plainSize(encryptedSize: Long, segment: Int = DEFAULT_SEGMENT): Long {
        val body = encryptedSize - HEADER_SIZE
        val full = segment + TAG_BYTES
        val segments = (body + full - 1) / full
        return body - segments * TAG_BYTES
    }

    fun encrypting(source: InputStream, key: ByteArray, segment: Int = DEFAULT_SEGMENT, random: SecureRandom = SecureRandom()): InputStream =
        EncryptingStream(source, key, segment, random)

    fun decrypting(source: InputStream, key: ByteArray): InputStream = DecryptingStream(source, key)

    private fun header(segment: Int, prefix: ByteArray): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE).put(MAGIC.toByteArray(Charsets.US_ASCII)).putInt(segment).put(prefix).array()

    private fun nonce(prefix: ByteArray, index: Int): ByteArray = ByteBuffer.allocate(12).put(prefix).putInt(index).array()

    private fun aad(header: ByteArray, last: Boolean): ByteArray = header + byteArrayOf(if (last) 1 else 0)

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)) }

    /** Reads up to [n] bytes, returning fewer only at EOF. */
    private fun InputStream.readFully(buf: ByteArray, n: Int): Int {
        var total = 0
        while (total < n) {
            val r = read(buf, total, n - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    private class EncryptingStream(src: InputStream, private val key: ByteArray, private val segment: Int, random: SecureRandom) :
        FilterInputStream(PushbackInputStream(src, 1)) {
        private val prefix = ByteArray(8).also { random.nextBytes(it) }
        private val header = header(segment, prefix)
        private var out: ByteArray = header
        private var pos = 0
        private var index = 0
        private var done = false
        private val plain = ByteArray(segment)
        private val source = `in` as PushbackInputStream

        init { require(key.size == 32) { "AES-256 key required" } }

        private fun fill(): Boolean {
            if (done) return false
            val n = source.readFully(plain, segment)
            // A segment is the last one when the source has no more bytes after it.
            val last = if (n < segment) true else {
                val peek = source.read()
                if (peek < 0) true else { source.unread(peek); false }
            }
            out = cipher(Cipher.ENCRYPT_MODE, key, nonce(prefix, index)).run {
                updateAAD(aad(header, last))
                doFinal(plain, 0, n)
            }
            pos = 0
            index++
            if (last) done = true
            return true
        }

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= out.size) {
                if (!fill()) return -1
            }
            val n = minOf(len, out.size - pos)
            System.arraycopy(out, pos, b, off, n)
            pos += n
            return n
        }

        override fun available(): Int = out.size - pos
        override fun markSupported() = false
        override fun skip(n: Long): Long {
            var skipped = 0L
            val tmp = ByteArray(8192)
            while (skipped < n) {
                val r = read(tmp, 0, minOf(tmp.size.toLong(), n - skipped).toInt())
                if (r < 0) break
                skipped += r
            }
            return skipped
        }
    }

    private class DecryptingStream(src: InputStream, private val key: ByteArray) : FilterInputStream(src) {
        private lateinit var header: ByteArray
        private lateinit var prefix: ByteArray
        private var segment = 0
        private var out = ByteArray(0)
        private var pos = 0
        private var index = 0
        private var done = false
        private var started = false
        private lateinit var buf: ByteArray
        private var carry = -1

        private fun start() {
            started = true
            val h = ByteArray(HEADER_SIZE)
            if (`in`.readFully(h, HEADER_SIZE) != HEADER_SIZE) throw EOFException("missing CME1 header")
            if (String(h, 0, 4, Charsets.US_ASCII) != MAGIC) throw IOException("not a CloudMerge encrypted file")
            header = h
            segment = ByteBuffer.wrap(h, 4, 4).int
            if (segment !in 1024..(16 * 1024 * 1024)) throw IOException("bad segment size")
            prefix = h.copyOfRange(8, 16)
            buf = ByteArray(segment + TAG_BYTES)
        }

        private fun fill(): Boolean {
            if (!started) start()
            if (done) return false
            var n = 0
            if (carry >= 0) { buf[0] = carry.toByte(); carry = -1; n = 1 }
            while (n < buf.size) {
                val r = `in`.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            if (n < TAG_BYTES) throw EOFException("truncated encrypted file")
            val last = if (n < buf.size) true else { val next = `in`.read(); if (next < 0) true else { carry = next; false } }
            try {
                out = cipher(Cipher.DECRYPT_MODE, key, nonce(prefix, index)).run {
                    updateAAD(aad(header, last)); doFinal(buf, 0, n)
                }
            } catch (e: AEADBadTagException) {
                throw IOException("encrypted file is corrupted or the key is wrong (segment $index)", e)
            }
            pos = 0; index++
            if (last) done = true
            return true
        }

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= out.size) { if (!fill()) return -1 }
            val n = minOf(len, out.size - pos)
            System.arraycopy(out, pos, b, off, n)
            pos += n
            return n
        }

        override fun available(): Int = out.size - pos
        override fun markSupported() = false
        override fun skip(n: Long): Long {
            var skipped = 0L
            val tmp = ByteArray(8192)
            while (skipped < n) {
                val r = read(tmp, 0, minOf(tmp.size.toLong(), n - skipped).toInt())
                if (r < 0) break
                skipped += r
            }
            return skipped
        }
    }

    // ---- Key backup / recovery -------------------------------------------------------------------

    private const val PBKDF2_ITERATIONS = 310_000

    /**
     * Wraps the 256-bit file-encryption key with a key derived from [passphrase] (PBKDF2-HMAC-SHA256),
     * producing a recovery blob the user can keep (e.g. print or store in a password manager).
     * Format: "CMKEY1:" + base64(salt(16) | nonce(12) | AES-GCM(ciphertext+tag)).
     */
    fun exportKey(key: ByteArray, passphrase: CharArray, random: SecureRandom = SecureRandom(), iterations: Int = PBKDF2_ITERATIONS): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val kek = deriveKey(passphrase, salt, iterations)
        val ct = cipher(Cipher.ENCRYPT_MODE, kek, nonce).run { updateAAD("CMKEY1".toByteArray()); doFinal(key) }
        val blob = ByteArrayOutputStream().apply { write(salt); write(nonce); write(ct) }.toByteArray()
        return "CMKEY1:$iterations:" + java.util.Base64.getEncoder().encodeToString(blob)
    }

    fun importKey(recovery: String, passphrase: CharArray): ByteArray {
        val parts = recovery.trim().split(':')
        require(parts.size == 3 && parts[0] == "CMKEY1") { "not a CloudMerge recovery key" }
        val iterations = parts[1].toInt()
        val blob = java.util.Base64.getDecoder().decode(parts[2])
        val salt = blob.copyOfRange(0, 16)
        val nonce = blob.copyOfRange(16, 28)
        val kek = deriveKey(passphrase, salt, iterations)
        return try {
            cipher(Cipher.DECRYPT_MODE, kek, nonce).run { updateAAD("CMKEY1".toByteArray()); doFinal(blob, 28, blob.size - 28) }
        } catch (e: AEADBadTagException) {
            throw IllegalArgumentException("wrong passphrase", e)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun newKey(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(32).also(random::nextBytes)
}
