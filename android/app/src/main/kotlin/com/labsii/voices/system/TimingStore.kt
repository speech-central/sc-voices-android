// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.system

import android.content.Context

internal class TimingStore(context: Context, name: String = "reading-cost-v1") : BufferPolicy.Store {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun read(key: String): List<Double> = runCatching {
        val fields = prefs.getString(key, null)?.split(',') ?: return emptyList()
        val age = System.currentTimeMillis() - fields.first().toLong()
        require(age in 0L..2_592_000_000L && fields.size in 2..13)
        fields.drop(1).map { it.toDouble() }.also { values ->
            require(values.all { it.isFinite() && it > 0 })
        }
    }.getOrDefault(emptyList())

    override fun write(key: String, values: List<Double>) {
        val edit = prefs.edit()
        if (values.isEmpty()) edit.remove(key)
        else {
            if (!prefs.contains(key) && prefs.all.size >= 32) {
                prefs.all.minByOrNull {
                    it.value.toString().substringBefore(',').toLongOrNull() ?: 0L
                }?.let { edit.remove(it.key) }
            }
            edit.putString(key, "${System.currentTimeMillis()},${values.joinToString(",")}")
        }
        edit.apply()
    }
}
