// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference
import com.labsii.voices.runner.SpeechSample
import kotlin.math.roundToInt

/** Owned by the serialized synthesis thread. Speed is audio ms / generation ms. */
internal class PausePolicy(private val store: BufferPolicy.Store) {
    enum class Source { DEFAULT, OPENING, DEADLINE }

    // Ordered by increasing buffer protection. Every expansion preserves both edges.
    private enum class Action(val scale: Float) {
        COMPRESS(PassagePause.COMPRESSED_SCALE), TRIM(1f), PRESERVE(1f),
        EXTEND_10(1.1f), EXTEND_20(1.2f), EXTEND_30(1.3f)
    }

    /** An elapsed deadline is still a timing signal, but can never authorize LOW. */
    class Timing(rawDeadline: Long, enteredMs: Long, hasStandalone: Boolean) {
        val source = when {
            rawDeadline > 0 && rawDeadline - enteredMs <= 86_400_000L -> Source.DEADLINE
            hasStandalone -> Source.OPENING
            else -> Source.DEFAULT
        }
        val untilMs = if (source == Source.DEADLINE) rawDeadline else enteredMs
        val powerUntilMs = if (untilMs > enteredMs) untilMs else 0L
    }

    // Only accepted requests advance recovery. Keep one active reader in memory.
    private data class Recovery(val reader: String, val level: Action, val comfortable: Int)
    private var previous: Recovery? = null

    private fun median(key: String): Double? {
        val speeds = store.read(key).takeLast(WINDOW).filter { it.isFinite() && it > 0 }.sorted()
        if (speeds.size < MIN_SAMPLES) return null
        return (speeds[(speeds.size - 1) / 2] + speeds[speeds.size / 2]) / 2
    }

    fun begin(scope: String, rate: Float, setup: SpeechSample?, timing: Timing, caller: Int = 0, originalPauses: Boolean = false): Request {
        val key = "$scope:${(rate * 10).roundToInt()}"
        val reader = "$caller:$key"
        // Setup is recorded at 1x. Old raw-only history cannot certify compression.
        val initial = setup?.speed?.div(rate.toDouble())?.takeIf { it > 0 && it.isFinite() }
        val rawSpeed = median(key) ?: initial
        return Request(key, reader, rate, timing, rawSpeed?.let { 1.0 / it }, median("ref:$key"), initial, originalPauses)
    }

    inner class Request(
        private val key: String,
        private val reader: String,
        private val rate: Float,
        private val timing: Timing,
        val learnedRtf: Double?,
        private val learnedReference: Double?,
        private val initial: Double?,
        private val originalPauses: Boolean,
    ) {
        private val pending = ArrayDeque<Pair<Double, Double>>()
        private var playableUntilMs = timing.untilMs.toDouble()
        private var decidedIndex = -1
        private val sameReader = previous?.takeIf { it.reader == reader }
        private val prior = sameReader?.takeIf { timing.source == Source.DEADLINE }
        private var action = Action.TRIM
        private var peak = Action.COMPRESS
        var projectedMs: Double? = null
            private set
        var reserveMs: Double? = null
            private set
        var referenceSpeed: Double? = null
            private set
        val trim get() = action <= Action.TRIM
        val scale get() = action.scale

        // A faster HIGH path can avoid sacrificing cadence to a marginal LOW job.
        // BufferPolicy still owns thermal fallbacks, eligibility and safety margins.
        fun lowReserveMs(): Long {
            val high = learnedReference ?: initial ?: return 0
            if (high < ENTER) return 0
            // At 1.5x or faster, projected growth alone covers the target.
            val needed = if (high >= 1.5) 0L else kotlin.math.ceil(15_001 - growth(high)).toLong()
            return maxOf(2_000L, needed)
        }

        private fun stabilize(target: Action, ceiling: Action): Action {
            peak = maxOf(peak, target)
            val last = prior ?: return target
            if (peak >= last.level) return peak
            // All chunks must be comfortable. A multi-chunk request counts once.
            val recovered = if (last.comfortable >= 2) Action.entries[last.level.ordinal - 1] else last.level
            return minOf(recovered, ceiling)
        }

        // Only the opening estimate can credit audio emitted within this request.
        // A timed file must be complete before it can extend the client's buffer.
        private fun reserve(
            nowMs: Long, generationMs: Long, candidateMs: Double, liveRtf: Double?,
            work: BufferPolicy.Work, index: Int,
        ): Double? = when (timing.source) {
            Source.DEFAULT -> null
            Source.OPENING -> {
                val bufferedMs = (playableUntilMs - nowMs).coerceAtLeast(0.0)
                val expected = learnedReference ?: initial
                val costMs = maxOf(generationMs.toDouble(), expected?.let { candidateMs / it } ?: 0.0)
                if (costMs > 0) bufferedMs + candidateMs - costMs else 0.0
            }
            Source.DEADLINE -> {
                val left = work.remaining(index) - 1
                val rtf = maxOf(learnedRtf ?: 0.0, liveRtf ?: 0.0)
                val audioMs = work.totalUnits(index + 1) * 1000.0 / (15.0 * rate)
                timing.untilMs - nowMs - (audioMs * rtf + 200.0 * left)
            }
        }

        private fun choose(
            budget: Double?, speed: Double?, canCompress: Boolean,
        ): Action {
            val normal = if (canCompress) Action.COMPRESS else Action.TRIM
            if (budget == null) return normal
            val opening = timing.source == Source.OPENING
            val cover = if (opening) budget else requireNotNull(projectedMs)
            val pressure = level(cover)
            // A spent deadline (including forecast remaining work) overrides
            // speed caps. Opening from rest is not itself a missed deadline.
            if (!opening && budget <= 0) return maxOf(Action.PRESERVE, pressure)
            val s = speed ?: 0.0
            if (s >= 3.0) return normal
            if (s >= 2.0) return if (cover >= 2_000) normal else Action.TRIM
            if (budget < 1_000 && !opening) {
                // Give the next join priority over the longer-term forecast.
                return maxOf(Action.PRESERVE, cap(pressure, s))
            }
            if (s >= 1.5) return if (cover >= 5_000) normal else Action.PRESERVE
            if (cover > 15_000) return normal
            if (opening && speed == null) return Action.PRESERVE
            return cap(pressure, s)
        }

        /** Make one decision per text chunk when its first PCM arrives. No added wait. */
        fun process(
            pause: PassagePause, samples: ShortArray, nowMs: Long, generationMs: Long,
            work: BufferPolicy.Work, index: Int, energy: EnergyPreference = EnergyPreference.HIGH,
        ): ShortArray {
            val pcm = pause.render(samples) { candidateSamples ->
                if (decidedIndex != index) {
                    decidedIndex = index
                    val rawMs = samples.size / SAMPLES_PER_MS
                    val candidate = candidateSamples / SAMPLES_PER_MS
                    val liveRtf = if (generationMs > 0 && rawMs > 0) generationMs / rawMs else null
                    val live = if (liveRtf != null && candidate > 0) candidate / generationMs else null
                    val budget = reserve(nowMs, generationMs, candidate, liveRtf, work, index)
                    reserveMs = budget
                    // Never learn LOW as a reduction in hardware capability.
                    // Short headings are dominated by fixed overhead. For longer
                    // HIGH blocks react immediately to a sustained-speed shortfall.
                    val history = learnedReference ?: initial
                    val speed = when {
                        energy == EnergyPreference.LOW -> history ?: live
                        candidate < MIN_SAMPLE_MS || live == null -> history ?: live
                        learnedReference != null -> minOf(live, learnedReference)
                        else -> live
                    }
                    referenceSpeed = speed
                    val threshold = if (sameReader?.level == Action.COMPRESS) EXIT else ENTER
                    val reliable = learnedReference != null || (initial ?: 0.0) >= 3.0 ||
                        (candidate >= MIN_SAMPLE_MS && live != null && energy != EnergyPreference.LOW)
                    val canCompress = reliable && speed != null && speed >= threshold
                    projectedMs = budget?.let { it + growth(speed ?: 1.0) }
                    val target = choose(budget, speed, canCompress)
                    // Do not carry an emergency override into a recovered fast path.
                    val limit = when {
                        budget == null || budget <= 0 || speed == null -> Action.EXTEND_30
                        speed >= 3.0 -> target
                        speed >= 2.0 -> Action.TRIM
                        else -> cap(Action.EXTEND_30, speed)
                    }
                    action = if (originalPauses) Action.PRESERVE else stabilize(target, limit)
                }
                when (action) {
                    Action.COMPRESS -> PassagePause.Edges.COMPRESS
                    Action.TRIM -> PassagePause.Edges.TRIM
                    else -> PassagePause.Edges.KEEP
                }
            }
            val output = if (scale > 1f) PassagePause.extendInternal(pcm, scale) else pcm
            if (timing.source == Source.OPENING) {
                playableUntilMs = maxOf(playableUntilMs, nowMs.toDouble()) + output.size / SAMPLES_PER_MS
            }
            return output
        }

        // Both histories exclude adaptive silence. Raw speed predicts work.
        // Reference speed uses the ordinary 1.0x output with edge trimming.
        fun observe(
            applied: EnergyPreference, audioMs: Double, generationMs: Long, timeoutMs: Long,
            referenceMs: Double = audioMs,
        ) {
            if (applied != EnergyPreference.HIGH || generationMs !in 1 until timeoutMs ||
                !audioMs.isFinite() || audioMs < MIN_SAMPLE_MS ||
                !referenceMs.isFinite() || referenceMs <= 0 || referenceMs > audioMs + .001) return
            if (pending.size == WINDOW) pending.removeFirst()
            pending.addLast(audioMs / generationMs to referenceMs / generationMs)
        }

        fun finish(accepted: Boolean) {
            if (!accepted) return
            if (!originalPauses && decidedIndex >= 0) {
                val last = prior
                previous = when {
                    last != null && action == last.level && peak < last.level && last.comfortable < 2 ->
                        last.copy(comfortable = last.comfortable + 1)
                    else -> Recovery(reader, maxOf(action, peak), 0)
                }
            }
            if (pending.isEmpty()) return
            store.write(key, (store.read(key) + pending.map { it.first }).takeLast(WINDOW))
            val refKey = "ref:$key"
            store.write(refKey, (store.read(refKey) + pending.map { it.second }).takeLast(WINDOW))
        }
    }

    private companion object {
        const val SAMPLES_PER_MS = 24.0
        const val MIN_SAMPLE_MS = 1_200
        const val MIN_SAMPLES = 3
        const val WINDOW = 5
        const val ENTER = 1.08
        const val EXIT = 1.05
        const val HORIZON = 30_000.0

        fun growth(speed: Double) = HORIZON * speed - HORIZON

        fun level(ms: Double): Action = when {
            ms > 15_000 -> Action.TRIM
            ms >= 10_000 -> Action.PRESERVE
            ms >= 5_000 -> Action.EXTEND_10
            ms >= 2_000 -> Action.EXTEND_20
            else -> Action.EXTEND_30
        }

        fun cap(target: Action, speed: Double): Action = when {
            speed >= 1.5 -> minOf(target, Action.PRESERVE)
            speed >= 1.2 -> minOf(target, Action.EXTEND_10)
            speed >= ENTER -> minOf(target, Action.EXTEND_20)
            else -> target
        }
    }
}
