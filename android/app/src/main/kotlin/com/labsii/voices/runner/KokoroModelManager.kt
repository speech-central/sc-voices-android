/*
 * Derived from a8nova/adreno-llms, copyright 2026 a8nova.
 * Modified in 2026 for automatic Kokoro installation in an Android TTS engine.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.labsii.voices.runner

import com.labsii.voices.R
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL

/**
 * Installs Kokoro-82M, its phonemizer data, and the bundled voice catalogue. Downloads are resumable and every file is promoted
 * atomically only after its expected size and checksum have been verified.
 */
class KokoroModelManager private constructor(private val context: Context) {

    sealed interface State {
        data object NotInstalled : State
        data object Preparing : State
        data class Downloading(
            val currentFile: String,
            val bytesDone: Long,
            val bytesTotal: Long,
        ) : State {
            val progress: Int
                get() = if (bytesTotal <= 0L) 0 else ((bytesDone * 100L) / bytesTotal).toInt()
        }
        data object WaitingForNetwork : State
        data class WaitingForMeteredApproval(val remainingBytes: Long) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    private val root = runtimeDir(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(
        if (isReady(context)) State.Ready else State.NotInstalled,
    )
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile private var installJob: Job? = null

    /** Starts or resumes installation. Repeated calls are single-flight. */
    @Synchronized
    fun ensureInstalled(allowMetered: Boolean = false) {
        if (installJob?.isActive == true) return
        if (isReady(context)) {
            _state.value = State.Ready
            context.sendBroadcast(Intent(TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED))
            return
        }
        _state.value = State.Preparing
        installJob = scope.launch(start = CoroutineStart.LAZY) {
            val started = SystemClock.elapsedRealtime()
            try {
                verifyPackagedRuntime()
                extractBundledRuntimeFiles()
                downloadMissingFiles(allowMetered || BASE_DOWNLOADS.first().let { VerifiedFile.isVerified(File(root,it.localPath),it.sizeBytes,it.sha256) })
                if (!isReady(context)) throw problem(R.string.install_invalid)
                _state.value = State.Ready
                context.sendBroadcast(Intent(TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED))
            } catch (pause: DownloadPaused) {
                synchronized(this@KokoroModelManager) {
                    installJob = null
                    _state.value = pause.waitingState
                }
            } catch (_: CancellationException) {
                _state.value = State.NotInstalled
            } catch (t: Throwable) {
                Log.e(TAG, "Kokoro installation failed", t)
                // Make even an immediate repeat failure visible to StateFlow collectors.
                delay((700L - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0L))
                synchronized(this@KokoroModelManager) {
                    installJob = null
                    _state.value = State.Failed(downloadFailureMessage(t))
                }
            }
        }
        installJob?.start()
    }

    fun retry(allowMetered: Boolean = false) = ensureInstalled(allowMetered)

    private class DownloadPaused(val waitingState: State) : IOException()

    private fun checkDownloadConnection(allowMetered: Boolean, remainingBytes: Long) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity?.activeNetwork
        val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
        val connected = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val decision = DownloadConnectionPolicy.decide(
            connected = connected,
            metered = connectivity?.isActiveNetworkMetered != false,
            approved = allowMetered,
        )
        when (decision) {
            DownloadConnectionPolicy.Decision.OFFLINE -> throw DownloadPaused(State.WaitingForNetwork)
            DownloadConnectionPolicy.Decision.ASK -> throw DownloadPaused(
                State.WaitingForMeteredApproval(remainingBytes.coerceAtLeast(0L)),
            )
            DownloadConnectionPolicy.Decision.DOWNLOAD -> Unit
        }
    }

    private class InstallProblem(message: String) : IOException(message)
    private fun problem(id: Int, vararg args: Any) = InstallProblem(context.getString(id, *args))

    private fun downloadFailureMessage(error: Throwable): String {
        val causes = generateSequence(error) { it.cause }.take(10).toList()
        if (causes.any { it is UnknownHostException || it is SocketException || it is SocketTimeoutException }) {
            val offline = runCatching {
                val connectivity = context.getSystemService(ConnectivityManager::class.java)
                connectivity != null && connectivity.activeNetwork == null
            }.getOrDefault(false)
            if (offline) return context.getString(R.string.offline_body)
            if (causes.any { it is UnknownHostException || it is SocketException }) {
                return context.getString(R.string.server_error)
            }
            if (causes.any { it is SocketTimeoutException }) {
                return context.getString(R.string.timeout_error)
            }
        }
        return (error as? InstallProblem)?.message ?: context.getString(R.string.retry_generic)
    }

    private fun verifyPackagedRuntime() {
        val binary = File(context.applicationInfo.nativeLibraryDir, NATIVE_BINARY)
        if (!binary.isFile) {
            throw problem(R.string.install_invalid)
        }
        for (relative in BUNDLED_FILES) {
            try {
                context.assets.open("$ASSET_ROOT/$relative").close()
            } catch (_: IOException) {
                throw problem(R.string.install_invalid)
            }
        }
    }

    @Synchronized
    private fun extractBundledRuntimeFiles() {
        root.mkdirs()
        if (bundledRuntimeReady(context)) return
        if (File(root, RUNTIME_MARKER).delete()) VerifiedFile.changed()
        for (relative in BUNDLED_FILES) {
            val destination = File(root, relative)
            destination.parentFile?.mkdirs()
            val temporary = File(destination.parentFile, destination.name + ".tmp")
            context.assets.open("$ASSET_ROOT/$relative").use { input ->
                FileOutputStream(temporary, false).use { output ->
                    input.copyTo(output, BUFFER_BYTES)
                    output.fd.sync()
                }
            }
            if (!temporary.renameTo(destination)) {
                temporary.delete()
                throw problem(R.string.file_error, relative)
            }
        }
        VerifiedFile.atomicWrite(File(root, RUNTIME_MARKER), runtimeGeneration(context))
    }

    private fun downloadMissingFiles(allowMetered: Boolean) {
        root.mkdirs()
        val downloads = DOWNLOADS
        val total = totalDownloadBytes
        var completed = downloads.sumOf { spec ->
            File(root, spec.localPath).takeIf { it.isFile && it.length() == spec.sizeBytes }?.length() ?: 0L
        }
        val remaining = total - completed
        if (remaining > 0L && root.usableSpace in 1L until (remaining + MIN_FREE_SPACE_BYTES)) {
            throw problem(R.string.storage_error, megabytesRoundedUp(remaining + MIN_FREE_SPACE_BYTES))
        }

        for (spec in downloads) {
            val destination = File(root, spec.localPath)
            if (destination.isFile && destination.length() == spec.sizeBytes) {
                _state.value = State.Downloading(context.getString(R.string.verify_file, spec.description(context)), completed, total)
                if (VerifiedFile.isVerified(destination, spec.sizeBytes, spec.sha256) ||
                    VerifiedFile.verify(destination, spec.sizeBytes, spec.sha256)) {
                    VerifiedFile.record(destination, spec.sha256)
                    notifyVoiceDataChanged(spec)
                    continue
                }
                if (!destination.delete()) {
                    throw problem(R.string.file_error, destination.name)
                }
                VerifiedFile.changed()
                completed -= spec.sizeBytes
                ensureFreeSpace(spec.sizeBytes)
            }
            if (destination.exists() && destination.delete()) VerifiedFile.changed()
            completed = downloadOne(spec, completed, allowMetered, total)
        }
    }

    private fun downloadOne(spec: DownloadSpec, completedBefore: Long, allowMetered: Boolean, total: Long): Long {
        val destination = File(root, spec.localPath)
        destination.parentFile?.mkdirs()
        val label = spec.description(context)
        val partial = File(destination.parentFile, destination.name + ".part")
        if (partial.length() > spec.sizeBytes) partial.delete()
        if (partial.length() == spec.sizeBytes) {
            verifyChecksum(partial, spec)
            promote(partial, destination)
            VerifiedFile.record(destination, spec.sha256)
            notifyVoiceDataChanged(spec)
            return completedBefore + spec.sizeBytes
        }

        var existing = partial.length()
        checkDownloadConnection(allowMetered, total - completedBefore - existing)
        val connection = (URL("$HF_BASE/${spec.remotePath}").openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", "Labsii-Voices/${com.labsii.voices.BuildConfig.VERSION_NAME}")
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }

        try {
            connection.connect()
            val response = connection.responseCode
            if (response !in 200..299) throw problem(R.string.http_error, response, destination.name)
            val append = existing > 0L && response == HttpURLConnection.HTTP_PARTIAL
            if (!append) {
                existing = 0L
                partial.delete()
            }

            var fileBytes = existing
            var lastReported = fileBytes
            var lastNetworkCheck = SystemClock.elapsedRealtime()
            _state.value = State.Downloading(label, completedBefore + fileBytes, total)
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastNetworkCheck >= 500L) {
                            checkDownloadConnection(allowMetered, total - completedBefore - fileBytes)
                            lastNetworkCheck = now
                        }
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        if (fileBytes + count > spec.sizeBytes) throw problem(R.string.integrity_error, destination.name)
                        output.write(buffer, 0, count)
                        fileBytes += count
                        if (fileBytes - lastReported >= PROGRESS_STEP_BYTES || fileBytes == spec.sizeBytes) {
                            lastReported = fileBytes
                            _state.value = State.Downloading(
                                label,
                                completedBefore + minOf(fileBytes, spec.sizeBytes),
                                total,
                            )
                        }
                    }
                    output.fd.sync()
                }
            }
            if (partial.length() != spec.sizeBytes) {
                throw problem(R.string.integrity_error, destination.name)
            }
            verifyChecksum(partial, spec)
            promote(partial, destination)
            VerifiedFile.record(destination, spec.sha256)
            notifyVoiceDataChanged(spec)
            return completedBefore + spec.sizeBytes
        } finally {
            connection.disconnect()
        }
    }

    private fun promote(partial: File, destination: File) {
        if (!partial.renameTo(destination)) throw problem(R.string.file_error, destination.name)
    }

    private fun notifyVoiceDataChanged(spec: DownloadSpec) {
        if (spec.localPath.startsWith(VOICE_DIRECTORY)) {
            context.sendBroadcast(Intent(TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED))
        }
    }

    private fun ensureFreeSpace(bytesNeeded: Long) {
        if (root.usableSpace in 1L until (bytesNeeded + MIN_FREE_SPACE_BYTES)) {
            throw problem(R.string.storage_error, megabytesRoundedUp(bytesNeeded + MIN_FREE_SPACE_BYTES))
        }
    }

    private fun verifyChecksum(file: File, spec: DownloadSpec) {
        if (VerifiedFile.verify(file, spec.sizeBytes, spec.sha256)) return
        file.delete()
        throw problem(R.string.integrity_error, file.name)
    }

    private data class DownloadSpec(
        val labelRes: Int,
        val remotePath: String,
        val localPath: String,
        val sizeBytes: Long,
        val sha256: String,
        val voiceName: String? = null,
    ) {
        fun description(context: Context): String = when (labelRes) {
            R.string.file_voice -> context.getString(labelRes, voiceName)
            R.string.file_language -> {
                val language = java.util.Locale.forLanguageTag(remotePath.split('/')[1])
                context.getString(labelRes, language.getDisplayLanguage(context.resources.configuration.locales[0]),
                    remotePath.substringAfterLast('/'))
            }
            R.string.file_pronunciation -> context.getString(labelRes, remotePath.substringAfterLast('/'))
            else -> context.getString(labelRes)
        }
    }

    companion object {
        private const val TAG = "KokoroModelManager"
        private const val NATIVE_BINARY = "libkokoro.so"
        private const val ASSET_ROOT = "kokoro"
        private const val VOICE_DIRECTORY = "assets/voices/"
        private const val RUNTIME_MARKER = ".bundled_runtime_v1"
        private const val RUNTIME_VERSION = "1.0.10-119-protocol3"
        private const val BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_STEP_BYTES = 1024 * 1024
        private const val MIN_FREE_SPACE_BYTES = 32L * 1024L * 1024L
        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val HF_REVISION = "7a5f7a1d4fe10589d4b7984b6161591065902707"
        private const val HF_BASE =
            "https://huggingface.co/a8nova/adreno-llms-weights/resolve/$HF_REVISION/kokoro-82m"

        private val BUNDLED_FILES = listOf(
            "assets/phoneme_vocab.tsv",
            "kernels/conv_1d.cl",
            "kernels/conv_transpose_1d.cl",
            "kernels/hifigan_residual_block.cl",
            "kernels/istft.cl",
            "kernels/length_regulator.cl",
            "kernels/text_encoder.cl",
            "kernels/utils.cl",
        )

        private val BASE_DOWNLOADS = listOf(
            DownloadSpec(R.string.file_model, "model.fp16.bin", "weights/model.fp16.bin", 163_526_820, "94725a9a8f70300e5fc600523bd664960f0fd0126b8ad9349ac28bdb04b77f7c"),
            DownloadSpec(R.string.file_metadata, "model.fp16.meta.json", "weights/model.fp16.meta.json", 120_787, "355b6522bf36c14fc40e618e97f075b3c8c397cd5e6bbca18a2d1529468d39f9"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/en_dict", "assets/espeak-ng-data/en_dict", 168_304, "7a559766d239f7642632350d421e2b6f2330cc8f56ec4953e1daf37e5dde34e2"),
            DownloadSpec(R.string.file_pronunciation, "espeak-lang/en/intonations", "assets/espeak-ng-data/intonations", 2_584, "c4ff28c76c30cf7d9f07643e08ec39e68769ef648098269b5c0ab7731218e219"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en", "assets/espeak-ng-data/lang/gmw/en", 148, "4c8f40ba654a18e2e5d7837f55db5df294eba3a731cd861d421ea52516c16677"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-029", "assets/espeak-ng-data/lang/gmw/en-029", 355, "d450cc687501aa1c68466958373f2b3acea7eb7b4be0c4f5d04b02ccaed72b95"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-GB-scotland", "assets/espeak-ng-data/lang/gmw/en-GB-scotland", 312, "adbd70bed8594f2ed878121f49a4bd49a41a6564cd1102fc749f92c72c434617"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-GB-x-gbclan", "assets/espeak-ng-data/lang/gmw/en-GB-x-gbclan", 252, "3d3caf12aa3abeb3e13836dee250e98acff3cd7f08d252559332a6d91bf500c5"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-GB-x-gbcwmd", "assets/espeak-ng-data/lang/gmw/en-GB-x-gbcwmd", 200, "99136e9688eef0ba1ff874f366ee8dff7090e58bd424aa93d22ee2775f16b8c4"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-GB-x-rp", "assets/espeak-ng-data/lang/gmw/en-GB-x-rp", 264, "a305a95506b5deef64faf93428690ddfd14da5f3c3f6a23dd0353ccc563e538a"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-Shaw", "assets/espeak-ng-data/lang/gmw/en-Shaw", 124, "11b887abe5b3fa11c2bb760fcf545bdbbd053666869f18c67e6ea9f10facec44"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-US", "assets/espeak-ng-data/lang/gmw/en-US", 272, "4c5f247313a4206d2d5b2b411b973a007b0617f0633add363a74717aba8d421c"),
            DownloadSpec(R.string.file_language, "espeak-lang/en/lang/gmw/en-US-nyc", "assets/espeak-ng-data/lang/gmw/en-US-nyc", 285, "62b13f9a239fee09b8ddc230a171ebdcd0cd2f14c4b198ebe0b6f9682ba2f372"),
            DownloadSpec(R.string.file_pronunciation, "espeak-lang/en/phondata", "assets/espeak-ng-data/phondata", 600_104, "fbf85d4b2d5ed7f0da20e22a3063cfb2ad0bb36cfb322d5e21a2e9710ad509b7"),
            DownloadSpec(R.string.file_pronunciation, "espeak-lang/en/phondata-manifest", "assets/espeak-ng-data/phondata-manifest", 22_936, "e9dd3bee1b8453a45d2fa08684f850bc156f2021b45e4cc5d1919409cb1e0647"),
            DownloadSpec(R.string.file_pronunciation, "espeak-lang/en/phonindex", "assets/espeak-ng-data/phonindex", 48_270, "e38b0e293efa022f0569280576d15fcef0d1e339471e6d4a314d9b5e2b6afa0f"),
            DownloadSpec(R.string.file_pronunciation, "espeak-lang/en/phontab", "assets/espeak-ng-data/phontab", 63_412, "f3158807605f48fe01f5a75ae6d178d1d906a2687166455f458bf1a199ac172d"),
        )

        private fun languageOf(spec: DownloadSpec): String? = when {
            spec.remotePath.startsWith("espeak-lang/") && !spec.remotePath.startsWith("espeak-lang/en/") -> spec.remotePath.split('/')[1]
            spec.remotePath.startsWith("voices/") || spec.remotePath.contains("/lang/gmw/") || spec.remotePath.endsWith("/en_dict") -> "en"
            else -> null
        }
        private val DOWNLOADS = BASE_DOWNLOADS + listOf(
            DownloadSpec(R.string.file_language, "espeak-lang/es/es_dict", "assets/espeak-ng-data/es_dict", 49543, "fc93aa40fcddeea4b1b47943d80f2c2c76aad143ad591bea4d287d4002f6a869"),
            DownloadSpec(R.string.file_language, "espeak-lang/es/lang/roa/es", "assets/espeak-ng-data/lang/roa/es", 67, "b0931c7b9a1751d35fe81ecdb4ccb26509a3c4d2cb107473546a7923bcf7f82e"),
            DownloadSpec(R.string.file_language, "espeak-lang/fr/fr_dict", "assets/espeak-ng-data/fr_dict", 63979, "7fea4f08be72e857f26131e89fa71fd11fe242375fc62315e7fe8959d52a06f4"),
            DownloadSpec(R.string.file_language, "espeak-lang/fr/lang/roa/fr", "assets/espeak-ng-data/lang/roa/fr", 85, "82d2d97d4f6a3f0b6610a45038a66863c2ec126a23f63de5b838e54f603dbfea"),
            DownloadSpec(R.string.file_language, "espeak-lang/hi/hi_dict", "assets/espeak-ng-data/hi_dict", 92143, "5a68c9532624e57ac845b26ce1e2e5034c4f6353bede46ecbe57e583ec8effd6"),
            DownloadSpec(R.string.file_language, "espeak-lang/hi/lang/inc/hi", "assets/espeak-ng-data/lang/inc/hi", 25, "2ce608938b91d201f4b68a10cbe99653112ce76050af6d7eed9f341e0f2ea324"),
            DownloadSpec(R.string.file_language, "espeak-lang/it/it_dict", "assets/espeak-ng-data/it_dict", 154408, "7ce5b6b4e2ee251516708584267a413a3c02b2fa07cb527a2eb421fbbb3b12cf"),
            DownloadSpec(R.string.file_language, "espeak-lang/it/lang/roa/it", "assets/espeak-ng-data/lang/roa/it", 116, "36f88c49bbe77221546f528f31632af1c29dcc265e945cd34f437ad85d99596c"),
            DownloadSpec(R.string.file_language, "espeak-lang/pt/pt_dict", "assets/espeak-ng-data/pt_dict", 140619, "ba6655f595d14de610eaa954e5f87bf6da914e622763f92a3d987be4fb9a7125"),
            DownloadSpec(R.string.file_language, "espeak-lang/pt/lang/roa/pt-BR", "assets/espeak-ng-data/lang/roa/pt-BR", 194, "5ad528d8eb9d67fe7365c71e1f475393b939e67495621569f35e6282b6f9d4ea"),
        ) + KokoroVoices.all.map { voice ->
            DownloadSpec(
                labelRes = R.string.file_voice,
                voiceName = voice.displayName,
                remotePath = voice.remotePath,
                localPath = voice.localPath,
                sizeBytes = KokoroVoices.PACK_BYTES,
                sha256 = voice.sha256,
            )
        }
        val totalDownloadBytes: Long = DOWNLOADS.sumOf { it.sizeBytes }


        @Volatile private var instance: KokoroModelManager? = null

        fun get(context: Context): KokoroModelManager = instance ?: synchronized(this) {
            instance ?: KokoroModelManager(context.applicationContext).also { instance = it }
        }

        fun runtimeDir(context: Context): File = File(context.filesDir, "kokoro")

        // Start warming a small, bounded prefix on an IO thread while
        // settings and the worker host are being resolved. No full hash,
        // process launch or UI-thread read. Native upload continues in order.
        internal suspend fun beginReadAhead(context: Context) {
            val model = BASE_DOWNLOADS.first()
            val file = File(runtimeDir(context), model.localPath)
            if (!VerifiedFile.isVerified(file, model.sizeBytes, model.sha256)) return
            val buffer = ByteArray(BUFFER_BYTES)
            file.inputStream().use { input ->
                var remaining = 8 * 1024 * 1024
                while (remaining > 0) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer, 0, minOf(buffer.size, remaining))
                    if (n <= 0) return
                    remaining -= n
                }
            }
        }

        // Android can bind directly after an APK update, before either activity runs.
        // Refresh only the small APK assets. Never download or hash weights on discovery.
        internal fun refreshForDiscovery(context: Context) {
            if (bundledRuntimeReady(context)) return
            val model = BASE_DOWNLOADS.first()
            if (!VerifiedFile.isVerified(File(runtimeDir(context), model.localPath),
                    model.sizeBytes, model.sha256)) return
            try {
                get(context).extractBundledRuntimeFiles()
            } catch (e: Exception) {
                Log.e(TAG, "Bundled runtime refresh failed. Open SC Kokoro to finish setup.", e)
            }
        }

        fun isRuntimeReady(context: Context): Boolean {
            val root = runtimeDir(context)
            val binary = File(context.applicationInfo.nativeLibraryDir, NATIVE_BINARY)
            return binary.isFile &&
                bundledRuntimeReady(context) &&
                BASE_DOWNLOADS.filter { languageOf(it) == null }.all { spec ->
                    VerifiedFile.isVerified(File(root, spec.localPath), spec.sizeBytes, spec.sha256)
                }
        }

        fun hasPronunciation(context: Context, language: String): Boolean =
            DOWNLOADS.filter { languageOf(it) == language && !it.remotePath.startsWith("voices/") }
                .all { VerifiedFile.isVerified(File(runtimeDir(context), it.localPath), it.sizeBytes, it.sha256) }

        fun isVoiceInstalled(context: Context, voice: KokoroVoiceSpec): Boolean =
            VerifiedFile.isVerified(File(runtimeDir(context), voice.localPath), KokoroVoices.PACK_BYTES, voice.sha256)

        fun isReady(context: Context): Boolean {
            val root = runtimeDir(context)
            return isRuntimeReady(context) &&
                DOWNLOADS.all { spec -> VerifiedFile.isVerified(File(root, spec.localPath), spec.sizeBytes, spec.sha256) }
        }

        @Volatile private var generation: String? = null

        private fun runtimeGeneration(context: Context): String = generation ?: synchronized(this) {
            generation ?: "$RUNTIME_VERSION:${context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime}"
                .also { generation = it }
        }

        private fun bundledRuntimeReady(context: Context): Boolean {
            val root = runtimeDir(context)
            return BUNDLED_FILES.all { File(root, it).isFile } && runCatching {
                File(root, RUNTIME_MARKER).readText() == runtimeGeneration(context)
            }.getOrDefault(false)
        }

        private fun megabytesRoundedUp(bytes: Long): Long =
            bytes / 1_000_000L + if (bytes % 1_000_000L == 0L) 0L else 1L
    }
}
