/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import com.labsii.voices.BuildConfig
import java.util.UUID

/** Explicit in-app test only; bounded evidence without recording user text or PCM. */
internal class KokoroTestCapture(val mode: KokoroWorkerMode, val profile: GeneratorProfile = GeneratorProfile.STANDARD) {
    val probe = HeartProbe(profile)
    @Volatile var nonFiniteBeforePcm = false
    @Volatile var generatorFailureBeforePcm = false
        private set
    private var generatorCommand: Long? = null
    @Synchronized fun nativeFailure(command: Long, samples: Int, emitted: Boolean) {
        generatorFailureBeforePcm = command > 0 && command == generatorCommand && samples == 0 && !emitted
    }
    val finished = kotlinx.coroutines.CompletableDeferred<Unit>()
    val token: String = UUID.randomUUID().toString()
    private val lines = ArrayDeque<String>()
    @Volatile var renderer: String? = null
        private set
    @Volatile var generationMs: Long? = null
    @Volatile var entered = false
    @Synchronized fun add(line: String) {
        if (line.startsWith("KOKORO_STAGE command=") && line.endsWith(" generator_begin")) {
            generatorCommand = line.substringAfter("command=").substringBefore(' ').toLongOrNull()
        }
        probe.accept(line)
        if (line.startsWith("KOKORO_DEVICE ")) renderer = line.removePrefix("KOKORO_DEVICE ").take(500)
        if (!BuildConfig.DEBUG) return
        if (lines.size == 100) lines.removeFirst()
        lines.addLast(line.take(2000))
    }
    @Synchronized fun report(): String = lines.joinToString("\n")
    companion object {
        val PARAM = BuildConfig.APPLICATION_ID + ".test_token"
        @Volatile private var current: KokoroTestCapture? = null
        @Synchronized fun begin(mode: KokoroWorkerMode, profile: GeneratorProfile = GeneratorProfile.STANDARD): KokoroTestCapture {
            check(current == null) { "A device test is already running" }
            return KokoroTestCapture(mode, profile).also { current = it }
        }
        fun inProgress(): Boolean = current != null
        fun find(token: String?): KokoroTestCapture? = current?.takeIf { token != null && it.token == token }
        @Synchronized fun end(capture: KokoroTestCapture) { if (current === capture) current = null }
    }
}
