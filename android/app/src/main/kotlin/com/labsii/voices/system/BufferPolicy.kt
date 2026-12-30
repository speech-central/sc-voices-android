// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference
import com.labsii.voices.runner.EnergyPreference.*
import kotlin.math.ceil

/**
 * One instance per serialized service. Only bounded numeric timing windows are saved. RTF here means generation time / model audio time.
 */
internal class BufferPolicy(private val store: Store? = null) {
    interface Store {
        fun read(key: String): List<Double>
        fun write(key: String, values: List<Double>)
    }
    /** Avoid repeated switching at the SEVERE / MODERATE boundary. */
    class ThermalGate {
        private var latched = false
        fun update(severe: Boolean, atLeastModerate: Boolean): Boolean {
            latched = severe || (latched && atLeastModerate)
            return latched
        }
    }

    data class State(
        val interactive: Boolean,
        val locked: Boolean,
        val displayOff: Boolean,
        val severe: Boolean = false,
        val spokenFeedback: Boolean = false,
        val saving: Boolean = false,
        val warm: Boolean = false,
    ) {
        val eligible get() = !interactive && locked && displayOff
    }

    data class Decision(
        val mode: EnergyPreference,
        val reason: String,
        val predictedMs: Long = 0,
        val reserveMs: Long = 0,
        val chunkMs: Long = 0,
    )

    // Count expanded digits conservatively. A sentence is the smallest safe
    // scheduling unit. The deadline applies to the entire remaining file.
    class Work(chunks: List<String>, modelRate: Float) {
        private val units = IntArray(chunks.size) { i ->
            val s = chunks[i]
            s.length + 5 * s.count { it.isDigit() }
        }
        private val tail = LongArray(chunks.size + 1)
        private val large = BooleanArray(chunks.size) { i ->
            val s = chunks[i]
            units[i] > 320 || (s.length > 100 && s.toByteArray().size > 400)
        }
        val rate = modelRate.toDouble().takeIf { it in 0.5..2.0 } ?: 1.0
        init {
            for (i in chunks.indices.reversed()) tail[i] = tail[i + 1] + units[i].coerceAtLeast(16)
        }
        fun units(i: Int) = units[i]
        fun large(i: Int) = large[i]
        fun remaining(i: Int) = units.size - i
        fun totalUnits(i: Int) = tail[i]
    }

    private class Window {
        private val samples = ArrayDeque<Double>()
        fun snapshot() = samples.toList()
        val size get() = samples.size
        fun add(value: Double) {
            if (size >= 12) samples.removeFirst()
            samples.addLast(value)
        }
        // Retain recent slowdowns immediately, age out occasional stalls.
        fun upper(floor: Double): Double {
            if (samples.isEmpty()) return floor
            val p = samples.sorted()[ceil((size - 1) * .8).toInt()]
            return maxOf(floor, p, samples.last())
        }
    }

    private class History {
        val high = Window()
        var low = Window()
        val msPerUnit = Window()
        var recovery = 0
    }
    private var profile = ""
    private var history = History()

    private var lowKey: String? = null
    private var durationKey: String? = null

    // Normalize cost using the real
    // rate in Work/record. Anchors identify compatible history, never DSP settings.
    private var anchorScope: String? = null
    private var rateAnchor = 0f
    private var pitchAnchor = 0f

    fun selectDynamic(scope: String, voice: String, backend: String?, rate: Float, pitch: Float) {
        val changed = anchorScope != scope
        // Compare with a fixed reference, never with the previous request. This
        // prevents many small steps from silently spanning a large speed change.
        if (changed || kotlin.math.abs(rate - rateAnchor) > rateAnchor * .15f + .00001f)
            rateAnchor = rate
        if (changed || kotlin.math.abs(pitch - pitchAnchor) > .15f + .00001f)
            pitchAnchor = if (pitch in .85f..1.15f) 1f else pitch
        anchorScope = scope
        val group = "timed-v3:$scope:$rateAnchor:$pitchAnchor"
        select("$group:$voice", backend?.let { "$it:$group" })
    }

    // Seed timed requests from successful untimed work. Never retain text or PCM.
    data class Baseline(val rate: Float, val pitch: Float, val cost: Double, val duration: Double)
    class Warmup {
        private var group = ""
        private val samples = ArrayDeque<Baseline>()
        fun remember(key: String, sample: Baseline) {
            if (key != group) samples.clear()
            group = key
            if (samples.size == 12) samples.removeFirst()
            samples.addLast(sample)
        }
        fun transfer(key: String, target: BufferPolicy) {
            if (key == group) for (s in samples) {
                if (kotlin.math.abs(s.rate - target.rateAnchor) > target.rateAnchor * .15f + .00001f ||
                    kotlin.math.abs(s.pitch - target.pitchAnchor) > .15f + .00001f) continue
                target.history.high.add(s.cost)
                target.history.msPerUnit.add(s.duration)
                if (target.history.recovery > 0) target.history.recovery--
            }
            samples.clear()
        }
    }

    var lastHigh: Pair<Double, Double>? = null
        private set

    fun select(key: String, backend: String? = null) {
        val next = backend?.let { "low:$it" }
        if (key == profile && next == lowKey) return
        profile = key
        lowKey = next
        durationKey = backend?.let { "duration:$it:$key" }
        history = History()
        // GPU cost is normalized to model audio. Text expansion is voice-specific.
        lowKey?.let { k -> store?.read(k)?.forEach(history.low::add) }
        durationKey?.let { k -> store?.read(k)?.forEach(history.msPerUnit::add) }
    }

    @JvmOverloads
    fun decide(
        state: State, until: Long, now: Long, work: Work, i: Int,
        forcedHigh: Boolean = false, lowReserveMs: Long = 0L,
    ): Decision {
        if (forcedHigh) return Decision(HIGH, "setup-or-retry")
        if (state.interactive && state.spokenFeedback) return Decision(HIGH, "accessibility")
        val fallback = if (state.severe) NORMAL else HIGH
        fun skip(why: String) = Decision(fallback, why)
        if (state.interactive) return skip("interactive")
        if (!state.displayOff) return skip("display")
        if (!state.locked) return skip("unlocked")
        if (until <= 0) return skip("no-deadline")
        if (until <= now) return skip("expired")
        val available = until - now
        if (available > 86_400_000L) return skip("invalid-clock")
        if (work.large(i)) return skip("large")
        val h = history
        if (h.recovery > 0) return skip("recovering")
        val warmStart = h.low.size >= 3 && h.msPerUnit.size >= 3
        if (!warmStart && h.high.size < 2) return skip("calibrating")

        val high = h.high.upper(.04)
        val observed = maxOf(high, h.low.upper(0.0))
        val priorWeight = (2 - h.low.size).coerceAtLeast(0) / 2.0
        val low = observed + (4.0 * high - observed).coerceAtLeast(0.0) * priorWeight
        val perUnit = h.msPerUnit.upper(72.0) / work.rate * low
        val predicted = ceil(perUnit * work.totalUnits(i) + 200.0 * work.remaining(i)).toLong()
        val chunk = ceil(perUnit * work.units(i) + 200.0).toLong()

        // A wake during inference competes with the GPU. Keep the fixed floor
        // and the wake allowance even when the user prefers energy savings.
        val wake = (predicted * .12).coerceAtMost(2_500.0)
        val variability = when {
            state.severe -> .65
            state.warm -> .45
            h.low.size < 3 -> .35
            else -> .22
        }
        val factor = if (state.saving && h.low.size >= 3) .85 else 1.0
        val reserve = ceil(1_000 + wake + predicted * variability * factor).toLong()
        // No mid-graph preemption. Bound the time at risk if a screen reader
        // or another caller needs the GPU while a LOW chunk is executing.
        val reason = when {
            chunk > 30_000 -> "long-chunk"
            predicted + reserve > available -> "buffer"
            predicted + lowReserveMs > available -> "cadence"
            else -> "fits"
        }
        return Decision(if (reason == "fits") LOW else fallback, reason, predicted, maxOf(reserve, lowReserveMs), chunk)
    }

    /** Call only on a completed chunk. Include final delivery when judging a miss. */
    fun record(
        work: Work, i: Int, mode: EnergyPreference, generationMs: Long,
        modelAudioMs: Double, timeoutMs: Long, clean: Boolean, missed: Boolean,
    ) {
        lastHigh = null
        val h = history
        if (mode == LOW && (missed || !clean)) backOff()
        if (missed) return
        if (!clean || mode == NORMAL || work.units(i) < 24 || generationMs !in 1 until timeoutMs ||
            !modelAudioMs.isFinite() || modelAudioMs < 1_200) return
        val ratio = generationMs / modelAudioMs
        if (mode == HIGH) {
            h.high.add(ratio)
            lastHigh = ratio to (modelAudioMs * work.rate / work.units(i))
            if (h.recovery > 0) h.recovery--
        } else {
            h.low.add(ratio)
            lowKey?.let { store?.write(it, h.low.snapshot()) }
        }
        h.msPerUnit.add(modelAudioMs * work.rate / work.units(i))
        durationKey?.let { store?.write(it, h.msPerUnit.snapshot()) }
    }

    fun backOff() {
        history.recovery = 3
        history.low = Window()
        lowKey?.let { store?.write(it, emptyList()) }
    }

    companion object {
        fun key(enginePackage: String) = "$enginePackage:buffer-until-ms"
    }
}
