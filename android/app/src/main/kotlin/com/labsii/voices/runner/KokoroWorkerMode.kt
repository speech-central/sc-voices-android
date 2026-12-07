/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

enum class KokoroWorkerMode(val id: String) {
    EXECUTABLE("executable"), ANDROID_SERVICE("android_service");
    companion object {
        fun fromId(id: String?): KokoroWorkerMode = entries.firstOrNull { it.id == id } ?: EXECUTABLE
    }
}
