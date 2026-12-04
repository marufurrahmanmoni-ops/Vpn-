package com.moni.cloudmerge.core.net

import kotlin.math.min
import kotlin.random.Random

/**
 * Exponential backoff with full jitter, as recommended by Google for Drive API 403 rate-limit,
 * 429 and 5xx responses: wait = random(0, min(cap, base * 2^attempt)), honouring Retry-After.
 */
class Backoff(
    val maxAttempts: Int = 6,
    private val baseMillis: Long = 1_000,
    private val capMillis: Long = 64_000,
    private val random: Random = Random.Default,
) {
    fun delayFor(attempt: Int, retryAfterSeconds: Long? = null): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0) return min(retryAfterSeconds * 1000, capMillis * 2)
        val exp = min(capMillis, baseMillis shl min(attempt, 20))
        return baseMillis / 2 + random.nextLong(0, exp + 1).coerceAtMost(capMillis)
    }

    companion object {
        /** Drive reasons that mean "slow down and retry" rather than a permanent permission error. */
        val RETRYABLE_403_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded", "backendError", "sharingRateLimitExceeded")

        fun isRetryable(code: Int, reason: String?): Boolean = when {
            code == 429 || code == 408 -> true
            code in 500..599 -> true
            code == 403 && reason in RETRYABLE_403_REASONS -> true
            else -> false
        }
    }
}
