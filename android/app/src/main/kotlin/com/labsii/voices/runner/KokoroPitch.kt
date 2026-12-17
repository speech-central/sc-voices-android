// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.runner

internal object KokoroPitch {
    fun effective(requested: Float): Float {
        if (!requested.isFinite() || requested <= 0f) return 1f
        return requested.coerceIn(0.60f, 1.50f)
    }
}
