/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

internal object KokoroRate {
    fun requested(rate: Float): Float = if (rate.isFinite() && rate > 0f) rate.coerceIn(0.5f, 6f) else 1f
    fun model(rate: Float): Float = requested(rate).coerceAtMost(2f)
}
