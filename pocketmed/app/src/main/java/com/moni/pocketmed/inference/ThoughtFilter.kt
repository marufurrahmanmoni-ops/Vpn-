package com.moni.pocketmed.inference

/**
 * Hides a model's reasoning section from the streamed reply.
 *
 * MedGemma 1.5 (observed on the real model with LiteRT-LM 0.20.1) starts many replies with
 * `<unused94>thought` … `<unused95>` before the answer. Text inside is internal reasoning, not
 * advice for the user, so only what comes after the closing marker is shown. Streaming deltas may
 * split a marker across chunks, so undecided text is held back until it can be classified.
 */
class ThoughtFilter {
    private val pending = StringBuilder()
    private var state = State.START

    /** Reasoning text seen so far (kept only to report that a reply ran out of room while thinking). */
    var thoughtChars = 0
        private set

    val inThought: Boolean get() = state == State.THOUGHT

    private enum class State { START, THOUGHT, ANSWER }

    /** Feeds one streamed delta and returns the part that should be shown (may be empty). */
    fun feed(delta: String): String {
        if (state == State.ANSWER) return afterThought(delta)
        pending.append(delta)
        if (state == State.START) {
            val p = pending.toString()
            val trimmed = p.trimStart()
            when {
                trimmed.startsWith(OPEN) -> {
                    state = State.THOUGHT
                    pending.setLength(0); pending.append(trimmed.removePrefix(OPEN))
                }
                OPEN.startsWith(trimmed) -> return "" // could still become the marker
                else -> { state = State.ANSWER; pending.setLength(0); return p }
            }
        }
        // THOUGHT: wait for the closing marker.
        val p = pending.toString()
        val end = p.indexOf(CLOSE)
        if (end < 0) {
            // Keep a tail that might be the start of a split closing marker.
            val keep = (CLOSE.length - 1).coerceAtMost(p.length)
            thoughtChars += p.length - keep
            pending.setLength(0); pending.append(p.takeLast(keep))
            return ""
        }
        thoughtChars += end
        state = State.ANSWER
        trimLeading = true
        pending.setLength(0)
        return afterThought(p.substring(end + CLOSE.length))
    }

    /** Blank lines between the reasoning and the answer may arrive in later chunks; drop them. */
    private var trimLeading = false
    private fun afterThought(text: String): String {
        if (!trimLeading) return text
        val t = text.trimStart()
        if (t.isNotEmpty()) trimLeading = false
        return t
    }

    /** Call when the stream ends: returns held-back text that turned out to be ordinary output. */
    fun finish(): String = when (state) {
        State.START -> pending.toString().also { pending.setLength(0) }
        State.THOUGHT -> { thoughtChars += pending.length; pending.setLength(0); "" }
        State.ANSWER -> ""
    }

    companion object {
        const val OPEN = "<unused94>"
        const val CLOSE = "<unused95>"

        /** Removes reasoning blocks from complete text (e.g. history saved before this filter). */
        fun strip(text: String): String {
            val f = ThoughtFilter()
            return (f.feed(text) + f.finish())
        }
    }
}
