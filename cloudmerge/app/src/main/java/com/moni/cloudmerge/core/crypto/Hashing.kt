package com.moni.cloudmerge.core.crypto

import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** Computes digests of every byte that passes through, without buffering the stream. */
class DigestingInputStream(source: InputStream, vararg algorithms: String) : FilterInputStream(source) {
    private val digests = algorithms.associateWith { MessageDigest.getInstance(it) }
    var count = 0L
        private set

    override fun read(): Int {
        val b = super.read()
        if (b >= 0) { digests.values.forEach { it.update(b.toByte()) }; count++ }
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) { digests.values.forEach { it.update(b, off, n) }; count += n }
        return n
    }

    override fun skip(n: Long): Long = throw UnsupportedOperationException("skip would bypass the digest")
    override fun markSupported() = false

    fun hex(algorithm: String): String = digests.getValue(algorithm).digest().toHex()
}

object Hashes {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    fun hashStream(input: InputStream, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().toHex()
    }
}
