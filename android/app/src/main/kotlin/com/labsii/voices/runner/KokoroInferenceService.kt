/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import android.app.Service
import android.content.Intent
import android.os.*
import java.io.File
import kotlin.concurrent.thread

/** One native lifetime per private Android process. Never runs in the UI process. */
class KokoroInferenceService : Service() {
    private var owner: String? = null
    private var parent: IBinder? = null
    private val parentDeath = IBinder.DeathRecipient { terminate() }
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            RUN -> launch(message)
            STOP -> if (owner != null && message.data.getString("token") == owner) terminate()
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = messenger.binder
    override fun onUnbind(intent: Intent): Boolean { if (owner != null) terminate(); return false }
    override fun onDestroy() { parent?.unlinkToDeath(parentDeath, 0); if (owner != null) terminate(); super.onDestroy() }

    @Suppress("DEPRECATION")
    private fun launch(message: Message) {
        val data = message.data
        data.classLoader = ParcelFileDescriptor::class.java.classLoader
        val input = data.getParcelable<ParcelFileDescriptor>("input")
        val output = data.getParcelable<ParcelFileDescriptor>("output")
        val errors = data.getParcelable<ParcelFileDescriptor>("errors")
        val token = data.getString("token")
        val reply = message.replyTo
        fun respond(kind: Int, code: Int = 0) {
            runCatching { reply?.send(Message.obtain(null, kind).apply {
                this.data = Bundle().apply { putString("token", token); putInt("pid", android.os.Process.myPid()); putInt("code", code) }
            }) }
        }
        if (owner != null || token.isNullOrEmpty() || reply == null || input == null || output == null || errors == null) {
            listOfNotNull(input, output, errors).forEach { runCatching { it.close() } }
            respond(REJECTED)
            return
        }
        owner = token
        parent = reply.binder
        try { reply.binder.linkToDeath(parentDeath, 0) } catch (_: RemoteException) { terminate(); return }
        respond(STARTED)
        thread(name = "kokoro-native") {
            var code = 1
            try {
                val directory = File(requireNotNull(data.getString("directory"))).canonicalFile
                require(directory == KokoroModelManager.runtimeDir(this).canonicalFile) { "Invalid runtime directory" }
                val args = requireNotNull(data.getStringArray("args"))
                require(args.size == 5 && args[0] == "--serve-stream" &&
                    args[1] == "--voice" && args[3] == "--voicepack")
                val env = requireNotNull(data.getStringArray("env"))
                require(env.all { it.substringBefore('=') in ENV_KEYS })
                System.loadLibrary("kokoro_service")
                code = nativeRun(input.fd, output.fd, errors.fd, directory.path, args, env)
            } catch (failure: Throwable) {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(errors).use {
                        it.write(("ERROR: Android service host: " + failure.toString().take(1500) + "\n").toByteArray())
                    }
                }
            } finally {
                respond(EXITING, code)
                terminate()
            }
        }
    }

    private external fun nativeRun(input: Int, output: Int, errors: Int, directory: String, args: Array<String>, env: Array<String>): Int
    private fun terminate() { android.os.Process.killProcess(android.os.Process.myPid()) }

    companion object {
        internal const val RUN = 1
        internal const val STOP = 2
        internal const val STARTED = 3
        internal const val EXITING = 4
        internal const val REJECTED = 5
        internal val ENV_KEYS = setOf("NNOPT_OPTIMIZE", "NNOPT_GENERATOR_PROFILE", "NNOPT_GENERATOR_PROBE", "NNOPT_GPU_FP32_GENERATOR", "NNOPT_PRE_ALLOC_WEIGHTS", "NNOPT_VERIFY_WEIGHTS",
            "NNOPT_QCOM_PRIORITY", "NNOPT_RECORD", "NNOPT_COOPERATIVE", "NNOPT_DIAGNOSTICS")
    }
}
