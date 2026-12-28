// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import org.junit.Assert.*
import org.junit.Test

class PassagePauseTest {
    private fun silence(ms: Int) = ShortArray(ms * 24)
    private val speech = ShortArray(2400) { 5000 }
    private val input = silence(300) + speech + silence(500)

    @Test fun punctuation() {
        for ((suffix, ms) in mapOf(";" to 280, ":" to 260, "—" to 220, ",”" to 160,
            ")" to 140, "]" to 140, "" to 120, ")”" to 140, ",)" to 160)) {
            val p = PassagePause("Example$suffix  ", 1f, false)
            assertArrayEquals(suffix, silence(50) + speech + silence(ms - 50), p.process(input))
        }
        for (suffix in listOf(".)", "?”", "!", "…", "。”")) {
            assertArrayEquals(silence(50) + speech + silence(500),
                PassagePause("Example$suffix", 1f, false).process(input))
        }
    }

    @Test fun preservesSpeechAndShortGaps() {
        val quiet = ShortArray(480) { 45 }
        val a = silence(10) + quiet + speech + quiet + silence(15)
        assertArrayEquals(a, PassagePause("test", 1f, false).process(a))
        assertArrayEquals(silence(500), PassagePause("test", 1f, false).process(silence(500)))
        assertArrayEquals(silence(50) + quiet + speech + quiet + silence(70),
            PassagePause("test", 1f, false).process(silence(200) + quiet + speech + quiet + silence(200)))
    }

    @Test fun restoresInternalEdges() {
        val p = PassagePause("test,", 1f, false)
        val a = p.process(input)
        val b = p.process(input)
        val c = p.process(input)
        assertArrayEquals(silence(50) + speech + silence(500) + input +
            silence(300) + speech + silence(110), a + b + c)
    }

    @Test fun standalonePreservesTailEvenForComma() {
        assertArrayEquals(silence(50) + speech + silence(500),
            PassagePause("Bullet,", 1f, true).process(input))
    }

    @Test fun chunkBoundariesMatchSeparateRequests() {
        val chunks = listOf("Sentence.", "Clause,", "continued", "Bullet")
        val output = chunks.mapIndexed { i, text ->
            PassagePause(text, 1f, i == chunks.lastIndex).process(input)
        }
        for ((i, ms) in listOf(500, 110, 70, 500).withIndex()) {
            assertArrayEquals(silence(50) + speech + silence(ms), output[i])
        }
    }

    @Test fun scalesWithRate() {
        assertArrayEquals(silence(25) + speech + silence(55), PassagePause("test,", 2f, false).process(input))
        assertArrayEquals(silence(20) + speech + silence(20), PassagePause("test", 6f, false).process(input))
    }

    @Test fun limitedModeLeavesOrdinaryChunksAndStandaloneCommasUntouched() {
        for (suffix in listOf("", ")", ";", ":", "—", "…", "!", "?", ".")) {
            val p = PassagePause("Text$suffix", 1f, false, PausePolicy.Mode.COMMA_ONLY)
            assertSame(input, p.process(input))
        }
        assertSame(input, PassagePause("Bullet,", 1f, true, PausePolicy.Mode.COMMA_ONLY).process(input))
    }

    @Test fun limitedModeTrimsOnlyExcessCommaTails() {
        for (suffix in listOf(",", "，", "、", "،", ",)”   ")) {
            val p = PassagePause("Text$suffix", 1f, false, PausePolicy.Mode.COMMA_ONLY)
            assertArrayEquals(suffix, silence(300) + speech + silence(110), p.process(input))
        }
        val fast = PassagePause("Text,", 2f, false, PausePolicy.Mode.COMMA_ONLY)
        assertArrayEquals(silence(300) + speech + silence(55), fast.process(input))
        val short = speech + silence(20)
        assertSame(short, PassagePause("Text,", 1f, false, PausePolicy.Mode.COMMA_ONLY).process(short))
    }

    @Test fun limitedModePreservesJoinsBetweenNativeBlocks() {
        val p = PassagePause("Text,", 1f, false, PausePolicy.Mode.COMMA_ONLY)
        val audio = p.process(input) + p.process(input) + p.process(input)
        assertArrayEquals(input + input + silence(300) + speech + silence(110), audio)
    }
}
