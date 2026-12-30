// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.system

import android.os.Bundle
import android.os.ResultReceiver
import com.labsii.voices.runner.EnergyPreference

/**
 * Called only from the preview build. R8 strips this and its private key from
 * the release. Respond only to the requesting utterance; never include text.
 */
internal object PreviewReport {
    @Suppress("DEPRECATION")
    fun send(
        params: Bundle, packageName: String, index: Int, count: Int,
        state: BufferPolicy.State, decision: BufferPolicy.Decision, applied: EnergyPreference,
        remaining: Long, generated: Long, audioMs: Long, firstPcmMs: Long, retried: Boolean,
        reading: PausePolicy.Request?,
    ) {
        runCatching {
            val reply = params.getParcelable<ResultReceiver>("$packageName:preview-report") ?: return
            val row = "$index/$count ${decision.mode.name}>${applied.name} ${decision.reason}" +
                " left=$remaining need=${decision.predictedMs}+${decision.reserveMs}" +
                " gen=$generated audio=$audioMs pcmAt=$firstPcmMs" +
                " off=${state.displayOff} lock=${state.locked} interactive=${state.interactive}" +
                " saving=${state.saving} thermalFallback=${state.severe} retry=$retried" +
                " referenceSpeed=${reading?.referenceSpeed} scale=${reading?.scale} trim=${reading?.trim}"
            reply.send(applied.code, Bundle().apply {
                putString("row", row)
                putInt("requested", decision.mode.code)
                putBoolean("eligible", state.eligible)
                putLong("left", remaining)
                putLong("needed", decision.predictedMs + decision.reserveMs)
            })
        }
    }
}
