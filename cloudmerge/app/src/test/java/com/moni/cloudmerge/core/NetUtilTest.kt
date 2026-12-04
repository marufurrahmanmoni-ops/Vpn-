package com.moni.cloudmerge.core

import com.moni.cloudmerge.core.crypto.DigestingInputStream
import com.moni.cloudmerge.core.crypto.Hashes
import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.core.net.SpeedMeter
import com.moni.cloudmerge.core.net.Throttle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.random.Random

class NetUtilTest {
    @Test fun retryableCodes() {
        assertTrue(Backoff.isRetryable(429, null))
        assertTrue(Backoff.isRetryable(503, null))
        assertTrue(Backoff.isRetryable(403, "userRateLimitExceeded"))
        assertFalse(Backoff.isRetryable(403, "insufficientFilePermissions"))
        assertFalse(Backoff.isRetryable(404, null))
        assertFalse(Backoff.isRetryable(400, null))
    }

    @Test fun backoffGrowsWithinCapAndHonoursRetryAfter() {
        val b = Backoff(baseMillis = 1000, capMillis = 8000, random = Random(1))
        repeat(50) { attempt -> assertTrue(b.delayFor(attempt) in 500..8500) }
        assertEquals(3000, b.delayFor(1, retryAfterSeconds = 3))
        assertEquals(16000, b.delayFor(1, retryAfterSeconds = 3600))
    }

    @Test fun throttleLimitsRate() {
        var now = 0L
        val t = Throttle(1000, clock = { now })
        assertEquals(0, t.acquire(0))
        assertEquals(1000, t.acquire(1000)) // bucket starts empty: 1000 bytes at 1000 B/s = 1 s
        now += 2_000_000_000
        assertEquals(0, t.acquire(500))
        assertEquals(0, Throttle(0).acquire(1 shl 20)) // unlimited
    }

    @Test fun speedMeterAndEta() {
        var now = 0L
        val m = SpeedMeter(clock = { now })
        assertEquals(0, m.bytesPerSecond())
        m.record(0); now += 1_000_000_000; m.record(2000)
        assertEquals(2000, m.bytesPerSecond())
        assertEquals(4L, m.etaSeconds(2000, 10_000))
        assertNull(m.etaSeconds(10_000, 10_000))
    }

    @Test fun digestingStreamComputesMd5AndSha256() {
        val data = "hello".toByteArray()
        val s = DigestingInputStream(ByteArrayInputStream(data), "MD5", "SHA-256")
        s.readBytes()
        assertEquals("5d41402abc4b2a76b9719d911017c592", s.hex("MD5"))
        assertEquals(Hashes.sha256(data), s.hex("SHA-256"))
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", Hashes.sha256(data))
    }
}
