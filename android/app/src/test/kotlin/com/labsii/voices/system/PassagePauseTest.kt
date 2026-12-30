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

    @Test fun setupPreservesTailEvenForComma() {
        assertArrayEquals(silence(50) + speech + silence(500),
            PassagePause("Bullet,", 1f, true).process(input))
    }

    @Test fun setupPreservesOnlyTheFinalTail() {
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

    @Test fun preservationIncludesCommasAndLeadingSilence() {
        for (suffix in listOf("", ")", ",", "，", "、", "،", ",)”   ", ";", ":", "—", "…", "!", "?", ".")) {
            val p = PassagePause("Text$suffix", 1f, false)
            assertSame(input, p.process(input) { false })
        }
    }

    @Test fun changingDecisionRestoresOnlyRealInteriorSamples() {
        val p = PassagePause("Text,", 1f, false)
        val audio = p.process(input) { true } + p.process(input) { false } + p.process(input) { true }
        assertArrayEquals(silence(50) + speech + silence(500) + input + silence(300) + speech + silence(110), audio)
    }

    @Test fun candidateExcludesOnlyExcessSilence() {
        for (suffix in listOf(",", "，", "、", "،", ",)”   ")) {
            val p = PassagePause("Text$suffix", 1f, false)
            val out = p.process(input) { samples ->
                assertEquals((50 + 100 + 110) * 24, samples)
                true
            }
            assertArrayEquals(silence(50) + speech + silence(110), out)
        }
    }

    @Test fun internalGapsScaleIndependentlyAndPreserveOriginalSamples() {
        val a = silence(140) + speech + silence(100) + speech + silence(200) + speech + silence(290)
        for ((scale, gap) in listOf(1f to 100, 1.1f to 110, 1.2f to 120, 1.3f to 130, 2f to 130)) {
            val expected = silence(140) + speech + silence(gap) + speech + silence(2 * gap) + speech + silence(290)
            assertArrayEquals(expected, PassagePause.extendInternal(a, scale))
        }
    }

    @Test fun fiftyMillisecondGapIsEligible() {
        assertArrayEquals(speech + silence(65) + speech,
            PassagePause.extendInternal(speech + silence(50) + speech, 1.3f))
    }

    @Test fun ignoresShortGapsEdgesAndUnconfirmedSpeech() {
        for (a in listOf(input, silence(700), speech, ShortArray(0), speech + silence(45) + speech,
            speech + silence(500) + speech.copyOf(120), speech.copyOf(120) + silence(500) + speech,
            speech + silence(45) + speech.copyOf(120) + silence(45) + speech)) {
            assertSame(a, PassagePause.extendInternal(a, 1.3f))
        }
    }

    @Test fun quietBreathsAndSpikesInterruptTheGap() {
        for (middle in listOf(ShortArray(120) { 45 }, ShortArray(120).also { it[30] = -300 })) {
            val a = speech + silence(85) + middle + silence(85) + speech
            assertSame(a, PassagePause.extendInternal(a, 1.3f))
        }
    }

    @Test fun expansionInsertsOnlyInsideQuietRunAndLeavesAllInputIntact() {
        val quiet = ShortArray(2400) { 15 }
        val a = speech + quiet + speech
        val out = PassagePause.extendInternal(a, 1.3f)
        assertEquals(a.size + 720, out.size)
        val cut = speech.size + quiet.size / 2
        assertArrayEquals(a, out.copyOfRange(0, cut) + out.copyOfRange(cut + 720, out.size))
        assertEquals(15, out[cut].toInt())
        assertEquals(0, out[cut + 360].toInt())
        assertEquals(15, out[cut + 719].toInt())
        for (bad in listOf(0.8f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertSame(a, PassagePause.extendInternal(a, bad))
        }
    }

    private fun PassagePause.compress(a: ShortArray) =
        render(a) { PassagePause.Edges.COMPRESS }

    @Test fun compressionUsesLongInternalGapsAndSentenceTailsOnly() {
        val a = silence(350) + speech + silence(199) + speech + silence(200) +
            speech + silence(300) + speech + silence(500)
        val middle = speech + silence(199) + speech + silence(170) + speech + silence(255) + speech
        val sentence = PassagePause("Read.", 1f, false)
        assertArrayEquals(silence(50) + middle + silence(425), sentence.compress(a))
        assertEquals((a.size - 300 * 24).toLong(), sentence.referenceSamples)
        assertArrayEquals(silence(50) + middle + silence(110), PassagePause("Read,", 1f, false).compress(a))
        assertArrayEquals(silence(50) + middle + silence(70), PassagePause("Read", 1f, false).compress(a))
    }

    @Test fun compressionRestoresEveryProvisionalTailAcrossNativeBlocks() {
        val p = PassagePause("Read.", 1f, false)
        val actual = p.compress(input) + p.compress(input) + p.compress(input)
        assertArrayEquals(silence(50) + speech + silence(500) + input +
            silence(300) + speech + silence(425), actual)
        assertEquals((3 * input.size - 250 * 24).toLong(), p.referenceSamples)
    }

    @Test fun preservationAndCompressionShareTheSameReferenceAcrossBlocks() {
        for (mode in PassagePause.Edges.entries) {
            val p = PassagePause("Read,", 1f, false)
            val control = PassagePause("Read,", 1f, false)
            val a = input + speech + silence(500)
            val ordinary = control.process(a) + control.process(a)
            repeat(2) { p.render(a) { mode } }
            assertEquals(ordinary.size.toLong(), p.referenceSamples)
        }
    }

    @Test fun compressionDoesNotRemoveQuietVoicesShortRunsOrUnconfirmedEdges() {
        val interrupted = silence(170) + shortArrayOf(328) + silence(170)
        val lowSpeech = ShortArray(24 * 300) { 70 }
        val breath = silence(140) + ShortArray(24 * 20) { 60 } + silence(140)
        for (a in listOf(speech + breath + speech, speech + interrupted + speech, speech + lowSpeech + speech, speech + lowSpeech,
            speech + silence(199), silence(600), speech, ShortArray(0))) {
            assertArrayEquals(a, PassagePause("Read.", 1f, false).compress(a))
        }
        val p = PassagePause("Read.", 1f, false)
        p.compress(speech)
        assertArrayEquals(silence(300) + speech, p.compress(silence(300) + speech))
    }

    @Test fun compressedTailAtArbitrarySampleAlignmentNeverChangesAJoin() {
        val first = speech + ShortArray(5881) { if (it % 11 == 0) 0 else 15 }
        val p = PassagePause("Read.", 1f, false)
        val out = p.compress(first)
        assertTrue(out.size in (first.size - 900)..(first.size - 860))
        assertEquals(0, out.last().toInt())
        assertArrayEquals(first + speech, out + p.compress(speech))
    }
}
