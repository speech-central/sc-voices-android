/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

/** Only explicit compatibility tests may select a fallback, never ordinary reading. */
internal object KokoroRuntimeSelection {
    data class Attempt(val mode: KokoroWorkerMode, val passed: Boolean, val retrySafe: Boolean,
                       val renderer: String?, val report: String, val sample: SpeechSample? = null,
                       val generator: GeneratorSelection.Result? = null)
    suspend fun test(automatic: Boolean, selected: KokoroWorkerMode,
                     run: suspend (KokoroWorkerMode) -> Attempt): List<Attempt> {
        val first = run(if (automatic) KokoroWorkerMode.EXECUTABLE else selected)
        if (!automatic || first.passed || !first.retrySafe) return listOf(first)
        return listOf(first, run(KokoroWorkerMode.ANDROID_SERVICE))
    }
}
