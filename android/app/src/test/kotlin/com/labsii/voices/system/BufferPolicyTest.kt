// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference.*
import org.junit.Assert.*
import org.junit.Test

class BufferPolicyTest {
    private val asleep = BufferPolicy.State(false, true, true)
    private val awake = BufferPolicy.State(true, false, false)
    private val phrase = "Turn left at the next street."
    private val work = BufferPolicy.Work(listOf(phrase), 1f)
    private val now = 60_000L
    private val ample = now + 90_000L

    private fun trained(lows: Int = 0) = BufferPolicy().apply {
        select("heart")
        repeat(3) { record(work, 0, HIGH, 2_079, 2_100.0, 10_000, true, false) }
        repeat(lows) { record(work, 0, LOW, 6_050, 2_100.0, 30_000, true, false) }
    }

    @Test fun deadlineBelongsToSelectedEngine() {
        assertEquals("com.labsii.voices:buffer-until-ms", BufferPolicy.key("com.labsii.voices"))
        assertEquals("com.labsii.voices.preview:buffer-until-ms", BufferPolicy.key("com.labsii.voices.preview"))
    }

    @Test fun screenKeyguardAndDisplayAreAllRequired() {
        val p = trained()
        for (mask in 0..7) {
            val state = BufferPolicy.State(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0)
            assertEquals(if (mask == 6) LOW else HIGH, p.decide(state, ample, now, work, 0).mode)
        }
    }

    @Test fun invalidOrMissingOrExpiredDeadlinesAreImmediate() {
        val p = trained()
        for (deadline in listOf(-1, 0, now - 1, now, now + 1, 1_800_000_000_000, Long.MAX_VALUE)) {
            assertEquals(HIGH, p.decide(asleep, deadline, now, work, 0).mode)
        }
    }

    @Test fun recoveryAndSetupOverrideAllPreferences() {
        val p = trained()
        assertEquals(HIGH, p.decide(asleep, ample, now, work, 0, true).mode)
        assertEquals(HIGH, p.decide(awake.copy(severe = true), ample, now, work, 0, true).mode)
    }

    @Test fun severeThermalIsOnlyAFallbackAndAccessibilityWins() {
        val p = trained()
        assertEquals(HIGH, p.decide(awake.copy(warm = true), ample, now, work, 0).mode)
        assertEquals(NORMAL, p.decide(awake.copy(severe = true), 0, now, work, 0).mode)
        assertEquals(NORMAL, p.decide(asleep.copy(severe = true), now, now, work, 0).mode)
        assertEquals(LOW, p.decide(asleep.copy(severe = true), ample, now, work, 0).mode)
        assertEquals(HIGH, p.decide(awake.copy(severe = true, spokenFeedback = true), ample, now, work, 0).mode)
    }

    @Test fun wakeOrDelayCanRevokeLowMidRequest() {
        val p = trained()
        val two = BufferPolicy.Work(listOf(phrase, phrase), 1f)
        assertEquals(LOW, p.decide(asleep, ample, now, two, 0).mode)
        assertEquals(HIGH, p.decide(awake, ample, now + 7000, two, 1).mode)
        assertEquals(HIGH, p.decide(asleep, ample, ample - 5000, two, 1).mode)
    }

    @Test fun priorLearnsConservativelyAndResetsForNewVoice() {
        val p = trained()
        val first = p.decide(asleep, ample, now, work, 0)
        assertTrue(first.predictedMs in 8_400..8_600)
        repeat(3) { p.record(work, 0, LOW, 6_050, 2_100.0, 30_000, true, false) }
        assertEquals(6250.0, p.decide(asleep, ample, now, work, 0).predictedMs.toDouble(), 1.0)
        p.select("bella")
        assertEquals("calibrating", p.decide(asleep, ample, now, work, 0).reason)
    }

    @Test fun shortOrCorruptedSamplesCannotEstablishBaseline() {
        val p = BufferPolicy()
        val tiny = BufferPolicy.Work(listOf("Ok."), 1f)
        repeat(5) {
            p.record(tiny, 0, HIGH, 1000, 2000.0, 3000, true, false)
            p.record(work, 0, HIGH, 400, 500.0, 3000, true, false)
            p.record(work, 0, HIGH, 4_000, 2000.0, 3000, true, false)
            p.record(work, 0, HIGH, 50, Double.NaN, 3000, true, false)
            p.record(work, 0, HIGH, 500, 2000.0, 3000, false, false)
            p.record(work, 0, NORMAL, 500, 2000.0, 3000, true, false)
        }
        assertEquals("calibrating", p.decide(asleep, ample, now, work, 0).reason)
        val calibrated = trained()
        assertEquals(LOW, calibrated.decide(asleep, ample, now, tiny, 0).mode)
        assertEquals(HIGH, calibrated.decide(asleep, now + 500, now, tiny, 0).mode)
        assertEquals(HIGH, calibrated.decide(awake, ample, now, tiny, 0).mode)
    }

    @Test fun entireFileMustFitBeforeLowStarts() {
        val p = trained()
        val text = BufferPolicy.Work(List(8) { phrase }, 1f)
        assertEquals("buffer", p.decide(asleep, ample, now, text, 0).reason)
        assertEquals(LOW, p.decide(asleep, ample, now, text, 7).mode)
        val need = p.decide(asleep, ample, now, work, 0).let { it.predictedMs + it.reserveMs }
        assertEquals(LOW, p.decide(asleep, now + need, now, work, 0).mode)
        assertEquals(HIGH, p.decide(asleep, now + need, now + 1, work, 0).mode)
    }

    @Test fun noHugeNoninterruptibleCommand() {
        val p = trained()
        assertEquals("long-chunk", p.decide(asleep, ample, now, BufferPolicy.Work(listOf("w".repeat(320)), 1f), 0).reason)
        assertEquals("large", p.decide(asleep, ample, now, BufferPolicy.Work(listOf("ç".repeat(201)), 1f), 0).reason)
        assertEquals("large", p.decide(asleep, ample, now, BufferPolicy.Work(listOf("0".repeat(60)), 1f), 0).reason)
    }

    @Test fun savingOnlyAffectsVariableAllowanceWhenCalibrated() {
        for (n in 0..3) {
            val p = trained(n)
            val d = p.decide(asleep, ample, now, work, 0)
            val saver = p.decide(asleep.copy(saving = true), ample, now, work, 0)
            assertEquals(d.predictedMs, saver.predictedMs)
            assertTrue(saver.reserveMs >= 1000 + d.predictedMs * .12)
            if (n < 3) assertEquals(d, saver) else assertTrue(saver.reserveMs < d.reserveMs)
        }
    }

    @Test fun interruptedOrLateLowNeedsThreeSuccessfulHighs() {
        for (miss in listOf(true, false)) {
            val p = trained()
            p.record(work, 0, LOW, 8000, 2100.0, 30000, miss, miss)
            repeat(3) {
                assertEquals("recovering", p.decide(asleep, ample, now, work, 0).reason)
                p.record(work, 0, HIGH, 2079, 2100.0, 10000, true, false)
            }
            assertEquals(LOW, p.decide(asleep, ample, now, work, 0).mode)
        }
    }

    @Test fun rateIsAppliedOnceAndRecentSlowdownMattersImmediately() {
        val fast = BufferPolicy.Work(listOf(phrase), 2f)
        val p = BufferPolicy()
        repeat(3) { p.record(fast, 0, HIGH, 1200, 1300.0, 10000, true, false) }
        val before = p.decide(asleep, ample, now, fast, 0)
        assertEquals(5000.0, before.predictedMs.toDouble(), 1.0)
        p.record(fast, 0, HIGH, 2400, 1300.0, 10000, true, false)
        assertTrue(p.decide(asleep, ample, now, fast, 0).predictedMs > before.predictedMs * 1.9)
    }

    @Test fun thermalFallbackOnlyEntersAtSevereAndClearsBelowModerate() {
        val g = BufferPolicy.ThermalGate()
        assertFalse(g.update(false, false))
        assertFalse(g.update(false, true))
        assertTrue(g.update(true, true))
        assertTrue(g.update(false, true))
        assertFalse(g.update(false, false))
    }

    @Test fun twoSamplesReplaceThePriorEvenBeforeReserveRelaxes() {
        assertEquals(7383.0, trained(1).decide(asleep, ample, now, work, 0).predictedMs.toDouble(), 1.0)
        assertEquals(6250.0, trained(2).decide(asleep, ample, now, work, 0).predictedMs.toDouble(), 1.0)
    }

    @Test fun restoredCostsRequireMatchingDurationAndCleanHistory() {
        val cache = mutableMapOf<String, List<Double>>()
        val store = object : BufferPolicy.Store {
            override fun read(key: String) = cache[key].orEmpty()
            override fun write(key: String, values: List<Double>) { cache[key] = values }
        }
        fun start(voice: String = "heart", gpu: String = "driver1") =
            BufferPolicy(store).apply { select(voice, gpu) }
        fun mode(p: BufferPolicy) = p.decide(asleep, ample, now, work, 0).mode
        val p = start()
        repeat(2) { p.record(work, 0, HIGH, 2079, 2100.0, 10000, true, false) }
        repeat(2) { p.record(work, 0, LOW, 6050, 2100.0, 30000, true, false) }
        assertEquals(HIGH, mode(start()))
        p.record(work, 0, LOW, 6050, 2100.0, 30000, true, false)
        assertEquals(LOW, mode(start()))
        assertEquals(HIGH, mode(start(gpu = "driver2")))
        val other = start("bella")
        assertEquals(HIGH, mode(other))
        repeat(2) { other.record(work, 0, HIGH, 2079, 2100.0, 10000, true, false) }
        assertEquals(6250.0, other.decide(asleep, ample, now, work, 0).predictedMs.toDouble(), 1.0)
        p.record(work, 0, LOW, 6050, 2100.0, 30000, true, true)
        assertEquals(HIGH, mode(start()))
    }

    @Test fun dynamicProsodyKeepsCalibrationAndUsesCurrentRate() {
        val p = BufferPolicy()
        val pitches = listOf(.99f, 1.06f, 1.04f, .96f, 1.10f, .95f)
        val rates = listOf(1.15f, 1.15f, 1.15f, 1.15f, 1.03f, 1.15f)
        var fast = 0L
        for (i in pitches.indices) {
            p.selectDynamic("test", "heart", "gpu", rates[i], pitches[i])
            val work = BufferPolicy.Work(listOf(if (i == 0) "A tiny one." else phrase), rates[i])
            val d = p.decide(asleep, ample, now, work, 0)
            when (i) {
                0 -> assertEquals("calibrating", d.reason)
                1, 2 -> assertEquals("calibrating", d.reason)
                else -> assertEquals(LOW, d.mode)
            }
            if (i == 3) fast = d.predictedMs
            if (i == 4) assertTrue(d.predictedMs > fast)
            if (i < 3) p.record(work, 0, HIGH, 300, 2100.0, 10_000, true, false)
            assertEquals(HIGH, p.decide(asleep, 0, now, work, 0).mode)
        }
    }

    @Test fun boundedVariationPreservesRecoveryAndRejectsDrift() {
        fun prepared() = BufferPolicy().apply {
            selectDynamic("test", "heart", "gpu", 1f, 1f)
            repeat(2) { record(work, 0, HIGH, 350, 2100.0, 10_000, true, false) }
        }
        val p = prepared()
        for (x in listOf(.85f, 1.05f, 1.10f, 1.15f)) {
            p.selectDynamic("test", "heart", "gpu", x, x)
            assertEquals(LOW, p.decide(asleep, ample, now, work, 0).mode)
        }
        p.selectDynamic("test", "heart", "gpu", 1.16f, 1f)
        assertEquals("calibrating", p.decide(asleep, ample, now, work, 0).reason)
        val q = prepared()
        q.backOff()
        q.selectDynamic("test", "heart", "gpu", 1.06f, .95f)
        assertEquals("recovering", q.decide(asleep, ample, now, work, 0).reason)
        val r = prepared()
        r.selectDynamic("test", "heart", "gpu", 1f, 1.30f)
        assertEquals("calibrating", r.decide(asleep, ample, now, work, 0).reason)
    }

    @Test fun dynamicHistoryIsIsolatedAcrossScopesAndRestoredOnMatchingStarts() {
        val cache = mutableMapOf<String,List<Double>>()
        val storage = object : BufferPolicy.Store {
            override fun read(key: String) = cache[key].orEmpty()
            override fun write(key: String, values: List<Double>) { cache[key] = values }
        }
        val p = BufferPolicy(storage)
        p.selectDynamic("test", "heart", "gpu", 1f, .95f)
        repeat(3) { p.record(work, 0, LOW, 600, 2100.0, 10_000, true, false) }
        fun checkStart(scope: String, voice: String, gpu: String) = BufferPolicy(storage).run {
            selectDynamic(scope, voice, gpu, 1f, 1.08f)
            decide(asleep, ample, now, work, 0).mode
        }
        assertEquals(LOW, checkStart("test", "heart", "gpu"))
        assertEquals(HIGH, checkStart("new-test", "heart", "gpu"))
        assertEquals(HIGH, checkStart("test", "bella", "gpu"))
        assertEquals(HIGH, checkStart("test", "heart", "other-gpu"))
    }

    @Test fun dynamicAfterTwoUntimedSuccessesAndNewTestIsolation() {
        val q = BufferPolicy.Warmup()
        val ordinary = BufferPolicy()
        val timed = BufferPolicy()
        for (pitch in listOf(.96f, 1.04f, 1.01f)) {
            ordinary.select("heart:$pitch")
            val w = if (pitch == .96f) BufferPolicy.Work(listOf("Chapter one."),1.15f) else work
            assertEquals("no-deadline", ordinary.decide(asleep, 0, now, w, 0).reason)
            ordinary.record(w, 0, HIGH, 340, 2100.0, 10000, true, false)
            ordinary.lastHigh?.let { q.remember("a", BufferPolicy.Baseline(1.15f,pitch,it.first,it.second)) }
        }
        timed.selectDynamic("test", "heart", "gpu", 1.03f, 1.09f)
        q.transfer("a",timed)
        assertEquals(LOW, timed.decide(asleep,ample,now,work,0).mode)
        timed.selectDynamic("test2","heart","gpu",1.03f,1.09f)
        q.transfer("a",timed)
        assertEquals("calibrating", timed.decide(asleep,ample,now,work,0).reason)
        repeat(2) { q.remember("a", BufferPolicy.Baseline(1.15f,1f,.1,72.0)) }
        q.transfer("b",timed)
        assertEquals("calibrating", timed.decide(asleep,ample,now,work,0).reason)
        repeat(2) { q.remember("b", BufferPolicy.Baseline(2f,1f,.1,72.0)) }
        q.transfer("b",timed)
        assertEquals("calibrating", timed.decide(asleep,ample,now,work,0).reason)
    }

    @Test fun avoidLowBeforeLosingCadenceWithoutOverridingThermalFallback() {
        val p = trained(3)
        val ampleDecision = p.decide(asleep, ample, now, work, 0)
        val justFits = now + ampleDecision.predictedMs + ampleDecision.reserveMs
        assertEquals(LOW, p.decide(asleep, justFits, now, work, 0).mode)
        val reserve = ampleDecision.reserveMs + 1
        val d = p.decide(asleep, justFits, now, work, 0, lowReserveMs = reserve)
        assertEquals(HIGH, d.mode)
        assertEquals("cadence", d.reason)
        assertEquals(reserve, d.reserveMs)
        assertEquals(LOW, p.decide(asleep, justFits + 1, now, work, 0, lowReserveMs = reserve).mode)
        assertEquals(NORMAL, p.decide(asleep.copy(severe = true), ample, now, work, 0,
            lowReserveMs = ample - now).mode)
    }
}
