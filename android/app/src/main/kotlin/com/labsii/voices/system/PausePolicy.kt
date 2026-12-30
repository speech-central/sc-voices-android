// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference
import com.labsii.voices.runner.SpeechSample
import kotlin.math.roundToInt

/** Owned by the serialized synthesis thread. RTF is generation time / playback time. */
internal class PausePolicy(private val store: BufferPolicy.Store) {
    enum class Source { DEFAULT, OPENING, DEADLINE }

    // Expansion and edge trimming are mutually exclusive, even for multi-block audio.
    private enum class Action(val scale: Float) {
        TRIM(1f), PRESERVE(1f), EXTEND_10(1.1f), EXTEND_20(1.2f), EXTEND_30(1.3f)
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

    fun begin(scope: String, rate: Float, setup: SpeechSample?, timing: Timing, caller: Int = 0): Request {
        val key = "$scope:${(rate * 10).roundToInt()}"
        val reader = "$caller:$key"
        if (timing.source == Source.DEFAULT) return Request(key, reader, rate, timing, null)
        val speeds = store.read(key).takeLast(WINDOW).sorted()
        val speed = if (speeds.size >= MIN_SAMPLES) {
            (speeds[(speeds.size - 1) / 2] + speeds[speeds.size / 2]) / 2
        } else setup?.speed
        val rtf = speed?.takeIf { it > 0 && it.isFinite() }?.let { 1.0 / it }
        return Request(key, reader, rate, timing, rtf)
    }

    inner class Request(
        private val key: String,
        private val reader: String,
        private val rate: Float,
        private val timing: Timing,
        val learnedRtf: Double?,
    ) {
        private val pending = ArrayDeque<Double>()
        private var playableUntilMs = timing.untilMs.toDouble()
        private var decidedIndex = -1
        private val prior = previous?.takeIf { timing.source == Source.DEADLINE && it.reader == reader }
        private var action = Action.TRIM
        private var peak = Action.TRIM
        var projectedMs: Double? = null
            private set

        private fun stabilize(target: Action): Action {
            peak = maxOf(peak, target)
            val last = prior ?: return target
            if (peak >= last.level) return peak
            // All chunks must be comfortable. A multi-chunk request counts once.
            return if (last.comfortable >= 2) Action.entries[last.level.ordinal - 1] else last.level
        }
        var reserveMs: Double? = null
            private set
        val trim get() = action == Action.TRIM
        val scale get() = action.scale

        // Only the opening estimate can credit audio emitted within this request.
        // A timed file must be complete before it can extend the client's buffer.
        private fun reserve(
            nowMs: Long, generationMs: Long, candidateMs: Double, liveRtf: Double?,
            work: BufferPolicy.Work, index: Int,
        ): Double? = when (timing.source) {
            Source.DEFAULT -> null
            Source.OPENING -> {
                val bufferedMs = (playableUntilMs - nowMs).coerceAtLeast(0.0)
                val costMs = maxOf(generationMs.toDouble(), candidateMs * (learnedRtf ?: 0.0))
                if (costMs > 0) bufferedMs + candidateMs - costMs else 0.0
            }
            Source.DEADLINE -> {
                val left = work.remaining(index) - 1
                val rtf = maxOf(learnedRtf ?: 0.0, liveRtf ?: 0.0)
                val audioMs = work.totalUnits(index + 1) * 1000.0 / (15.0 * rate)
                timing.untilMs - nowMs - (audioMs * rtf + 200.0 * left)
            }
        }

        /** Make one decision per text chunk when its first PCM arrives. No added wait. */
        fun process(
            pause: PassagePause, samples: ShortArray, nowMs: Long, generationMs: Long,
            work: BufferPolicy.Work, index: Int,
        ): ShortArray {
            val pcm = pause.process(samples) { candidateSamples ->
                if (decidedIndex != index) {
                    decidedIndex = index
                    val rawMs = samples.size / SAMPLES_PER_MS
                    val live = if (generationMs > 0 && rawMs > 0) generationMs / rawMs else null
                    val budget = reserve(nowMs, generationMs, candidateSamples / SAMPLES_PER_MS, live, work, index)
                    reserveMs = budget
                    // Short headings have disproportionately large fixed overhead.
                    val rtf = if (rawMs < MIN_SAMPLE_MS) learnedRtf ?: live else live ?: learnedRtf
                    // Project 30 seconds of wall time at raw synthesis speed.
                    val speed = rtf?.takeIf { it > 0 }?.let { 1.0 / it }
                    projectedMs = budget?.let { it + 30_000.0 * ((speed ?: 1.0) - 1.0) }
                    val target = when {
                        budget == null -> Action.TRIM
                        timing.source == Source.OPENING -> opening(budget, speed)
                        else -> {
                            val predicted = level(requireNotNull(projectedMs))
                            // Even a fast reader needs to get through the immediate join.
                            if (budget < 1_000) maxOf(Action.PRESERVE, predicted) else predicted
                        }
                    }
                    action = stabilize(target)
                }
                trim
            }
            // Any scale above 1 has bypassed both edge cuts. Use only the generated
            // signal as input, and only count the final samples toward opening cover.
            val output = if (scale > 1f) PassagePause.extendInternal(pcm, scale) else pcm
            if (timing.source == Source.OPENING) {
                playableUntilMs = maxOf(playableUntilMs, nowMs.toDouble()) + output.size / SAMPLES_PER_MS
            }
            return output
        }

        // PCM duration is after tempo adjustment and before any silence trimming.
        // Include only full-power work, regardless of the client's buffer deadline.
        fun observe(applied: EnergyPreference, audioMs: Double, generationMs: Long, timeoutMs: Long) {
            if (applied != EnergyPreference.HIGH || generationMs !in 1 until timeoutMs ||
                !audioMs.isFinite() || audioMs < MIN_SAMPLE_MS) return
            if (pending.size == WINDOW) pending.removeFirst()
            pending.addLast(audioMs / generationMs)
        }

        fun finish(accepted: Boolean) {
            if (!accepted) return
            if (decidedIndex >= 0) {
                val last = prior
                previous = when {
                    timing.source == Source.DEFAULT -> null
                    last != null && peak < last.level && last.comfortable < 2 ->
                        last.copy(comfortable = last.comfortable + 1)
                    else -> Recovery(reader, maxOf(action, peak), 0)
                }
            }
            if (pending.isEmpty()) return
            store.write(key, (store.read(key) + pending).takeLast(WINDOW))
        }
    }

    private companion object {
        const val SAMPLES_PER_MS = 24.0
        const val MIN_SAMPLE_MS = 1_200
        const val MIN_SAMPLES = 3
        const val WINDOW = 5

        fun level(ms: Double): Action = when {
            ms > 15_000 -> Action.TRIM
            ms >= 10_000 -> Action.PRESERVE
            ms >= 5_000 -> Action.EXTEND_10
            ms >= 2_000 -> Action.EXTEND_20
            else -> Action.EXTEND_30
        }

        fun opening(coverMs: Double, speed: Double?): Action {
            // A long opening can already provide a useful reserve. A short one
            // must not spend its last second of cover on edge cuts.
            val bySpeed = when {
                speed == null -> Action.PRESERVE
                speed >= 1.5 -> Action.TRIM
                speed >= 1.25 -> Action.EXTEND_10
                speed >= 1.1 -> Action.EXTEND_20
                else -> Action.EXTEND_30
            }
            val preferred = minOf(bySpeed, level(coverMs))
            return if (coverMs < 1_000) maxOf(Action.PRESERVE, preferred) else preferred
        }
    }
}
