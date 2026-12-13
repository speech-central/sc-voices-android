package com.labsii.voices.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.labsii.voices.runner.GeneratorProfile
import org.junit.Assert.*
import org.junit.Test

class CompatibilityPreferencesTest {
    private val store = CompatibilityPreferences
    private val c = GeneratorProfile.COMPATIBLE
    private val a = GeneratorProfile.STANDARD
    @Test fun preservesIndependentAutomaticChoiceAndInvalidatesStaleHardwareTest() {
        val p = mutablePreferencesOf()
        val scope = "version/firmware/host"
        store.setAutomatic(p, scope, a)
        store.setForce(p, true)
        assertEquals(c, store.setting(p, scope).effective)
        assertEquals(a, store.setting(p, scope).automatic)
        store.setForce(p, false)
        assertEquals(a, store.setting(p, scope).effective)
        store.setAutomatic(p, scope, c)
        assertTrue(store.setting(p, scope).autoVerified)
        assertEquals(c, store.setting(p, scope).effective)
        val changed = store.setting(p, "version/newFirmware/host")
        assertFalse(changed.autoVerified)
        assertEquals(a, changed.effective)
        store.setForce(p, true)
        assertEquals(c, store.setting(p, "newVersion/newFirmware/otherHost").effective)
    }
    @Test fun migratesOnlyExplicitBetaCAndNeverReplacesNewUserDecision() {
        val legacy = stringPreferencesKey("generator_62_fingerprint")
        for (old in listOf("precise", "hybrid", "standard", "auto")) {
            val migrated = store.migrateBeta(mutablePreferencesOf(legacy to old), legacy)
            assertEquals(old == "precise", store.setting(migrated, "scope").force)
            assertFalse(migrated.contains(legacy))
        }
        val p = mutablePreferencesOf(legacy to "precise")
        store.setForce(p, false)
        assertFalse(store.setting(store.migrateBeta(p, legacy), "scope").force)
    }
}
