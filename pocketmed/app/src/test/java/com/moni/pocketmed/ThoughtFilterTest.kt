package com.moni.pocketmed

import com.moni.pocketmed.inference.ThoughtFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThoughtFilterTest {
    private fun run(chunks: List<String>): Pair<String, ThoughtFilter> {
        val f = ThoughtFilter()
        val out = StringBuilder()
        chunks.forEach { out.append(f.feed(it)) }
        out.append(f.finish())
        return out.toString() to f
    }

    @Test fun plainReplyPassesThrough() {
        val (out, f) = run(listOf("Hb", "A1c is ", "a test."))
        assertEquals("HbA1c is a test.", out)
        assertEquals(0, f.thoughtChars)
    }

    @Test fun reasoningIsHiddenEvenWhenMarkersAreSplit() {
        // The chunk boundaries mirror the real MedGemma 1.5 stream ("<unused94>", "thought", "\n", ...).
        val (out, f) = run(listOf("<unu", "sed94>", "thought", "\nThe user asks...", " plan <unus", "ed95>", "\n\nSee a doctor", " if it lasts."))
        assertEquals("See a doctor if it lasts.", out)
        assertTrue(f.thoughtChars > 0)
        assertFalse(f.inThought)
    }

    @Test fun replyCutOffInsideReasoningShowsNothingAndIsFlagged() {
        val (out, f) = run(listOf("<unused94>", "thought\nStep 1", " step 2"))
        assertEquals("", out)
        assertTrue(f.inThought)
        assertTrue(f.thoughtChars > 0)
    }

    @Test fun shortReplyThatLooksLikeMarkerPrefixIsNotLost() {
        val (out, _) = run(listOf("<"))
        assertEquals("<", out)
    }

    @Test fun stripRemovesSavedReasoning() {
        assertEquals("Answer", ThoughtFilter.strip("<unused94>thought\nreasoning<unused95>Answer"))
        assertEquals("No markers", ThoughtFilter.strip("No markers"))
    }
}
