package com.labsii.voices.runner

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GeneratorCompatibilityTest {
    private val a = GeneratorProfile.STANDARD
    private val c = GeneratorProfile.COMPATIBLE
    private fun sample(profile: GeneratorProfile, rms: Double, peak: Double,
                       anchor: ProbePoint = ProbePoint(1.020, 6.12)) =
        GeneratorTrial(profile, true, true, false, HeartSignature(anchor, ProbePoint(rms, peak)),
            SpeechSample(2275, 1650), "test", "")
    private val broken = sample(a, 2.346, 8.076)
    private val good = sample(c, 2.754, 9.749)
    private suspend fun select(first: GeneratorTrial, other: GeneratorTrial? = null, force: Boolean = false) =
        GeneratorSelection.forHost(force) { if (it == a) first else checkNotNull(other) { "unexpected second test" } }

    @Test fun selectsCompatibilityOnlyWhenItCorrectsTheFixture() = runBlocking {
        val result = select(broken, good)
        assertEquals(listOf(a, c), result.trials.map { it.profile })
        assertEquals(c, result.automatic)
        assertEquals("fixture_confirmed", result.reason)
        assertEquals(c, result.selected!!.profile)
    }

    @Test fun healthyAnchorAndBothOutlierMetricsRequiredToTryAnotherWorker() = runBlocking {
        for (first in listOf(
            sample(a, 2.7506621, 9.7170887, ProbePoint(1.0196933, 6.1190367)), // Galaxy Tab A9+ beta2
            sample(a, 2.7504368, 9.7250175, ProbePoint(1.0193405, 6.1169772)), // Edge 30 neo beta2
            sample(a, 2.75, 9.73), sample(a, 2.346, 9.73), sample(a, 3.2, 8.076),
            sample(a, 2.346, 8.076, ProbePoint(1.21, 6.12)), broken.copy(signature = null),
            broken.copy(sample = SpeechSample(2950, 800)), broken.copy(canContinue = false))) {
            assertEquals(a, select(first).selected?.profile)
        }
    }

    @Test fun inconclusiveComparisonsNeverDisableWorkingStandardSpeech() = runBlocking {
        for (second in listOf(good.copy(passed = false), broken.copy(profile = c),
            good.copy(sample = SpeechSample(2375, 800)), good.copy(signature = null),
            sample(c, 2.754, 9.749, ProbePoint(1.055, 6.12)))) {
            assertEquals(a, select(broken, second).automatic)
        }
    }

    @Test fun onlyTypedNumericalFailureAfterSafeRetirementGetsAutomaticRetry() = runBlocking {
        val hard = broken.copy(passed = false, nonFiniteBeforePcm = true, signature = null, sample = null)
        assertEquals(c, select(hard, good.copy(signature = null)).selected?.profile)
        assertNull(select(hard.copy(nonFiniteBeforePcm = false)).selected)
        assertNull(select(hard.copy(canContinue = false)).selected)
        assertNull(select(hard, good.copy(passed = false)).selected)
    }

    @Test fun zeroAudioNativeGeneratorFailureCanSelectCDespiteHealthyCheckpoints() = runBlocking {
        val failed = good.copy(profile = a, passed = false, sample = null, generatorFailureBeforePcm = true)
        val result = select(failed, good)
        assertEquals(listOf(a,c), result.trials.map { it.profile })
        assertEquals("generator_failure_recovered", result.reason)
        assertEquals(c, result.automatic)
        assertNull(select(failed, good.copy(passed = false)).automatic)
        assertNull(select(failed.copy(canContinue = false)).selected)
    }

    @Test fun manualChoiceDoesNotOverwriteAutomaticRecommendation() = runBlocking {
        val normal = good.copy(profile = a)
        assertEquals(a, select(normal).automatic)
        val override = select(normal, good, true)
        assertEquals(a, override.automatic)
        assertEquals(c, override.selected?.profile)
        val unverified = select(normal.copy(passed = false), good, true)
        assertNull(unverified.automatic)
        assertEquals(c, unverified.selected?.profile)
        assertNull(select(normal, good.copy(passed = false), true).selected)
    }

    @Test fun slowerOrFasterIsNotEvidenceOfDistortion() = runBlocking {
        assertEquals(a, select(good.copy(profile = a, sample = SpeechSample(2275, 6600))).automatic)
        assertEquals(c, select(broken, good.copy(sample = SpeechSample(2275, 6600))).automatic)
    }

    @Test fun fixtureCannotBeUsedOnOtherTextVoicesSpeedOrPitch() {
        assertTrue(HeartFixture.matches("af_heart", HeartFixture.text, 100, 100))
        assertFalse(HeartFixture.matches("bf_emma", HeartFixture.text, 100, 100))
        assertFalse(HeartFixture.matches("af_heart", "A short reading sample.", 100, 100))
        assertFalse(HeartFixture.matches("af_heart", HeartFixture.text, 101, 100))
        assertFalse(HeartFixture.matches("af_heart", HeartFixture.text, 100, 99))
    }

    @Test fun bothObservationsMustBeValidAndFromOneCommandAndProfile() {
        val up = "KOKORO_STAGE command=2 nativePid=22 monoMs=0 bootMs=1 probe=heart1 profile=standard point=ups0 n=1024 rms=1.020 peak=6.12 invalid=0"
        val block = up.replace("ups0", "blocks012").replace("1.020", "2.346").replace("6.12", "8.076")
        fun read(vararg lines: String) = HeartProbe(a).also { x -> lines.forEach { x.accept(it) } }.signature()
        assertTrue(read(up, block)!!.suspect())
        assertNull(read(up, block, block))
        assertNull(read(block, up))
        assertNull(read(up, block.replace("command=2", "command=3")))
        assertNull(read(up, block.replace("standard", "precise")))
        assertNull(read(up, block.replace("invalid=0", "invalid=1")))
        assertNull(read(up, block.replace("2.346", "NaN")))
        assertNull(read(up, block.replace("n=1024", "n=512")))
    }
}
