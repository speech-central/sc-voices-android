/*
 * Adreno System TTS integration.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.labsii.voices.settings

import com.labsii.voices.runner.SpeechSample
import android.os.Build
import com.labsii.voices.BuildConfig
import com.labsii.voices.runner.GeneratorProfile
import com.labsii.voices.runner.GeneratorSelection
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.longPreferencesKey
import android.content.Context
import com.labsii.voices.runner.KokoroWorkerMode
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private const val DATASTORE_NAME = "settings"
private const val LEGACY_ONBOARDING = "onboarding"

internal data class GeneratorSetting(val force: Boolean = false,
    val automatic: GeneratorProfile = GeneratorProfile.STANDARD, val autoVerified: Boolean = false) {
    val effective get() = if (force) GeneratorProfile.COMPATIBLE else automatic
}

internal object CompatibilityPreferences {
    private val force = booleanPreferencesKey("force_compatible_generator")
    private val selected = stringPreferencesKey("auto_generator_profile")
    private val tested = stringPreferencesKey("auto_generator_scope")

    fun setting(p: Preferences, scope: String): GeneratorSetting {
        val known = p[tested] == scope
        return GeneratorSetting(p[force] == true, if (known && p[selected] == GeneratorProfile.COMPATIBLE.id)
            GeneratorProfile.COMPATIBLE else GeneratorProfile.STANDARD, known)
    }

    fun setForce(p: androidx.datastore.preferences.core.MutablePreferences, value: Boolean) { p[force] = value }
    fun setAutomatic(p: androidx.datastore.preferences.core.MutablePreferences, scope: String, profile: GeneratorProfile?) {
        if (profile == null) {
            p.remove(tested)
            p.remove(selected)
        } else {
            p[tested] = scope
            p[selected] = profile.id
        }
    }

    fun migrateBeta(p: Preferences, legacy: Preferences.Key<String>): Preferences =
        p.toMutablePreferences().apply {
            if (remove(legacy) == "precise" && this[force] == null) this[force] = true
        }.toPreferences()
}

private val betaGeneratorMigration = object : DataMigration<Preferences> {
    private val legacy get() = stringPreferencesKey("generator_62_${Build.FINGERPRINT}")
    override suspend fun shouldMigrate(currentData: Preferences) = currentData.contains(legacy)
    override suspend fun migrate(currentData: Preferences) = CompatibilityPreferences.migrateBeta(currentData, legacy)
    override suspend fun cleanUp() = Unit
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = DATASTORE_NAME,
    produceMigrations = { context ->
        listOf(
            SharedPreferencesMigration(
                context = context,
                sharedPreferencesName = LEGACY_ONBOARDING,
                keysToMigrate = setOf("complete", "tested_renderer", "tested_generation"),
            ),
            betaGeneratorMigration,
        )
    },
)

internal data class SettingsSnapshot(
    val generator: GeneratorSetting = GeneratorSetting(),
    val workerMode: KokoroWorkerMode = KokoroWorkerMode.EXECUTABLE,
    val onboardingComplete: Boolean = false,
    val testedRenderer: String? = null,
    val testedGeneration: String? = null,
    val sample: SpeechSample? = null,
    val defaultVoiceId: String = AppSettings.DEFAULT_VOICE_ID,
)

internal class AppSettings(context: Context) {
    private val dataStore = context.applicationContext.settingsDataStore

    val snapshots: Flow<SettingsSnapshot> = dataStore.data
        .catch { failure ->
            if (failure is IOException) emit(emptyPreferences()) else throw failure
        }
        .map(::toSnapshot)

    suspend fun snapshot(): SettingsSnapshot = snapshots.first()

    private fun scope(mode: KokoroWorkerMode) = "heart1:${BuildConfig.VERSION_CODE}:${Build.FINGERPRINT}:${mode.id}"

    suspend fun forceCompatibility(value: Boolean) {
        dataStore.edit { CompatibilityPreferences.setForce(it, value) }
    }

    suspend fun rememberRecovery(mode: KokoroWorkerMode) {
        dataStore.edit { p ->
            if (KokoroWorkerMode.fromId(p[Keys.WORKER_MODE]) == mode) {
                CompatibilityPreferences.setAutomatic(p, scope(mode), GeneratorProfile.COMPATIBLE)
            }
        }
    }

    suspend fun completeOnboarding() {
        dataStore.edit { it[Keys.ONBOARDING_COMPLETE] = true }
    }

    suspend fun saveDeviceTest(generation: String, renderer: String?, mode: KokoroWorkerMode,
                               generators: GeneratorSelection.Result) {
        dataStore.edit { p ->
            p[Keys.WORKER_MODE] = mode.id
            p[Keys.TESTED_GENERATION] = generation
            CompatibilityPreferences.setAutomatic(p, scope(mode), generators.automatic)
            fun sample(profile: GeneratorProfile, audioKey: Preferences.Key<Long>, elapsedKey: Preferences.Key<Long>) {
                val sample = generators.trials.firstOrNull { it.profile == profile && it.passed }?.sample
                if (sample != null) {
                    p[audioKey] = sample.audioMs
                    p[elapsedKey] = sample.elapsedMs
                } else {
                    p.remove(audioKey)
                    p.remove(elapsedKey)
                }
            }
            sample(GeneratorProfile.STANDARD, Keys.AUDIO_MS, Keys.ELAPSED_MS)
            sample(GeneratorProfile.COMPATIBLE, Keys.COMPAT_AUDIO_MS, Keys.COMPAT_ELAPSED_MS)
            if (renderer == null) p.remove(Keys.TESTED_RENDERER) else p[Keys.TESTED_RENDERER] = renderer
        }
    }

    suspend fun initializeDefaultVoice(id: String) {
        dataStore.edit { if (it[Keys.DEFAULT_VOICE_ID] == null) it[Keys.DEFAULT_VOICE_ID] = id }
    }

    suspend fun setDefaultVoice(voiceId: String) {
        dataStore.edit { it[Keys.DEFAULT_VOICE_ID] = voiceId }
    }

    private fun toSnapshot(preferences: Preferences): SettingsSnapshot {
        val mode = KokoroWorkerMode.fromId(preferences[Keys.WORKER_MODE])
        val generator = CompatibilityPreferences.setting(preferences, scope(mode))
        return SettingsSnapshot(
            workerMode = mode,
            generator = generator,
            onboardingComplete = preferences[Keys.ONBOARDING_COMPLETE] ?: false,
            sample = if (generator.effective == GeneratorProfile.COMPATIBLE)
                SpeechSample.valid(preferences[Keys.COMPAT_AUDIO_MS], preferences[Keys.COMPAT_ELAPSED_MS])
            else SpeechSample.valid(preferences[Keys.AUDIO_MS], preferences[Keys.ELAPSED_MS]),
            testedRenderer = preferences[Keys.TESTED_RENDERER],
            testedGeneration = preferences[Keys.TESTED_GENERATION],
            defaultVoiceId = preferences[Keys.DEFAULT_VOICE_ID] ?: DEFAULT_VOICE_ID,
        )
    }

    private object Keys {
        val COMPAT_AUDIO_MS = longPreferencesKey("test_compat_audio_ms")
        val COMPAT_ELAPSED_MS = longPreferencesKey("test_compat_elapsed_ms")
        val AUDIO_MS = longPreferencesKey("test_audio_ms")
        val ELAPSED_MS = longPreferencesKey("test_generation_ms")
        val WORKER_MODE = stringPreferencesKey("worker_mode")
        val ONBOARDING_COMPLETE = booleanPreferencesKey("complete")
        val TESTED_RENDERER = stringPreferencesKey("tested_renderer")
        val TESTED_GENERATION = stringPreferencesKey("tested_generation")
        val DEFAULT_VOICE_ID = stringPreferencesKey("default_voice_id")
    }

    companion object {
        const val DEFAULT_VOICE_ID = "af_heart"
    }
}
