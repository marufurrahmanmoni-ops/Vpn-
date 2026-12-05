package com.moni.pocketmed.inference

/**
 * Hides a model's reasoning section from the streamed reply. Formats seen on the real models with
 * LiteRT-LM 0.20.1:
 *
 * - MedGemma 1.5: `<unused94>thought` … `<unused95>`, then the answer.
 * - DeepSeek R1 Distill 1.5B: reasoning with **no opening tag** (the chat template already put
 *   `<think>` into the prompt), then `</think>`, then the answer. Use [implicitOpen] for such models.
 * - DeepSeek R1 Distill 7B: the runtime already drops the reasoning (empty chunks), nothing to do.
 * - Generic `<think>` … `</think>` is also recognised.
 *
 * Streaming deltas may split a marker across chunks, so undecided text is held back until it can be
 * classified.
 *
 * @param implicitOpen the reply starts inside the reasoning section without an opening marker.
 */
class ThoughtFilter(implicitOpen: Boolean = false) {
    private val pending = StringBuilder()
    private var state = if (implicitOpen) State.THOUGHT else State.START
    private var close = THINK_CLOSE
    private var trimLeading = false

    /** Reasoning characters seen so far (used to report a reply that ran out of room while thinking). */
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
            val pair = PAIRS.firstOrNull { trimmed.startsWith(it.first) }
            when {
                pair != null -> {
                    state = State.THOUGHT
                    close = pair.second
                    pending.setLength(0); pending.append(trimmed.removePrefix(pair.first))
                }
                PAIRS.any { it.first.startsWith(trimmed) } -> return "" // could still become a marker
                else -> { state = State.ANSWER; pending.setLength(0); return p }
            }
        }
        // THOUGHT: wait for the closing marker.
        val p = pending.toString()
        val end = p.indexOf(close)
        if (end < 0) {
            // Keep a tail that might be the start of a split closing marker.
            val keep = (close.length - 1).coerceAtMost(p.length)
            thoughtChars += p.length - keep
            pending.setLength(0); pending.append(p.takeLast(keep))
            return ""
        }
        thoughtChars += end
        state = State.ANSWER
        trimLeading = true
        pending.setLength(0)
        return afterThought(p.substring(end + close.length))
    }

    /** Blank lines between the reasoning and the answer may arrive in later chunks; drop them. */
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
        const val THINK_OPEN = "<think>"
        const val THINK_CLOSE = "</think>"
        private val PAIRS = listOf(OPEN to CLOSE, THINK_OPEN to THINK_CLOSE)

        /** Removes a reasoning block from complete text. */
        fun strip(text: String, implicitOpen: Boolean = false): String {
            val f = ThoughtFilter(implicitOpen)
            return f.feed(text) + f.finish()
        }
    }
}
