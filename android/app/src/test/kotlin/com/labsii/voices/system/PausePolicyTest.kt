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
            assertArrayEquals(original(200), request(flag).render(200, 40))
            assertArrayEquals(original(5000), request(flag, setup = slow).render(5000, 1000))
            assertArrayEquals(original(5000), request(flag).render(5000, 4800))
            val r = request(flag, setup = null)
            assertArrayEquals(passage(260), r.process(PassagePause("Wait,", 1f, false), passage(), entered + 2000, 2000, one, 0))
        }
    }

    @Test fun openingUsesPlayableLengthAfterCandidateCuts() {
        assertArrayEquals(trimmed(1040), request(setup = null).render(1040, 200))
        assertArrayEquals(original(1039), request(setup = null).render(1039, 200))
        assertArrayEquals(original(200), request(setup = null).render(200, 0))
    }

    @Test fun deadlineWinsAndAccountsForSetupEvenWithoutFlag() {
        for (flag in listOf(null, false, true)) {
            val until = entered + 5000
            val t = Timing(until, entered, flag != null)
            assertEquals(DEADLINE, t.source)
            assertEquals(until, t.powerUntilMs)
            assertArrayEquals(trimmed(200), request(flag, entered + 22000, slow).render(200, 200, entered + 200))
            assertArrayEquals(original(5000), request(flag, until).render(5000, 1000, until - 999))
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
                val output = r.process(PassagePause("Wait,", 1f, false), passage(), now, 2000, one, 0)
                assertEquals(gap / 200f, r.scale)
                assertEquals(remaining > 15000, r.trim)
                assertArrayEquals(if (r.trim) cut else passage(gap), output)
            }
        }
    }

    @Test fun slowSynthesisProjectsLossAndHasNoCutoff() {
        val r = request(null, entered + 7500)
        r.process(PassagePause("Wait,", 1f, false), passage(), entered + 2500, 2500, one, 0)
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
        r.process(PassagePause("Wait,", 1f, false), passage(100), entered + 2000, 2000, one, 0)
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
        for ((cost, scale) in listOf(1000L to 1f, 1500L to 1.1f, 1700L to 1.2f, 2200L to 1.3f)) {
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
            assertEquals(if (setup == slow) short.size + 30 * 24 else short.size, out.size)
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
        val r = request(null, entered + 1500)
        assertArrayEquals(original(200), r.render(200, 100, entered + 100, two, 0))
        assertArrayEquals(original(200), r.render(200, 100, entered + 600, two, 1))
        assertArrayEquals(trimmed(200), request(null, entered + 5000).render(200, 100, entered + 100, two, 0))
    }

    @Test fun openingUsesOnlyActualOutputAndResetsBetweenRequests() {
        val r = request()
        assertArrayEquals(trimmed(5000), r.render(5000, 1000, entered + 1000, two, 0))
        assertArrayEquals(trimmed(200), r.render(200, 40, entered + 1100, two, 1))
        assertArrayEquals(original(200), request().render(200, 40))
        val second = request()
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
        assertEquals(0.2, request(rate = 2f).learnedRtf!!, 0.0001)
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
        assertEquals(5, cache.values.single().size)
        assertEquals(0.625, request().learnedRtf!!, 0.0001)
        for (cost in listOf(2400L, 1200L)) {
            val next = request()
            repeat(3) { next.observe(HIGH, 2400.0, cost, 10000) }
            next.finish(true)
            assertEquals(cost / 2400.0, request().learnedRtf!!, 0.0001)
        }
    }
}
