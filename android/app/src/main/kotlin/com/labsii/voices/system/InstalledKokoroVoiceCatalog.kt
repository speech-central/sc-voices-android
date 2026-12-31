/*
 * Android system voice integration based on the VoxSherpa TTS architecture.
 * VoxSherpa TTS copyright (C) 2025 CodeBySonu95.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.labsii.voices.system

import android.content.Context
import android.os.SystemClock
import com.labsii.voices.runner.VerifiedFile
import com.labsii.voices.runner.KokoroModelManager
import com.labsii.voices.runner.KokoroVoiceSpec
import com.labsii.voices.runner.KokoroVoices
import java.util.Locale

internal data class InstalledKokoroVoice(
    val spec: KokoroVoiceSpec,
    val originalPauses: Boolean = false,
) {
    val id: String get() = if (originalPauses) "af_heart_original" else spec.id
    val displayName: String get() = if (originalPauses) "Kokoro Heart (Original)" else "Kokoro ${spec.displayName}"
    val locale: Locale get() = spec.locale
    val voiceName: String get() = id
    val voicePackPath: String get() = spec.localPath
    val phonemizerVoice: String get() = spec.phonemizerVoice
}

/** Synchronous catalog used by Android's Binder voice-discovery callbacks. */
internal class InstalledKokoroVoiceCatalog(private val context: Context) {
    init { KokoroModelManager.refreshForDiscovery(context) }

    private var revision = -1L
    private var scannedAt = 0L
    private var snapshot = emptyList<InstalledKokoroVoice>()

    // Binder queries arrive in bursts. Install/repair invalidates immediately.
    // Periodically recheck files even if the installer has not run.
    @Synchronized fun installed(): List<InstalledKokoroVoice> {
        val current = VerifiedFile.revision
        val now = SystemClock.elapsedRealtime()
        if (current != revision || now - scannedAt >= 5_000L) {
            snapshot = scan()
            revision = current
            scannedAt = now
        }
        return snapshot
    }

    private fun scan(): List<InstalledKokoroVoice> =
        if (KokoroModelManager.isRuntimeReady(context)) {
            val ready = KokoroVoices.all.map { it.locale.language }.distinct().filter { KokoroModelManager.hasPronunciation(context,it) }
            KokoroVoices.all
                .filter { it.locale.language in ready }
                .filter { KokoroModelManager.isVoiceInstalled(context, it) }
                .flatMap { spec ->
                    val base = InstalledKokoroVoice(spec)
                    if (spec.id == "af_heart") listOf(base, base.copy(originalPauses = true))
                    else listOf(base)
                }
        } else {
            emptyList()
        }

    fun preferred(): InstalledKokoroVoice? = installed().firstOrNull()

    fun findByVoiceName(voiceName: String?): InstalledKokoroVoice? =
        installed().firstOrNull { it.voiceName == voiceName }

    fun findForLanguage(language: String?, country: String? = null): InstalledKokoroVoice? {
        val voices = installed()
        val voice = voices.firstOrNull() ?: return null
        if (language.isNullOrBlank()) return voice
        val normalized = language.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        val matches = voices.filter { it.locale.language == normalized || it.locale.safeIso3Language() == normalized ||
            (normalized == "fre" && it.locale.language == "fr") }
        val region = country?.takeIf { it.isNotBlank() } ?: Locale.forLanguageTag(language.replace('_','-')).country
        return matches.firstOrNull { it.locale.country.equals(region,true) || it.locale.isO3Country.equals(region,true) }
            ?: matches.firstOrNull()

    }
}

internal fun Locale.safeIso3Language(): String = try {
    isO3Language
} catch (_: Throwable) {
    ""
}
