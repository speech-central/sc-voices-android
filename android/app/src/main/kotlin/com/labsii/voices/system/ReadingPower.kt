// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
package com.labsii.voices.system

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.PowerManager
import android.view.Display
import android.view.accessibility.AccessibilityManager

/** Snapshot on the synthesis thread, as close as possible to dispatch. */
internal class ReadingPower(private val context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val thermalGate = BufferPolicy.ThermalGate()

    fun snapshot(checkSavings: Boolean): BufferPolicy.State {
        val interactive = runCatching { power.isInteractive }.getOrDefault(true)
        val thermal = runCatching { power.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val thermalFallback = thermalGate.update(thermal >= PowerManager.THERMAL_STATUS_SEVERE,
            thermal >= PowerManager.THERMAL_STATUS_MODERATE)
        // Only a thermal fallback could lower an interactive request. Treat
        // other spoken accessibility services as conservatively as TalkBack.
        val spoken = interactive && thermalFallback && runCatching {
            accessibility.isTouchExplorationEnabled ||
                accessibility.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty()
        }.getOrDefault(true)
        val locked = runCatching { keyguard.isKeyguardLocked }.getOrDefault(false)
        val off = runCatching {
            displays.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_OFF
        }.getOrDefault(false)
        val saving = checkSavings && !interactive && locked && off && runCatching {
            power.isPowerSaveMode || lowBattery()
        }.getOrDefault(false)
        return BufferPolicy.State(interactive, locked, off, thermalFallback, spoken, saving,
            thermal >= PowerManager.THERMAL_STATUS_MODERATE)
    }

    // Query the sticky system snapshot without keeping a receiver or polling.
    private fun lowBattery(): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0 &&
            battery.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)
    }
}
