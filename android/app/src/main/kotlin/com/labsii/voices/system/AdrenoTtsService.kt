/*
 * Android system-engine integration based on the VoxSherpa TTS architecture.
 * VoxSherpa TTS copyright (C) 2025 CodeBySonu95.
 * SPDX-License-Identifier: GPL-3.0-or-later
 * See NOTICE for complete attribution and modification information.
 */
package com.labsii.voices.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFormat
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.labsii.voices.BuildConfig
import com.labsii.voices.runner.EnergyPreference
import com.labsii.voices.runner.KokoroModelManager
import com.labsii.voices.runner.KokoroRate
import com.labsii.voices.runner.KokoroPitch
import com.labsii.voices.runner.KokoroSession
import com.labsii.voices.runner.isWorkerMemoryPressure
import com.labsii.voices.settings.AppSettings
import com.labsii.voices.settings.SettingsSnapshot
import com.labsii.voices.runner.GeneratorProfile
import com.labsii.voices.runner.HeartFixture
import com.labsii.voices.runner.KokoroTestCapture
import com.labsii.voices.runner.KokoroVoices
import com.labsii.voices.runner.KokoroVoiceSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock

/** Android system TTS facade for the Adreno Kokoro-82M runtime. */
class AdrenoTtsService : TextToSpeechService() {
    private lateinit var catalog: InstalledKokoroVoiceCatalog
    @Volatile private var readingSettings = SettingsSnapshot()
    private lateinit var session: KokoroSession
    private lateinit var settings: AppSettings
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var defaultVoiceId = AppSettings.DEFAULT_VOICE_ID
    // LOW can be several times slower. Do not train the default deadline on
    // those requests or reuse a tight HIGH deadline for the first LOW chunk.
    private val watchdogs = EnergyPreference.entries.associateWith { SynthesisWatchdog() }
    private val bufferKey by lazy { BufferPolicy.key(packageName) }
    private val warmup = BufferPolicy.Warmup()
    private val timedPolicy by lazy { BufferPolicy(TimingStore(applicationContext)) }
    private val untimedPolicy by lazy { BufferPolicy(TimingStore(applicationContext)) }
    private val pausePolicy by lazy {
        PausePolicy(TimingStore(applicationContext, "reading-pauses-v1"))
    }
    private val readingPower by lazy { ReadingPower(applicationContext) }
    private lateinit var powerManager: PowerManager
    private var powerReceiverRegistered = false
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            logPowerState(intent.action ?: "unknown", activeRequest?.id)
        }
    }
    /**
     * Android can create a replacement TTS client while the previous request is
     * still being cancelled.  A single mutable `cancelled` Boolean makes those
     * two requests race: the replacement clears it and revives the old callback.
     * A request now owns its cancellation state. Only Android's onStop() may
     * cancel the currently active request; a new TTS client merely queues
     * behind it and cannot invalidate it.
     */
    private val synthesisLock = ReentrantLock()
    @Volatile private var activeRequest: KokoroSession.Request? = null

    override fun onCreate() {
        val app = applicationContext
        // The compatibility probe owns its worker and must run unmodified.
        val eager = !KokoroTestCapture.inProgress()
        if (eager) serviceScope.launch {
            try {
                KokoroModelManager.beginReadAhead(app)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // File advice is optional. Normal startup checks the installation.
            }
        }
        settings = AppSettings(app)
        session = KokoroSession(app, diagnosticsEnabled = BuildConfig.DEBUG)
        val initial = serviceScope.async {
            runCatching { settings.snapshot() }.getOrDefault(SettingsSnapshot())
        }
        if (eager) serviceScope.launch {
            try {
                KokoroModelManager.refreshForDiscovery(app)
                if (!KokoroModelManager.isRuntimeReady(app)) return@launch
                val saved = initial.await()
                // Pick a verified initial pack independently of Binder discovery.
                // The first real command can already request a different voice.
                fun usable(v: KokoroVoiceSpec) =
                    KokoroModelManager.isVoiceInstalled(app, v) &&
                        KokoroModelManager.hasPronunciation(app, v.locale.language)
                val preloadId = if (saved.defaultVoiceId == "af_heart_original") "af_heart" else saved.defaultVoiceId
                val hint = KokoroVoices.all.firstOrNull { it.id == preloadId && usable(it) }
                    ?: KokoroVoices.all.firstOrNull(::usable) ?: return@launch
                session.preload(saved.workerMode, saved.generator.effective, hint)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (BuildConfig.DEBUG) Log.w(TAG, "Preload unavailable", failure)
            }
        }
        // super.onCreate() calls onLoadLanguage synchronously. Only discovery
        // and the saved voice policy have to be ready here, never the GPU.
        catalog = InstalledKokoroVoiceCatalog(app)
        readingSettings = runBlocking { initial.await() }
        defaultVoiceId = readingSettings.defaultVoiceId
        serviceScope.launch {
            settings.snapshots.collect { defaultVoiceId = it.defaultVoiceId; readingSettings = it }
        }
        powerManager = getSystemService(PowerManager::class.java)
        if (BuildConfig.DEBUG) Log.i(
            TAG,
            "Service created (${BuildConfig.VERSION_NAME}, background reading exemption); installed voices=${catalog.installed().size}, " +
                "runtimeReady=${KokoroModelManager.isRuntimeReady(applicationContext)}",
        )
        super.onCreate()
        if (BuildConfig.DEBUG) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    addAction(PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED)
                }
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    registerReceiver(powerReceiver, filter)
                }
                powerReceiverRegistered = true
            }.onFailure {
                Log.w(TAG, "KOKORO_POWER receiver unavailable: ${it.javaClass.simpleName}")
            }
            logPowerState("service_created", null)
        }
    }

    override fun onGetLanguage(): Array<String> = legacyLanguage(preferredVoice()?.locale)

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        val voice = catalog.findForLanguage(lang, country) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        if (country.isNullOrBlank()) return TextToSpeech.LANG_AVAILABLE
        return if (
            country.equals(voice.locale.country, ignoreCase = true) ||
            country.equals(voice.locale.isO3Country, ignoreCase = true)
        ) TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_AVAILABLE
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(lang, country, variant)

    override fun onGetVoices(): MutableList<Voice> {
        val installed = catalog.installed()
        if (BuildConfig.DEBUG) Log.i(TAG, "Android requested voices; returning ${installed.size}")
        return installed.mapTo(mutableListOf()) { voice ->
            Voice(
                voice.voiceName,
                voice.locale,
                Voice.QUALITY_HIGH,
                Voice.LATENCY_HIGH,
                false,
                emptySet(),
            )
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        val languageFallback = catalog.findForLanguage(lang, country) ?: return null
        val installed = catalog.installed()
        return DefaultVoicePolicy.select(
            requested = null,
            preferred = installed.firstOrNull { it.id == defaultVoiceId && it.locale.language == languageFallback.locale.language }?.id,
            languageFallback = languageFallback.voiceName,
            available = installed.mapTo(hashSetOf()) { it.voiceName },
        )
    }

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (catalog.findByVoiceName(voiceName) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val enteredRealMs = SystemClock.elapsedRealtime()
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "KOKORO_DISPATCH event=entered elapsedRealtimeMs=$enteredRealMs " +
                "uptimeMs=${SystemClock.uptimeMillis()} lockHeld=${synthesisLock.isLocked}")
        }
        synthesisLock.lock()
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "KOKORO_DISPATCH event=acquired waitMs=${SystemClock.elapsedRealtime() - enteredRealMs}")
        }
        val startedAt = if (BuildConfig.DEBUG) System.nanoTime() else 0L
        val startedRealMs = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
        var policy: BufferPolicy? = null
        var pauseRequest: PausePolicy.Request? = null
        var acceptedForTiming = false
        var state: KokoroSession.Request? = null
        var callbackStarted = false
        var callbackFinished = false
        var chunkIndex = 0
        var testSynthesisFailed = false
        var chunkCount = 0
        val debug = if (BuildConfig.DEBUG) KokoroSession.DebugTiming() else null
        var textChars = 0
        var startupAwakeNs = 0L
        var startupElapsedMs = 0L
        var speakAwakeNs = 0L
        var speakElapsedMs = 0L
        var callbackAwakeNs = 0L
        var callbackElapsedMs = 0L
        var callbackSamples = 0L
        try {
            val requestStageMs = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
            if (BuildConfig.DEBUG) Log.i(TAG, "KOKORO_PREP stage=begin_request elapsedRealtimeMs=$requestStageMs")
            val capture = KokoroTestCapture.find(request.params.getString(KokoroTestCapture.PARAM))
            capture?.entered = true
            val saved = readingSettings
            val evidence: ((String) -> Unit)? = if (capture == null) null else capture::add
            val current = session.beginRequest(capture?.mode ?: saved.workerMode, evidence,
                capture?.profile ?: saved.generator.effective, deviceTest = capture != null)
            state = current
            activeRequest = current
            val rawDeadline = if (current.deviceTest) 0L else request.params.getLong(bufferKey, 0L)
            val timing = PausePolicy.Timing(rawDeadline, enteredRealMs,
                request.params.containsKey("$packageName:standalone"))
            val until = timing.powerUntilMs
            var baselineKey = ""
            var pending: MutableList<BufferPolicy.Baseline>? = null
            val voiceStageMs = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "KOKORO_PREP stage=request_created id=${current.id} " +
                    "requestMs=${voiceStageMs - requestStageMs} elapsedRealtimeMs=$voiceStageMs")
            }
            val installed = catalog.installed()
            val languageFallback = catalog.findForLanguage(request.language, request.country)?.voiceName
            val selectedVoice = DefaultVoicePolicy.select(
                requested = request.voiceName,
                preferred = installed.firstOrNull { it.id == defaultVoiceId && (request.language.isNullOrBlank() || it.locale.language == installed.firstOrNull { v -> v.voiceName == languageFallback }?.locale?.language) }?.id,
                languageFallback = languageFallback,
                available = installed.mapTo(hashSetOf()) { it.voiceName },
            )
            val voice = installed.firstOrNull { it.voiceName == selectedVoice }
                ?: throw IllegalStateException("Kokoro is not installed or does not support ${request.language}")
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "KOKORO_PREP stage=voice_resolved id=${current.id} " +
                    "lookupMs=${SystemClock.elapsedRealtime() - voiceStageMs}")
            }
            if (BuildConfig.DEBUG) Log.i(TAG, "Synthesis begin id=${current.id}, voice=${voice.voiceName}")
            logPowerState("request_begin", current.id)
            current.phonemeMarks = request.params.getBoolean("$packageName:phoneme-marks", false)
            val prepared = SystemTtsText.chunks(request.charSequenceText ?: "", voice.locale, current.phonemeMarks)
            val fixture = capture != null && prepared.size == 1 &&
                HeartFixture.matches(voice.id, prepared.single(), request.speechRate, request.pitch)
            current.measureFixture = fixture
            val chunks = prepared
            chunkCount = chunks.size
            if (debug != null) {
                textChars = chunks.sumOf { it.length }
                Log.i(TAG, "KOKORO_PREP stage=text_prepared id=${current.id} " +
                    "chunkChars=${chunks.joinToString(",") { it.length.toString() }}")
            }
            val speechRate = KokoroRate.requested(request.speechRate / 100f)
            val modelRate = KokoroRate.model(speechRate)
            val postTempo = speechRate / modelRate

            val pitch = KokoroPitch.effective(request.pitch / 100f)
            if (BuildConfig.DEBUG) Log.i(TAG, "KOKORO_PITCH id=${current.id} " +
                "requested=${request.pitch / 100f} effective=$pitch")

            if (callback.start(SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                throw IllegalStateException("TTS client rejected the Kokoro audio format")
            }
            callbackStarted = true
            if (chunks.isEmpty()) {
                if (!current.cancelled.get()) {
                    callback.done()
                    callbackFinished = true
                }
                return
            }

            val startupStartedNs = if (debug != null) System.nanoTime() else 0L
            val startupStartedRealMs = if (debug != null) SystemClock.elapsedRealtime() else 0L
            try {
                runBlocking {
                    session.start(current, voice.voicePackPath, voice.phonemizerVoice,
                        KokoroSession.GpuPriority.LOW)
                }
            } finally {
                if (debug != null) {
                    startupElapsedMs += SystemClock.elapsedRealtime() - startupStartedRealMs
                    startupAwakeNs += System.nanoTime() - startupStartedNs
                }
            }
            val testStartMs = capture?.let { SystemClock.elapsedRealtime() }
            val work = BufferPolicy.Work(chunks, modelRate)
            policy = if (until > 0L) timedPolicy else untimedPolicy
            if (!current.deviceTest) {
                val device = session.deviceKey()
                val scope = "${current.mode.id}:${current.profile.id}"
                baselineKey = "$device:$scope:${voice.id}"
                pauseRequest = pausePolicy.begin("${Build.FINGERPRINT}:$device:$scope", speechRate,
                    saved.sample, timing, request.callerUid, originalPauses = voice.originalPauses)
                if (until > 0L) {
                    policy.selectDynamic(scope, voice.id, device?.let { "${Build.FINGERPRINT}:$it" }, speechRate, pitch)
                    warmup.transfer(baselineKey, policy)
                } else {
                    policy.select("$scope:${voice.id}:$speechRate:$pitch")
                }
            }
            val reading = pauseRequest
            for ((i, chunk) in chunks.withIndex()) {
                chunkIndex++
                if (current.cancelled.get()) return
                // Consume setup/queue time before evaluating the original deadline.
                // A wake or unlocking can revoke LOW between sentences.
                val power = readingPower.snapshot(until > 0)
                val now = SystemClock.elapsedRealtime()
                val decision = policy.decide(power, until, now, work, i, current.deviceTest || current.retried,
                    lowReserveMs = reading?.lowReserveMs() ?: 0L)
                current.energy = decision.mode
                val synthesisWatchdog = watchdogs.getValue(decision.mode)
                if (debug != null) Log.i(TAG, "KOKORO_CHUNK event=begin id=${current.id} " +
                    "chunk=$chunkIndex/$chunkCount chars=${chunk.length}")
                // PCM arrives asynchronously; callbacks remain on Android's
                // dedicated synthesis thread, never the reader/control threads.
                val speakStartedNs = if (debug != null) System.nanoTime() else 0L
                val speakStartedRealMs = if (debug != null) SystemClock.elapsedRealtime() else 0L
                var measuredAudioMs = 0.0
                var measuredGenerationMs = 0L
                var firstPcmMs = 0L
                var generationStartedMs = SystemClock.elapsedRealtime()
                // Preserve the setup fixture's original audio path.
                val pause = PassagePause(chunk, speechRate, current.deviceTest && i == chunks.lastIndex)
                val deliver: (KokoroSession.PcmAudio) -> Unit = { result ->
                    val audioArrivedMs = SystemClock.elapsedRealtime()
                    if (BuildConfig.BUILD_TYPE == "preview" && measuredAudioMs == 0.0) {
                        firstPcmMs = audioArrivedMs - enteredRealMs
                    }
                    val blockGenerationMs = audioArrivedMs - generationStartedMs
                    measuredGenerationMs += blockGenerationMs
                    measuredAudioMs += result.samples.size * 1000.0 / result.sampleRate
                    if (result.sampleRate != SAMPLE_RATE) {
                        throw IllegalStateException("Unexpected Kokoro sample rate ${result.sampleRate}")
                    }
                    if (!current.cancelled.get()) {
                        val pcm = reading?.process(pause, result.samples, audioArrivedMs, blockGenerationMs, work, i, decision.mode)
                            ?: pause.process(result.samples) { !voice.originalPauses }
                        if (debug != null && reading != null) {
                            Log.i(TAG, "KOKORO_PAUSE id=${current.id} chunk=$chunkIndex source=${timing.source} " +
                                "trim=${reading.trim} reserveMs=${reading.reserveMs?.toLong()} " +
                                "projectedMs=${reading.projectedMs?.toLong()} scale=${reading.scale} learnedRtf=${reading.learnedRtf} generationMs=$blockGenerationMs " +
                                "referenceSpeed=${reading.referenceSpeed} referenceTotal=${pause.referenceSamples} " +
                                "mode=${decision.mode} input=${result.samples.size} output=${pcm.size}")
                        }
                        if (debug == null) {
                            streamPcm(pcm, callback) { current.cancelled.get() }
                        } else {
                            val callbackStartedNs = System.nanoTime()
                            val callbackStartedRealMs = SystemClock.elapsedRealtime()
                            Log.i(TAG, "KOKORO_CALLBACK event=audio_begin id=${current.id} " +
                                "chunk=$chunkIndex/$chunkCount samples=${result.samples.size}")
                            try {
                                callbackSamples += streamPcm(pcm, callback) { current.cancelled.get() }
                            } finally {
                                callbackAwakeNs += System.nanoTime() - callbackStartedNs
                                callbackElapsedMs += SystemClock.elapsedRealtime() - callbackStartedRealMs
                                Log.i(TAG, "KOKORO_CALLBACK event=audio_end id=${current.id} " +
                                    "chunk=$chunkIndex/$chunkCount")
                            }
                        }
                    }
                    generationStartedMs = SystemClock.elapsedRealtime()
                }
                val estimate = synthesisWatchdog.timeoutMs(chunk.length, modelRate)
                val timeoutMs = when {
                    current.deviceTest -> maxOf(60_000L, estimate)
                    decision.mode == EnergyPreference.LOW ->
                        maxOf(30_000L, estimate, decision.chunkMs * 2 + 3_000L).coerceAtMost(120_000L)
                    current.profile == GeneratorProfile.COMPATIBLE -> maxOf(30_000L, estimate)
                    else -> estimate
                }
                if (debug != null) Log.i(TAG, "KOKORO_WATCHDOG id=${current.id} " +
                    "chars=${chunk.length} rtf=${synthesisWatchdog.estimatedRtf} timeoutMs=$timeoutMs")
                try {
                    runBlocking {
                        session.speakWithRecovery(current, voice.voicePackPath, voice.phonemizerVoice, chunk,
                            speechRate, debug, timeoutMs, pitch, deliver)
                    }
                } finally {
                    if (debug != null) {
                        speakAwakeNs += System.nanoTime() - speakStartedNs
                        speakElapsedMs += SystemClock.elapsedRealtime() - speakStartedRealMs
                    }
                }
                if (!current.cancelled.get() && !current.retried && !current.deviceTest) {
                    // Train on raw model output. Never credit inserted silence as synthesis speed.
                    val modelMs = measuredAudioMs * postTempo
                    val applied = current.appliedEnergy
                    pauseRequest?.observe(applied, measuredAudioMs, measuredGenerationMs, timeoutMs,
                        referenceMs = pause.referenceSamples * 1000.0 / SAMPLE_RATE)
                    val clean = applied != EnergyPreference.LOW || readingPower.snapshot(false).eligible
                    val missed = until > 0 && SystemClock.elapsedRealtime() >= until
                    if (clean) watchdogs.getValue(applied).record(measuredGenerationMs, modelMs, timeoutMs)
                    policy.record(work, i, applied, measuredGenerationMs, modelMs, timeoutMs, clean, missed)
                    if (until == 0L) policy.lastHigh?.let { (cost, duration) ->
                        val list = pending ?: mutableListOf<BufferPolicy.Baseline>().also { pending = it }
                        list.add(BufferPolicy.Baseline(speechRate, pitch, cost, duration))
                    }
                } else if (decision.mode == EnergyPreference.LOW) {
                    policy.backOff()
                }
                if (BuildConfig.BUILD_TYPE == "preview" && !current.deviceTest && !current.cancelled.get()) {
                    PreviewReport.send(request.params, packageName, chunkIndex, chunkCount, power, decision,
                        current.appliedEnergy, if (until > 0) until - now else 0L, measuredGenerationMs,
                        measuredAudioMs.toLong(), firstPcmMs, current.retried, reading)
                }
                if (current.cancelled.get()) {
                    if (BuildConfig.DEBUG) Log.i(TAG, "Cancelled native utterance drained; preserving warm session")
                    return
                }
            }

            if (!current.cancelled.get()) {
                if (capture != null && testStartMs != null && !current.retried) {
                    capture.generationMs = SystemClock.elapsedRealtime() - testStartMs
                }
                if (debug != null) Log.i(TAG, "KOKORO_CALLBACK event=done_begin id=${current.id}")
                val accepted = callback.done() == TextToSpeech.SUCCESS
                callbackFinished = true
                if (accepted && !current.retried && !current.cancelled.get()) {
                    acceptedForTiming = true
                    pending?.forEach { warmup.remember(baselineKey, it) }
                }
                if (accepted && current.recovered && !current.cancelled.get()) {
                    runCatching { runBlocking(Dispatchers.IO) { settings.rememberRecovery(current.mode) } }
                        .onFailure { Log.w(TAG, "Could not remember generator recovery", it) }
                }
                if (debug != null) Log.i(TAG, "KOKORO_CALLBACK event=done_end id=${current.id}")
            }
        } catch (t: Throwable) {
            // A timeout, dead pipe, or rejected chunk can leave the framed
            // native stream out of sync. Normal cancellation does not throw;
            // failures do, and require a clean process on the next request.
            if (state?.energy == EnergyPreference.LOW) policy?.backOff()
            testSynthesisFailed = true
            state?.let { session.failRequest(it) }
            if (state?.cancelled?.get() != true) {
                if (t is KokoroSession.NativeCommandFailure) {
                    KokoroTestCapture.find(request.params.getString(KokoroTestCapture.PARAM))
                        ?.nativeFailure(t.command, t.samples, state?.emittedPcm != false)
                }
                if (t is KokoroSession.NonFiniteGeneratorException && t.samples == 0 && state?.emittedPcm == false) {
                    KokoroTestCapture.find(request.params.getString(KokoroTestCapture.PARAM))?.nonFiniteBeforePcm = true
                }
                Log.e(TAG, "Kokoro system synthesis failed id=${state?.id}, " +
                    "chunk=$chunkIndex/$chunkCount", t)
                callback.error()
                callback.done()
                callbackFinished = true
            }
        } finally {
            if (callbackStarted && !callbackFinished && state?.cancelled?.get() != true) callback.done()
            if (BuildConfig.DEBUG) Log.i(TAG, "Synthesis finished id=${state?.id}, cancelled=${state?.cancelled?.get() == true}, " +
                "elapsedMs=${(System.nanoTime() - startedAt) / 1_000_000}, " +
                "elapsedRealtimeMs=${SystemClock.elapsedRealtime() - startedRealMs}")
            if (debug != null) {
                val totalAwakeMs = (System.nanoTime() - startedAt) / 1_000_000
                val totalElapsedMs = SystemClock.elapsedRealtime() - startedRealMs
                Log.i(TAG, "KOKORO_TIMING id=${state?.id} chunks=$chunkIndex/$chunkCount chars=$textChars " +
                    "startup=${startupAwakeNs / 1_000_000}/${startupElapsedMs}ms " +
                    "speak=${speakAwakeNs / 1_000_000}/${speakElapsedMs}ms " +
                    "g2p=${debug.phonemizeNs.get() / 1_000_000}ms " +
                    "inference=${debug.inferenceNs.get() / 1_000_000}ms " +
                    "pipeWrite=${debug.nativeWriteNs.get() / 1_000_000}ms " +
                    "pipeRead=${debug.pcmReadNs.get() / 1_000_000}ms " +
                    "callback=${callbackAwakeNs / 1_000_000}/${callbackElapsedMs}ms " +
                    "audio=${callbackSamples * 1000 / SAMPLE_RATE}ms " +
                    "total=$totalAwakeMs/${totalElapsedMs}ms " +
                    "suspendGap=${totalElapsedMs - totalAwakeMs}ms engineWakeLock=disabled")
            }
            logPowerState("request_end", state?.id)
            // A failed, retried or cancelled request discards all its staged samples.
            // A storage failure after delivery must never interrupt worker cleanup.
            pauseRequest?.let {
                runCatching { it.finish(acceptedForTiming && state?.cancelled?.get() == false) }
                    .onFailure { error -> Log.w(TAG, "Could not save pause timing", error) }
            }
            state?.let { session.finishRequest(it) }
            KokoroTestCapture.find(request.params.getString(KokoroTestCapture.PARAM))?.let { capture ->
                val retired = runBlocking { session.awaitTestRetirement() }
                capture.add("KOKORO_TEST failure=$testSynthesisFailed retirementConfirmed=$retired")
                if (retired) capture.finished.complete(Unit)
            }
            if (activeRequest === state) {
                activeRequest = null
            }
            synthesisLock.unlock()
        }
    }

    override fun onStop() {
        val state = activeRequest
        state?.cancelled?.set(true)
        if (BuildConfig.DEBUG) Log.i(TAG, "Synthesis stop requested; active=${state != null}, id=${state?.id}")
        if (state != null && ::session.isInitialized) {
            // Request cancellation from a separate native stdin reader. The
            // graph checks it between safe GPU stages and keeps the warm model
            // on the normal path. A wedged driver still gets a bounded escape
            // hatch, but `onStop()` itself never blocks Android's caller.
            session.requestCancel(state)
        }
    }

    override fun onDestroy() {
        if (powerReceiverRegistered) {
            unregisterReceiver(powerReceiver)
            powerReceiverRegistered = false
        }
        activeRequest?.cancelled?.set(true)
        serviceScope.cancel()
        if (::session.isInitialized) session.close()
        super.onDestroy()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        if (::session.isInitialized) session.releaseIdleWorker("Android low memory")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isWorkerMemoryPressure(level) && ::session.isInitialized) {
            session.releaseIdleWorker("Android memory pressure ($level)")
        }
    }

    private fun streamPcm(
        pcm: ShortArray,
        callback: SynthesisCallback,
        isCancelled: () -> Boolean,
    ): Int {
        val maxBytes = (callback.maxBufferSize.takeIf { it >= 2 } ?: DEFAULT_CALLBACK_BUFFER_BYTES)
            .let { it - (it % 2) }
        val buffer = ByteArray(maxBytes)
        var sampleOffset = 0
        while (sampleOffset < pcm.size) {
            if (isCancelled()) return sampleOffset
            val count = minOf(buffer.size / 2, pcm.size - sampleOffset)
            for (index in 0 until count) {
                val sample = pcm[sampleOffset + index].toInt()
                buffer[index * 2] = (sample and 0xff).toByte()
                buffer[index * 2 + 1] = ((sample ushr 8) and 0xff).toByte()
            }
            val byteCount = count * 2
            if (callback.audioAvailable(buffer, 0, byteCount) != TextToSpeech.SUCCESS) {
                // Android may invalidate the callback concurrently with
                // onStop(). That is a normal cancellation, not a stream error.
                if (isCancelled()) return sampleOffset
                throw IllegalStateException("TTS client rejected a Kokoro audio chunk")
            }
            sampleOffset += count
        }
        return sampleOffset
    }

    /** Debug-only device power observations. */
    private fun logPowerState(event: String, requestId: Long?) {
        if (!BuildConfig.DEBUG || !::powerManager.isInitialized) return
        // A diagnostic must never turn an otherwise successful synthesis into an error.
        val details = runCatching {
            val standby = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                powerManager.isLowPowerStandbyEnabled.toString()
            } else "unsupported"
            val standbyExempt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                powerManager.isExemptFromLowPowerStandby.toString()
            } else "unsupported"
            val lightIdle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                powerManager.isDeviceLightIdleMode.toString()
            } else "unsupported"
            "engineWakeLock=disabled interactive=${powerManager.isInteractive} " +
                "batterySaver=${powerManager.isPowerSaveMode} " +
                "deviceIdle=${powerManager.isDeviceIdleMode} lightIdle=$lightIdle " +
                "lowPowerStandby=$standby standbyExempt=$standbyExempt " +
                "batteryOptimizationExempt=${powerManager.isIgnoringBatteryOptimizations(packageName)} " +
                "elapsedRealtimeMs=${SystemClock.elapsedRealtime()} uptimeMs=${SystemClock.uptimeMillis()}"
        }.getOrElse { "probeError=${it.javaClass.simpleName}" }
        Log.i(TAG, "KOKORO_POWER event=$event id=$requestId $details")
    }

    private fun legacyLanguage(locale: Locale?): Array<String> {
        if (locale == null || locale == Locale.ROOT) return arrayOf("", "", "")
        val language = locale.safeIso3Language().ifBlank { locale.language }
        val country = try { locale.isO3Country } catch (_: Throwable) { locale.country }
        return arrayOf(language, country, locale.variant)
    }

    private fun preferredVoice(): InstalledKokoroVoice? =
        catalog.findByVoiceName(defaultVoiceId) ?: catalog.preferred()

    companion object {
        private const val TAG = "AdrenoTtsService"
        private const val SAMPLE_RATE = 24_000
        private const val DEFAULT_CALLBACK_BUFFER_BYTES = 8 * 1024
    }
}
