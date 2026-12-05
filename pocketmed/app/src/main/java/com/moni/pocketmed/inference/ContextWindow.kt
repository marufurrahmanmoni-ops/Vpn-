package com.moni.pocketmed.inference

/** A text-only turn of history used to rebuild a model conversation. */
data class HistoryTurn(val fromUser: Boolean, val text: String, val imageCount: Int = 0, val audioSeconds: Int = 0)

/**
 * Token budgeting without the model's tokenizer: a conservative estimate (≈3.2 chars per token,
 * which over-counts for English and roughly matches Bengali script) is enough to decide what to drop.
 * The live token count from the runtime is shown in the UI when available.
 */
object ContextWindow {

    const val TOKENS_PER_IMAGE = 280
    const val TOKENS_PER_AUDIO_SECOND = 25

    fun estimateTokens(text: String): Int = (text.length / 3.2).toInt() + 4

    fun estimate(turn: HistoryTurn): Int =
        estimateTokens(turn.text) + turn.imageCount * TOKENS_PER_IMAGE + turn.audioSeconds * TOKENS_PER_AUDIO_SECOND

    /**
     * Keeps the most recent turns that fit in [budget] tokens. Turns are dropped from the oldest end
     * in user/model pairs so the history never starts with a model reply.
     * Returns the kept turns and how many were dropped.
     */
    fun fit(history: List<HistoryTurn>, budget: Int): Pair<List<HistoryTurn>, Int> {
        var used = 0
        var start = history.size
        for (i in history.indices.reversed()) {
            val t = estimate(history[i])
            if (used + t > budget) break
            used += t
            start = i
        }
        while (start < history.size && !history[start].fromUser) start++
        return history.subList(start, history.size) to start
    }

    /** Context length to request from the runtime for a performance mode and RAM tier. */
    /** Reply length never takes more than half the context, so small-context models keep room for history. */
    fun outputCap(maxOutput: Int, contextTokens: Int): Int = minOf(maxOutput, contextTokens / 2)

    fun contextTokensFor(mode: String, totalRamGb: Double, override: Int): Int {
        val cap = when {
            totalRamGb >= 14.5 -> 16384
            totalRamGb >= 10.5 -> 8192
            else -> 2048
        }
        if (override > 0) return override.coerceIn(1024, cap)
        val wanted = when (mode) {
            "LOW_MEMORY", "BATTERY_SAVER" -> 2048
            "HIGH_PERFORMANCE" -> 8192
            else -> 4096
        }
        return wanted.coerceAtMost(cap)
    }
}
