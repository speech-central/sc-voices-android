// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference.*
import com.labsii.voices.runner.SpeechSample
import com.labsii.voices.system.PausePolicy.Source.*
import com.labsii.voices.system.PausePolicy.Timing
import org.junit.Assert.*
import org.junit.Test

class PausePolicyTest {
    private val cache = mutableMapOf<String, List<Double>>()
    private val store = object : BufferPolicy.Store {
        override fun read(key: String) = cache[key].orEmpty()
        override fun write(key: String, values: List<Double>) { cache[key] = values }
    }
    private val policy = PausePolicy(store)
    private val fast = SpeechSample(5000, 1000)
    private val slow = SpeechSample(1100, 1000)
    private val entered = 100_000L
    private val one = BufferPolicy.Work(listOf("Wait,"), 1f)
    private val two = BufferPolicy.Work(listOf("Wait,", "Another clause,"), 1f)
    private fun request(
        flag: Boolean? = false, until: Long = 0, setup: SpeechSample? = fast,
        rate: Float = 1f, scope: String = "gpu",
    ) = policy.begin(scope, rate, setup, Timing(until, entered, flag != null))

    private fun silence(ms: Int) = ShortArray(ms * 24)
    private fun speech(ms: Int) = ShortArray(ms * 24) { 5000 }
    private fun original(ms: Int) = silence(300) + speech(ms) + silence(500)
    private fun trimmed(ms: Int) = silence(50) + speech(ms) + silence(110)
    private fun passage(gap: Int = 200) = silence(300) + speech(500) + silence(gap) + speech(500) + silence(500)
    private val cut = silence(50) + speech(500) + silence(200) + speech(500) + silence(110)
    private fun PausePolicy.Request.render(
        ms: Int, cost: Long, at: Long = entered + cost,
        work: BufferPolicy.Work = one, index: Int = 0,
    ) = process(PassagePause("Wait,", 1f, false), original(ms), at, cost, work, index)

    @Test fun originalPreservesEveryBlockAndLeavesRegularRequestsAdaptive() {
        for (timing in listOf(Timing(0, entered, false), Timing(0, entered, true),
                Timing(entered + 800, entered, false), Timing(entered + 30000, entered, false))) {
            for (sample in listOf(fast, slow)) {
                val reading = policy.begin("gpu", 1f, sample, timing, originalPauses = true)
                for (i in 0..1) {
                    val pause = PassagePause("Wait,", 1f, false)
                    repeat(2) {
                        val expected = passage(400)
                        val result = reading.process(pause, expected.copyOf(), entered + 500, 500, two, i)
                        assertArrayEquals(expected, result)
                        assertFalse(reading.trim)
                        assertEquals(1f, reading.scale, 0f)
                    }
                }
                reading.finish(true)
            }
        }
        assertArrayEquals(trimmed(500), request(flag = null).render(500, 100))
    }

    @Test fun neitherSignalAlwaysTrimsEvenOnSlowHardware() {
        assertEquals(DEFAULT, Timing(0, entered, false).source)
        val r = request(null, setup = slow)
        assertArrayEquals(cut, r.process(PassagePause("Wait,", 1f, false), passage(), entered + 2000, 2000, one, 0))
        assertNull(r.reserveMs)
        assertEquals(1f, r.scale)
    }

    @Test fun eitherFlagStartsNowWithoutEnablingLow() {
        val timing = Timing(0, entered, true)
        assertEquals(OPENING, timing.source)
        assertEquals(entered, timing.untilMs)
        assertEquals(0L, timing.powerUntilMs)
        for (flag in listOf(false, true)) {
            assertArrayEquals(trimmed(5000), request(flag).render(5000, 1000))
            assertArrayEquals(trimmed(200), request(flag).render(200, 40))
            assertArrayEquals(original(5000), request(flag, setup = slow).render(5000, 4700))
            assertArrayEquals(original(5000), request(flag).render(5000, 4800))
            val r = request(flag, setup = null)
            assertArrayEquals(passage(260), r.process(PassagePause("Wait,", 1f, false), passage(), entered + 2000, 2000, one, 0))
        }
    }

    @Test fun openingUsesPlayableLengthAfterCandidateCuts() {
        // At 2x the threshold is 2 s of opening cover after ordinary cuts.
        val at = request(setup = null)
        assertArrayEquals(trimmed(3840), at.render(3840, 2000))
        assertEquals(.85f, at.scale)
        val below = request(setup = null)
        assertArrayEquals(trimmed(3838), below.render(3838, 1999))
        assertEquals(1f, below.scale)
        assertEquals(1999.0, below.reserveMs!!, .001)
        assertArrayEquals(original(200), request(setup = null).render(200, 0))
    }

    @Test fun deadlineWinsAndAccountsForSetupEvenWithoutFlag() {
        for (flag in listOf(null, false, true)) {
            val until = entered + 5000
            val t = Timing(until, entered, flag != null)
            assertEquals(DEADLINE, t.source)
            assertEquals(until, t.powerUntilMs)
            assertArrayEquals(trimmed(200), request(flag, entered + 22000, slow).render(200, 200, entered + 200))
            assertArrayEquals(trimmed(5000), request(flag, until).render(5000, 1000, until - 999))
            assertArrayEquals(original(5000), request(flag, until).render(5000, 4800, until - 999))
            assertArrayEquals(original(5000), request(flag, until).render(5000, 1000, until + 1))
            assertArrayEquals(original(5000), request(flag, entered).render(5000, 1000))
        }
    }

    @Test fun expiredTimestampsAreEmptyAndInvalidClocksCannotEnableLow() {
        for (raw in listOf(entered - 1, entered)) {
            val t = Timing(raw, entered, false)
            assertEquals(DEADLINE, t.source)
            assertEquals(0L, t.powerUntilMs)
        }
        for (raw in listOf(-1L, 0L, entered + 86_400_001, Long.MAX_VALUE)) {
            assertEquals(DEFAULT, Timing(raw, entered, false).source)
            assertEquals(OPENING, Timing(raw, entered, true).source)
            assertEquals(0L, Timing(raw, entered, true).powerUntilMs)
        }
    }

    @Test fun scaleFollowsReserveAndNeverTrimsWhileExtending() {
        for (flag in listOf(null, true, false)) {
            for ((remaining, gap) in listOf(15001 to 200, 15000 to 200, 10000 to 200, 9999 to 220,
                5000 to 220, 4999 to 240, 2000 to 240, 1999 to 260, 0 to 260, -400 to 260)) {
                val now = entered + 2000
                val r = request(flag, now + remaining)
                // One second of trimmed audio per wall second.
                val output = r.process(PassagePause("Wait,", 1f, false), passage(), now, 1360, one, 0)
                assertEquals(gap / 200f, r.scale)
                assertEquals(remaining > 15000, r.trim)
                assertArrayEquals(if (r.trim) cut else passage(gap), output)
            }
        }
    }

    @Test fun slowSynthesisProjectsLossAndHasNoCutoff() {
        val r = request(null, entered + 7500)
        r.process(PassagePause("Wait,", 1f, false), speech(2000), entered + 2500, 2500, one, 0)
        assertEquals(-1000.0, r.projectedMs!!, 0.01)
        assertEquals(1.3f, r.scale)
        assertArrayEquals(original(1200), request(null, entered).render(1200, 2000))
    }

    @Test fun increasesImmediatelyAndRecoversOneStepEveryThreeAcceptedRequests() {
        fun step(left: Long, accepted: Boolean = true): Float {
            val r = request(null, entered + 2000 + left)
            r.process(PassagePause("Wait,", 1f, false), passage(), entered + 2000, 2000, one, 0)
            r.finish(accepted)
            return r.scale
        }
        assertEquals(1f, step(20000))
        assertEquals(1.3f, step(0))
        assertEquals(1.3f, step(20000, false))
        repeat(2) { assertEquals(1.3f, step(20000)) }
        assertEquals(1.2f, step(20000))
        repeat(2) { assertEquals(1.2f, step(20000)) }
        assertEquals(1.1f, step(20000))
        assertEquals(1.3f, step(0))
        assertArrayEquals(trimmed(5000), request(true).render(5000, 1000))
        assertArrayEquals(trimmed(200), request(null).render(200, 50))
    }

    @Test fun fiveSecondsAtPointNineFiveProjectsThreeAndAHalfSeconds() {
        val r = request(null, entered + 7000)
        r.process(PassagePause("Wait,", 1f, false), speech(1900), entered + 2000, 2000, one, 0)
        assertEquals(3500.0, r.projectedMs!!, 0.01)
        assertEquals(1.2f, r.scale)
    }

    @Test fun recoveryCountsFilesAndDoesNotLeakToAnotherReader() {
        val low = request(null, entered)
        low.render(1200, 2000)
        low.finish(true)
        val other = policy.begin("gpu", 1f, fast, Timing(entered + 30000, entered, false), 99)
        assertArrayEquals(trimmed(1200), other.render(1200, 2000))
        other.finish(false)
        repeat(3) { pass ->
            val r = request(null, entered + 30000)
            for (i in 0..1) {
                r.render(1200, 2000, entered + 2000L * (i + 1), two, i)
                assertEquals(if (pass < 2) 1.3f else 1.2f, r.scale)
            }
            r.finish(true)
        }
    }

    @Test fun openingTiersUseSpeedAndLength() {
        for ((cost, scale) in listOf(400L to .85f, 600L to 1f, 900L to 1f, 1000L to 1.1f, 1200L to 1.2f, 1360L to 1.3f)) {
            val r = request(true)
            r.process(PassagePause("Wait,", 1f, false), passage(), entered + cost, cost, one, 0)
            assertEquals(scale, r.scale)
        }
    }

    @Test fun shortHeadingsUsePreviousSpeedIfAvailable() {
        val short = silence(100) + speech(150) + silence(150) + speech(150) + silence(100)
        for (setup in listOf(slow, fast)) {
            val r = request(false, setup = setup)
            val out = r.process(PassagePause("Wait,", 1f, false), short, entered + 100, 100, one, 0)
            assertEquals(if (setup == slow) short.size + 30 * 24 else short.size - 50 * 24, out.size)
        }
    }

    @Test fun sameTextChunkNeverCombinesExpansionWithTrimming() {
        val r = request(null, entered + 2000)
        val p = PassagePause("Wait,", 1f, false)
        val a = r.process(p, passage(), entered + 2000, 2000, one, 0)
        val b = r.process(p, passage(), entered + 2300, 300, one, 0)
        assertArrayEquals(passage(260) + passage(260), a + b)
    }

    @Test fun multiChunkFileReservesRemainingWorkWithoutExtendingDeadline() {
        val r = request(null, entered + 1500, setup = slow)
        assertArrayEquals(original(200), r.render(200, 100, entered + 100, two, 0))
        assertArrayEquals(original(200), r.render(200, 100, entered + 600, two, 1))
        assertArrayEquals(trimmed(200), request(null, entered + 5000).render(200, 100, entered + 100, two, 0))
    }

    @Test fun openingUsesOnlyActualOutputAndResetsBetweenRequests() {
        val r = request()
        assertArrayEquals(trimmed(5000), r.render(5000, 1000, entered + 1000, two, 0))
        assertArrayEquals(trimmed(200), r.render(200, 40, entered + 1100, two, 1))
        assertArrayEquals(original(200), request(setup = slow).render(200, 40))
        val second = request(setup = slow)
        second.render(5000, 1000, entered + 1000, two, 0)
        assertArrayEquals(original(200), second.render(200, 40, entered + 5700, two, 1))
        val extended = request(setup = null)
        extended.process(PassagePause("Wait,", 1f, false), passage(), entered + 2000, 2000, two, 0)
        extended.render(200, 40, entered + 3300, two, 1)
        assertEquals(1080.0, extended.reserveMs!!, 0.001)
    }

    @Test fun learningIsRateAndBackendSpecificAndSurvivesRestart() {
        repeat(3) {
            val r = request()
            assertEquals(0.2, r.learnedRtf!!, 0.0001)
            r.observe(HIGH, 2000.0, 2000, 10000)
            r.finish(true)
        }
        assertArrayEquals(original(5000), request(rate = 1.02f).render(5000, 1000))
        assertEquals(1.0, PausePolicy(store).begin("gpu", 1f, fast, Timing(0, entered, true)).learnedRtf!!, 0.0001)
        assertEquals(0.4, request(rate = 2f).learnedRtf!!, 0.0001)
        assertEquals(0.2, request(scope = "compatible").learnedRtf!!, 0.0001)
    }

    @Test fun ignoresPowerSavingInvalidAndAbandonedWork() {
        val invalid = request()
        repeat(5) {
            invalid.observe(LOW, 2500.0, 1000, 10000)
            invalid.observe(NORMAL, 2500.0, 1000, 10000)
            invalid.observe(HIGH, 1199.0, 100, 10000)
            invalid.observe(HIGH, Double.NaN, 1000, 10000)
            invalid.observe(HIGH, Double.POSITIVE_INFINITY, 1000, 10000)
            invalid.observe(HIGH, 2500.0, 0, 10000)
            invalid.observe(HIGH, 2500.0, 10000, 10000)
        }
        invalid.finish(true)
        val abandoned = request()
        repeat(4) { abandoned.observe(HIGH, 2500.0, 1000, 10000) }
        abandoned.finish(false)
        assertTrue(cache.isEmpty())
    }

    @Test fun historyIsBoundedAndRecoversInBothDirections() {
        val r = request()
        repeat(20) { r.observe(HIGH, 2400.0, 1500, 10000) }
        r.observe(HIGH, 2400.0, 9500, 10000)
        r.finish(true)
        assertEquals(2, cache.size)
        assertTrue(cache.values.all { it.size == 5 })
        assertEquals(0.625, request().learnedRtf!!, 0.0001)
        for (cost in listOf(2400L, 1200L)) {
            val next = request()
            repeat(3) { next.observe(HIGH, 2400.0, cost, 10000) }
            next.finish(true)
            assertEquals(cost / 2400.0, request().learnedRtf!!, 0.0001)
        }
    }

    @Test fun defaultUsesOrdinaryTrimmedSpeedEvenWhenRawSpeedLooksFast() {
        val sentence = silence(300) + speech(1250) + silence(200)
        val r = request(null)
        // 1750 ms raw in 1500 ms, but just 1500 ms with ordinary trimming.
        val out = r.process(PassagePause("Read.", 1f, false), sentence, entered + 1500, 1500, one, 0)
        assertEquals(1.0, r.referenceSpeed!!, .001)
        assertEquals(1f, r.scale)
        assertArrayEquals(silence(50) + speech(1250) + silence(200), out)
        val unknown = request(null, setup = null)
        assertArrayEquals(trimmed(200), unknown.render(200, 0))
        assertEquals(1f, unknown.scale)
    }

    @Test fun referenceLearningIgnoresCompressionAndBufferExtensions() {
        for ((generation, expected) in listOf(100L to 1645, 1500L to 2040, 1750L to 2060)) {
            cache.clear()
            repeat(3) {
                val r = request(null, entered + if (generation == 100L) 60_000 else 1000)
                val p = PassagePause("Read.", 1f, false)
                val out = r.process(p, passage(), entered + generation, generation, one, 0)
                assertEquals(1750L * 24, p.referenceSamples)
                assertEquals(expected, out.size / 24)
                r.observe(HIGH, 2000.0, generation, 10_000, p.referenceSamples / 24.0)
                r.finish(true)
            }
            val reset = PausePolicy(store).begin("gpu", 1f, null, Timing(0, entered, false))
            reset.render(200, 100)
            assertEquals(1750.0 / generation, reset.referenceSpeed!!, .001)
            assertEquals(generation / 2000.0, reset.learnedRtf!!, .001)
        }
    }

    @Test fun compressionHysteresisUsesOnlyAcceptedRequestsAndTheSameReader() {
        fun scale(ms: Int, accepted: Boolean = true, caller: Int = 0): Float {
            val r = policy.begin("gpu", 1f, null, Timing(0, entered, false), caller)
            r.process(PassagePause("Read.", 1f, false), speech(ms), entered + 2000, 2000, one, 0)
            r.finish(accepted)
            return r.scale
        }
        assertEquals(1f, scale(2159))
        assertEquals(.85f, scale(2160, false))
        assertEquals(1f, scale(2120))
        assertEquals(.85f, scale(2160))
        assertEquals(1f, scale(2120, false, 1))
        assertEquals(.85f, scale(2100))
        assertEquals(1f, scale(2099))
    }

    @Test fun fastHeadingBypassesOpeningProtectionButNotARealDeadlineMiss() {
        val ultra = SpeechSample(15_000, 1000)
        for (flag in listOf(null, true, false)) {
            for (until in listOf(0L, entered + 501, entered + 60_000)) {
                val r = request(flag, until, ultra)
                val out = r.render(200, 500)
                assertEquals(.85f, r.scale)
                assertArrayEquals(trimmed(200), out)
            }
        }
        val late = request(null, entered + 400, ultra)
        assertArrayEquals(original(200), late.render(200, 500))
        late.finish(true)
        val recovered = request(null, entered + 5000, ultra)
        assertArrayEquals(trimmed(200), recovered.render(200, 500))
        assertEquals(.85f, recovered.scale)
    }

    @Test fun preserveFullPowerCapabilityWhenLowIsDeliberate() {
        val r = request(null, entered + 8000, SpeechSample(15_000, 1000))
        assertEquals(2000L, r.lowReserveMs())
        r.process(PassagePause("Read.", 1f, false), passage(), entered + 3000, 3000, one, 0, LOW)
        assertEquals(.85f, r.scale)
        assertEquals(15.0, r.referenceSpeed!!, .001)
        assertEquals(0L, request(setup = SpeechSample(1000, 1000)).lowReserveMs())
        val late = request(null, entered + 1000, fast)
        late.process(PassagePause("Read.", 1f, false), passage(), entered + 3000, 3000, one, 0, LOW)
        assertFalse(late.trim)
    }

    @Test fun liveSlowdownOverridesOptimisticHistory() {
        val learner = request()
        repeat(3) { learner.observe(HIGH, 6000.0, 400, 10_000, 5500.0) }
        learner.finish(true)
        val r = request(null, entered + 5800)
        r.process(PassagePause("Read.", 1f, false), speech(2000), entered + 2000, 2000, one, 0)
        assertEquals(1.0, r.referenceSpeed!!, .001)
        assertEquals(1.2f, r.scale)
    }

    @Test fun oneDecisionForEveryNativeBlockAndOnlyDeliveredAudioCounts() {
        val r = request(true)
        val p = PassagePause("Read.", 1f, false)
        val first = r.process(p, passage(), entered + 100, 100, two, 0)
        val next = r.process(p, passage(), entered + 200, 100, two, 0)
        assertEquals(.85f, r.scale)
        assertEquals(3615, (first.size + next.size) / 24)
        assertEquals(3750L * 24, p.referenceSamples)
        r.render(200, 40, entered + 300, two, 1)
        assertEquals(3615 - 200 + 360 - 72.0, r.reserveMs!!, .001)
    }

    @Test fun exactProjectedBoundariesUseReferenceSpeed() {
        // At 1.2x the next 30 s add exactly six seconds of cover.
        for ((remaining, expected) in listOf(3999L to 1.1f, 4000L to 1f, 9000L to 1f, 9001L to .85f)) {
            val now = entered + 2000
            val r = request(null, now + remaining)
            r.process(PassagePause("Read.", 1f, false), speech(2400), now, 2000, one, 0)
            assertEquals(remaining + 6000.0, r.projectedMs!!, .001)
            assertEquals(expected, r.scale)
            assertEquals(remaining > 9000L, r.trim)
        }
    }

    @Test fun historyFromAnOlderBuildCannotEnableCompressionByItself() {
        cache["gpu:10"] = listOf(10.0, 10.0, 10.0)
        val r = request(null, setup = null)
        assertEquals(.1, r.learnedRtf!!, .001)
        assertArrayEquals(trimmed(200), r.render(200, 60))
        assertEquals(1f, r.scale)
    }
}
