// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.runner

/** Internal OpenCL hint. Android clients only supply a playback deadline. */
internal enum class EnergyPreference(val code: Int) {
    HIGH(0), NORMAL(1), LOW(2)
}
