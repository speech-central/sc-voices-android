/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import android.content.ComponentCallbacks2

/** A hidden activity is normal during listening, even while another client is active. */
@Suppress("DEPRECATION")
internal fun isWorkerMemoryPressure(level: Int): Boolean =
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
