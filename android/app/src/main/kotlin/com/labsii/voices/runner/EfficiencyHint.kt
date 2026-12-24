// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.runner

import android.content.Context
import android.os.PerformanceHintManager

@androidx.annotation.RequiresApi(35)
internal object EfficiencyHint {
    fun open(context: Context, tid: Int, targetNs: Long): PerformanceHintManager.Session? {
        val session = context.getSystemService(PerformanceHintManager::class.java)
            ?.createHintSession(intArrayOf(tid), targetNs) ?: return null
        try {
            session.setPreferPowerEfficiency(true)
            return session
        } catch (e: RuntimeException) {
            session.close()
            throw e
        }
    }
}
