/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import kotlin.math.abs

enum class GeneratorProfile(val id: String) { STANDARD("standard"), COMPATIBLE("precise") }

/** Calibration v1 is valid only for the pinned model and this exact af_heart fixture at 1x. */
internal object HeartFixture {
    const val text = "This is a short reading sample."
    fun matches(voice: String, phrase: String?, rate: Int, pitch: Int) =
        voice == "af_heart" && phrase == text && rate == 100 && pitch == 100
}

internal data class ProbePoint(val rms: Double, val peak: Double) {
    fun near(r: Double, p: Double, tolerance: Double): Boolean =
        abs(rms / r - 1) <= tolerance && abs(peak / p - 1) <= tolerance
}

internal data class HeartSignature(val up: ProbePoint, val blocks: ProbePoint) {
    // If the input to the suspect blocks already differs, the fixture is not comparable.
    private fun comparable() = up.near(1.020, 6.12, 0.05)
    fun suspect(): Boolean {
        if (!comparable()) return false
        val r = blocks.rms / 2.75 - 1
        val p = blocks.peak / 9.73 - 1
        return (r < -0.10 && p < -0.10) || (r > 0.10 && p > 0.10)
    }
    fun confirms(first: HeartSignature) = first.suspect() && comparable() &&
        up.near(first.up.rms, first.up.peak, 0.02) && blocks.near(2.75, 9.73, 0.05)
}

/** Two readings from one command in one worker. Missing, malformed or repeated evidence is inconclusive. */
internal class HeartProbe(private val profile: GeneratorProfile) {
    private var command: Long? = null
    private var up: ProbePoint? = null
    private var blocks: ProbePoint? = null
    private var ambiguous = false

    @Synchronized fun accept(line: String) {
        if (!line.startsWith("KOKORO_STAGE ") || " probe=heart1 " !in line) return
        val fields = line.split(' ').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val id = fields["command"]?.toLongOrNull()
        val rms = fields["rms"]?.toDoubleOrNull()
        val peak = fields["peak"]?.toDoubleOrNull()
        if (fields["profile"] != profile.id || fields["n"] != "1024" || fields["invalid"] != "0" ||
            id == null || id <= 0 || (command != null && command != id) ||
            rms == null || !rms.isFinite() || rms < 0 || peak == null || !peak.isFinite() || peak < rms) {
            ambiguous = true
            return
        }
        command = id
        val p = ProbePoint(rms, peak)
        when (fields["point"]) {
            "ups0" -> if (up == null && blocks == null) up = p else ambiguous = true
            "blocks012" -> if (up != null && blocks == null) blocks = p else ambiguous = true
            else -> ambiguous = true
        }
    }

    @Synchronized fun signature(): HeartSignature? {
        if (ambiguous) return null
        return HeartSignature(up ?: return null, blocks ?: return null)
    }
}

internal data class GeneratorTrial(
    val profile: GeneratorProfile, val passed: Boolean, val canContinue: Boolean,
    val nonFiniteBeforePcm: Boolean, val signature: HeartSignature?, val sample: SpeechSample?,
    val renderer: String?, val report: String, val generatorFailureBeforePcm: Boolean = false,
)

internal object GeneratorSelection {
    data class Result(val trials: List<GeneratorTrial>, val selected: GeneratorTrial?,
                      val automatic: GeneratorProfile?, val reason: String)

    suspend fun forHost(forceCompatibility: Boolean, run: suspend (GeneratorProfile) -> GeneratorTrial): Result {
        val a = run(GeneratorProfile.STANDARD)
        val first = a.signature
        val suspect = a.passed && first?.suspect() == true && (a.sample?.audioMs ?: -1L) in 2225L..2325L
        val hardFailure = !a.passed && (a.nonFiniteBeforePcm || a.generatorFailureBeforePcm)
        if (!a.canContinue || (!suspect && !hardFailure && !forceCompatibility)) {
            val selected = a.takeIf { it.passed && !forceCompatibility }
            return Result(listOf(a), selected, a.profile.takeIf { a.passed }, "standard")
        }
        val c = run(GeneratorProfile.COMPATIBLE)
        val confirmed = suspect && c.signature?.confirms(first) == true &&
            a.sample != null && c.sample != null && abs(a.sample.audioMs - c.sample.audioMs) <= 25
        val auto = when {
            c.passed && (hardFailure || confirmed) -> c
            a.passed -> a
            else -> null
        }
        val use = if (forceCompatibility) c.takeIf { it.passed } else auto
        val reason = when {
            c.passed && hardFailure -> if (a.nonFiniteBeforePcm) "nonfinite_recovered" else "generator_failure_recovered"
            c.passed && confirmed -> "fixture_confirmed"
            forceCompatibility -> "user_override"
            a.passed -> "inconclusive_keep_standard"
            else -> "synthesis_failed"
        }
        return Result(listOf(a, c), use, auto?.profile, reason)
    }
}
