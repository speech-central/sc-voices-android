// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference.*
import com.labsii.voices.runner.SpeechSample
import com.labsii.voices.system.PausePolicy.Mode.*
import org.junit.Assert.*
import org.junit.Test

class PausePolicyTest {
    private val cache = mutableMapOf<String, List<Double>>()
    private val store = object : BufferPolicy.Store {
        override fun read(key: String) = cache[key].orEmpty()
        override fun write(key: String, values: List<Double>) { cache[key] = values }
    }
    private val slow = SpeechSample(2_499, 2_000)
    private val fast = SpeechSample(2_500, 2_000)
    private val idle = 120_000L
    private fun service() = PausePolicy(store, idle)

    @Test fun initialDecisionUsesTheSetupBoundaryAndPreservesUnknownInstalls() {
        assertEquals(COMMA_ONLY, service().begin("gpu", 1f, slow, 0).mode)
        assertEquals(FULL, service().begin("gpu", 1f, fast, 0).mode)
        assertEquals(FULL, service().begin("gpu", 1f, null, 0).mode)
    }

    @Test fun performanceChangesApplyInEitherDirectionOnlyAfterAnIdleGap() {
        val p = service()
        val first = p.begin("gpu", 1f, slow, 0)
        repeat(3) { first.observe(HIGH, 2500.0, 2000, 10000) }
        assertEquals(COMMA_ONLY, first.mode)
        first.finish(200_000, true) // A long synthesis is not an idle interval.
        val next = p.begin("gpu", 1f, fast, 200_000 + idle - 1)
        assertEquals(COMMA_ONLY, next.mode)
        next.finish(320_500, true)
        val faster = p.begin("gpu", 1f, slow, 320_500 + idle)
        assertEquals(FULL, faster.mode)
        repeat(3) { faster.observe(HIGH, 2499.0, 2000, 10000) }
        faster.finish(450_000, true)
        assertEquals(FULL, p.begin("gpu", 1f, slow, 450_001).mode)
        assertEquals(COMMA_ONLY, service().begin("gpu", 1f, fast, 451_000).mode)
    }

    @Test fun existingInstallsLearnFromSeparateRequestsAcrossRestarts() {
        repeat(3) { i ->
            val r = service().begin("gpu", 1f, null, i * 3000L)
            assertEquals(FULL, r.mode)
            r.observe(HIGH, 1700.0, 2000, 10000)
            r.finish(i * 3000L + 2000, true)
        }
        assertEquals(COMMA_ONLY, service().begin("gpu", 1f, null, 10000).mode)
    }

    @Test fun ignoresPowerSavingInvalidAndAbandonedWork() {
        val p = service()
        val invalid = p.begin("gpu", 1f, slow, 0)
        repeat(5) {
            invalid.observe(LOW, 2500.0, 1000, 10000)
            invalid.observe(NORMAL, 2500.0, 1000, 10000)
            invalid.observe(HIGH, 1199.0, 100, 10000)
            invalid.observe(HIGH, Double.NaN, 1000, 10000)
            invalid.observe(HIGH, Double.POSITIVE_INFINITY, 1000, 10000)
            invalid.observe(HIGH, 2500.0, 0, 10000)
            invalid.observe(HIGH, 2500.0, 10000, 10000)
        }
        invalid.finish(1000, true)
        val abandoned = p.begin("gpu", 1f, slow, 1500)
        repeat(4) { abandoned.observe(HIGH, 2500.0, 1000, 10000) }
        abandoned.finish(6000, false)
        assertTrue(cache.isEmpty())
    }

    @Test fun oneStallDoesNotOverrideNormalSpeedAndHistoryIsBounded() {
        val r = service().begin("gpu", 1f, slow, 0)
        repeat(20) { r.observe(HIGH, 2400.0, 1500, 10000) }
        r.observe(HIGH, 2400.0, 9500, 10000)
        r.finish(40000, true)
        assertEquals(5, cache.values.single().size)
        assertEquals(FULL, service().begin("gpu", 1f, slow, 41000).mode)
    }

    @Test fun speedChangesDoNotSwitchModeMidBookOrContaminateOtherRates() {
        val p = service()
        val r = p.begin("standard", 1f, fast, 0)
        repeat(3) { r.observe(HIGH, 1700.0, 2000, 10000) }
        r.finish(6000, true)
        val otherRate = p.begin("standard", 2f, slow, 7000)
        assertEquals(FULL, otherRate.mode)
        otherRate.finish(9000, true)
        assertEquals(COMMA_ONLY, service().begin("standard", 1.02f, fast, 9100).mode)
        assertEquals(FULL, service().begin("standard", 2f, fast, 9100).mode)
        assertEquals(FULL, service().begin("compatible", 1f, fast, 9100).mode)
    }
}
