// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import com.labsii.voices.runner.EnergyPreference
import com.labsii.voices.runner.SpeechSample
import kotlin.math.roundToInt

/** Owned by the serialized synthesis thread. Speed is playback time / generation time. */
internal class PausePolicy(private val store: BufferPolicy.Store, private val idleMs: Long) {
    enum class Mode { FULL, COMMA_ONLY }

    private var lastEndMs: Long? = null
    private var sessionScope: String? = null
    private var mode = Mode.FULL

    fun begin(scope: String, rate: Float, setup: SpeechSample?, nowMs: Long): Request {
        // Remember performance at comparable reading rates. Narrator and pitch changes
        // within a book must not reset either the session or its measurements.
        val key = "$scope:${(rate * 10).roundToInt()}"
        val end = lastEndMs
        if (scope != sessionScope || end == null || nowMs - end >= idleMs) {
            val speeds = store.read(key).takeLast(WINDOW).sorted()
            val speed = if (speeds.size >= MIN_SAMPLES) {
                (speeds[(speeds.size - 1) / 2] + speeds[speeds.size / 2]) / 2
            } else setup?.speed
            mode = if (speed != null && speed < SpeechSample.FAST_SPEED) Mode.COMMA_ONLY else Mode.FULL
            sessionScope = scope
        }
        return Request(key, mode)
    }

    inner class Request(private val key: String, val mode: Mode) {
        private val pending = ArrayDeque<Double>()

        // PCM duration is after tempo adjustment and before any silence trimming.
        // Include only full-power work, regardless of the client's buffer deadline.
        fun observe(applied: EnergyPreference, audioMs: Double, generationMs: Long, timeoutMs: Long) {
            if (applied != EnergyPreference.HIGH || generationMs !in 1 until timeoutMs ||
                !audioMs.isFinite() || audioMs < 1_200) return
            if (pending.size == WINDOW) pending.removeFirst()
            pending.addLast(audioMs / generationMs)
        }

        fun finish(nowMs: Long, accepted: Boolean) {
            lastEndMs = nowMs
            if (!accepted || pending.isEmpty()) return
            store.write(key, (store.read(key) + pending).takeLast(WINDOW))
        }
    }

    private companion object {
        const val MIN_SAMPLES = 3
        const val WINDOW = 5
    }
}
