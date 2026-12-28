/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

internal data class SpeechSample(val audioMs: Long, val elapsedMs: Long) {
    val speed get() = audioMs.toDouble() / elapsedMs

    fun readingEstimateRes(): Int {
        return when {
            speed >= FAST_SPEED -> com.labsii.voices.R.string.estimate_fast
            speed >= 1.0 -> com.labsii.voices.R.string.estimate_near
            speed >= 0.8 -> com.labsii.voices.R.string.estimate_slow
            else -> com.labsii.voices.R.string.estimate_export
        }
    }

    companion object {
        const val FAST_SPEED = 1.25

        fun valid(audioMs: Long?, elapsedMs: Long?): SpeechSample? =
            if (audioMs != null && audioMs > 0 && elapsedMs != null && elapsedMs > 0)
                SpeechSample(audioMs, elapsedMs) else null
    }
}

/** Tests real synthesis through the shared Android service, not a second GPU worker. */
internal object KokoroSelfTest {
    class Interrupted : IOException("Compatibility test interrupted; stop playback before retrying")
    suspend fun run(context: Context, capture: KokoroTestCapture, voiceId: String = "af_heart") = withContext(Dispatchers.IO) {
        val initialized = CompletableDeferred<Int>()
        val finished = CompletableDeferred<Unit>()
        val audible = AtomicBoolean()
        val pcmBytes = AtomicLong()
        val utteranceId = "self-test-${UUID.randomUUID()}"
        val output = File.createTempFile("kokoro-self-test-", ".wav", context.cacheDir)
        val tts = TextToSpeech(context.applicationContext, { initialized.complete(it) }, context.packageName)
        try {
            val timeout = 150_000L
            withTimeout(timeout.milliseconds) {
                if (initialized.await() != TextToSpeech.SUCCESS) throw IOException("Could not connect to the engine")
                // Android can fall back to another engine. Require our exact voice.
                val voice = tts.voices?.firstOrNull { it.name == voiceId && it.locale == KokoroVoices.all.first { spec -> spec.id == voiceId }.locale }
                    ?: throw IOException("The installed Kokoro voice is not advertised by Android")
                if (tts.setVoice(voice) != TextToSpeech.SUCCESS) throw IOException("Could not select the Kokoro voice")
                tts.setSpeechRate(1.0f)
                tts.setPitch(1.0f)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onAudioAvailable(id: String?, audio: ByteArray?) {
                        if (id != utteranceId || audio == null) return
                        pcmBytes.addAndGet(audio.size.toLong())
                        var index = 0
                        while (index + 1 < audio.size) {
                            val sample = ((audio[index].toInt() and 255) or (audio[index + 1].toInt() shl 8)).toShort().toInt()
                            if (kotlin.math.abs(sample) > 32) { audible.set(true); break }
                            index += 2
                        }
                    }
                    override fun onDone(id: String?) {
                        if (id == utteranceId) finished.complete(Unit)
                    }
                    @Deprecated("Android legacy callback")
                    override fun onError(id: String?) {
                        if (id == utteranceId) finished.completeExceptionally(IOException("Kokoro synthesis failed on this driver"))
                    }
                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId) finished.completeExceptionally(IOException("Kokoro synthesis failed (Android error $errorCode)"))
                    }
                    override fun onStop(id: String?, interrupted: Boolean) {
                        if (id == utteranceId) finished.completeExceptionally(Interrupted())
                    }
                })
                val text = if (voiceId == "af_heart") HeartFixture.text else context.getString(sampleResFor(voice.locale))
                if (tts.synthesizeToFile(text, Bundle().apply { putString(KokoroTestCapture.PARAM, capture.token) }, output, utteranceId) != TextToSpeech.SUCCESS)
                    throw IOException("Android rejected the compatibility test")
                finished.await()
                if (!capture.entered) throw IOException("The test was not handled by SC Kokoro")
                if (!audible.get() || output.length() <= 44) throw IOException("The driver returned empty or silent audio")
                // Our service emits 24 kHz mono PCM16: 48 bytes per millisecond.
                SpeechSample.valid(pcmBytes.get() / 48L, capture.generationMs)
            }
        } finally {
            tts.stop()
            if (capture.entered) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(5_000L) { capture.finished.await() }
            }
            tts.shutdown()
            output.delete()
        }
    }
}
