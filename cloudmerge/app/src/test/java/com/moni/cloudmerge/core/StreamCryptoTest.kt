package com.moni.cloudmerge.core

import com.moni.cloudmerge.core.crypto.StreamCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.GeneralSecurityException
import kotlin.random.Random

class StreamCryptoTest {
    private val key = StreamCrypto.newKey()

    private fun enc(data: ByteArray, segment: Int = 1024) = StreamCrypto.encrypting(ByteArrayInputStream(data), key, segment).readBytes()
    private fun dec(data: ByteArray, k: ByteArray = key) = StreamCrypto.decrypting(ByteArrayInputStream(data), k).readBytes()

    @Test fun roundTripVariousSizes() {
        for (size in listOf(0, 1, 1023, 1024, 1025, 4096, 10_000)) {
            val plain = Random(size).nextBytes(size)
            val e = enc(plain)
            assertEquals("size $size", StreamCrypto.encryptedSize(size.toLong(), 1024), e.size.toLong())
            assertEquals(size.toLong(), StreamCrypto.plainSize(e.size.toLong(), 1024))
            assertArrayEquals(plain, dec(e))
        }
    }

    @Test fun defaultSegmentLargeRoundTrip() {
        val plain = Random(7).nextBytes(300_000)
        val e = StreamCrypto.encrypting(ByteArrayInputStream(plain), key).readBytes()
        assertEquals(StreamCrypto.encryptedSize(300_000), e.size.toLong())
        assertArrayEquals(plain, dec(e))
    }

    private fun assertFails(block: () -> Unit) {
        val t = runCatching(block).exceptionOrNull()
        assert(t is IOException || t is GeneralSecurityException) { "expected failure, got $t" }
    }

    @Test fun tamperingIsDetected() {
        val e = enc(Random(1).nextBytes(5000))
        e[e.size / 2] = (e[e.size / 2].toInt() xor 1).toByte()
        assertFails { dec(e) }
    }

    @Test fun truncationAtSegmentBoundaryIsDetected() {
        val e = enc(Random(2).nextBytes(5000))
        val oneSegment = StreamCrypto.HEADER_SIZE + 1024 + StreamCrypto.TAG_BYTES
        assertFails { dec(e.copyOf(oneSegment)) }
    }

    @Test fun wrongKeyFails() {
        val e = enc(Random(3).nextBytes(100))
        assertFails { dec(e, StreamCrypto.newKey()) }
    }

    @Test fun skipOnDecryptingStream() {
        val plain = Random(4).nextBytes(5000)
        val s = StreamCrypto.decrypting(ByteArrayInputStream(enc(plain)), key)
        var skipped = 0L
        while (skipped < 3000) skipped += s.skip(3000 - skipped)
        assertArrayEquals(plain.copyOfRange(3000, 5000), s.readBytes())
    }

    @Test fun recoveryKeyExportImport() {
        val exported = StreamCrypto.exportKey(key, "correct horse battery".toCharArray(), iterations = 1000)
        assert(exported.startsWith("CMKEY1:"))
        assertArrayEquals(key, StreamCrypto.importKey(exported, "correct horse battery".toCharArray()))
        assertThrows(Exception::class.java) { StreamCrypto.importKey(exported, "wrong passphrase!!".toCharArray()) }
    }
}
