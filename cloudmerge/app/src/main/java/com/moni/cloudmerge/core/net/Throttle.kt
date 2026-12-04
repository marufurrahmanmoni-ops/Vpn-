package com.moni.cloudmerge.core.net

import java.util.concurrent.atomic.AtomicLong

/**
 * Global token-bucket bandwidth limiter shared by every running transfer.
 * [bytesPerSecond] <= 0 disables limiting.
 */
class Throttle(bytesPerSecond: Long = 0, private val clock: () -> Long = System::nanoTime) {
    private val rate = AtomicLong(bytesPerSecond)
    private var available = 0.0
    private var last = clock()

    fun setRate(bytesPerSecond: Long) = rate.set(bytesPerSecond)

    /** Returns how long the caller must sleep (ms) before sending [bytes]. */
    @Synchronized
    fun acquire(bytes: Int): Long {
        val r = rate.get()
        if (r <= 0) return 0
        val now = clock()
        available = minOf(r.toDouble(), available + (now - last) / 1e9 * r)
        last = now
        available -= bytes
        return if (available >= 0) 0 else ((-available) / r * 1000).toLong()
    }
}

/** Moving-window speed + ETA calculation for progress display. */
class SpeedMeter(private val windowNanos: Long = 3_000_000_000, private val clock: () -> Long = System::nanoTime) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    @Synchronized
    fun record(totalBytes: Long) {
        val now = clock()
        samples.addLast(now to totalBytes)
        while (samples.size > 2 && now - samples.first().first > windowNanos) samples.removeFirst()
    }

    @Synchronized
    fun bytesPerSecond(): Long {
        if (samples.size < 2) return 0
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        val dt = t1 - t0
        return if (dt <= 0) 0 else ((b1 - b0) * 1_000_000_000L / dt).coerceAtLeast(0)
    }

    fun etaSeconds(done: Long, total: Long): Long? {
        val s = bytesPerSecond()
        if (s <= 0 || total <= 0 || done >= total) return null
        return (total - done) / s
    }
}
