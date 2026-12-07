/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import android.content.*
import android.os.*
import java.io.*
import java.lang.Process
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Pipe-compatible Android service host. Exit means Binder death, not an EXITING message. */
internal class KokoroServiceProcess private constructor(
    private val context: Context, private val builder: ProcessBuilder,
    private val pipes: List<Array<ParcelFileDescriptor>>,
) : Process() {
    private val token = UUID.randomUUID().toString()
    private val exited = CountDownLatch(1)
    private val stopping = AtomicBoolean()
    private val finished = AtomicBoolean()
    private var bound = false
    private var sent = false
    @Volatile private var remote: IBinder? = null
    @Volatile private var workerPid = 0
    @Volatile private var code = 1
    @Volatile var failureReason: String? = null
        private set
    private val input = ParcelFileDescriptor.AutoCloseInputStream(pipes[1][0])
    private val errors = ParcelFileDescriptor.AutoCloseInputStream(pipes[2][0])
    private val output = ParcelFileDescriptor.AutoCloseOutputStream(pipes[0][1])
    private val death = IBinder.DeathRecipient { handler.post { finish() } }
    private val replies = Messenger(Handler(handler.looper) { message ->
        if (message.data.getString("token") == token && !finished.get()) {
            when (message.what) {
                KokoroInferenceService.STARTED -> {
                    val pid = message.data.getInt("pid")
                    if (pid > 0 && pid != android.os.Process.myPid()) workerPid = pid
                    if (stopping.get()) killOwnedWorker()
                }
                KokoroInferenceService.EXITING -> code = message.data.getInt("code", 1)
                KokoroInferenceService.REJECTED -> finish("Android service already has an owner")
            }
        }
        true
    })
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (finished.get()) return
            remote = binder
            try {
                binder.linkToDeath(death, 0)
                if (stopping.get()) { finish("Startup cancelled before native launch"); return }
                val message = Message.obtain(null, KokoroInferenceService.RUN).apply {
                    replyTo = replies
                    data = Bundle().apply {
                        putString("token", token)
                        putString("directory", builder.directory()!!.absolutePath)
                        putStringArray("args", builder.command().drop(1).toTypedArray())
                        putStringArray("env", builder.environment().filterKeys { it in KokoroInferenceService.ENV_KEYS }
                            .map { "${it.key}=${it.value}" }.toTypedArray())
                        putParcelable("input", pipes[0][0]); putParcelable("output", pipes[1][1]); putParcelable("errors", pipes[2][1])
                    }
                }
                sent = true
                Messenger(binder).send(message)
                closeRemoteEnds()
            } catch (failure: Exception) {
                failureReason = failure.toString()
                if (binder.isBinderAlive && sent) { stopping.set(true); killOwnedWorker() }
                else finish(failureReason)
            }
        }
        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) { finish("Android refused the inference service binding") }
    }
    private fun lost() {
        if (sent && remote?.isBinderAlive == true) { stopping.set(true); killOwnedWorker() }
        else finish("Android inference service disconnected")
    }
    private fun bind() {
        if (stopping.get()) { finish("Startup cancelled"); return }
        try {
            bound = context.bindService(Intent(context, KokoroInferenceService::class.java), Context.BIND_AUTO_CREATE,
                Executor { handler.post(it) }, connection)
            if (!bound) finish("Could not bind Android inference service")
        } catch (failure: Exception) { finish(failure.toString()) }
    }
    private fun closeRemoteEnds() {
        listOf(pipes[0][0], pipes[1][1], pipes[2][1]).forEach { runCatching { it.close() } }
    }
    private fun finish(reason: String? = null) {
        if (!finished.compareAndSet(false, true)) return
        if (reason != null) failureReason = reason
        if (!sent && failureReason != null) runCatching {
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[2][1]).use {
                it.write(("ERROR: Service launch: ${failureReason!!.take(1500)}\n").toByteArray())
            }
        }
        remote?.let { runCatching { it.unlinkToDeath(death, 0) } }
        if (bound) { runCatching { context.unbindService(connection) }; bound = false }
        closeRemoteEnds()
        exited.countDown()
    }
    private fun killOwnedWorker() {
        val binder = remote ?: return
        if (!binder.isBinderAlive) { handler.post { finish() }; return }
        val pid = workerPid
        if (pid > 0) {
            // Same UID, token-confirmed dedicated process. Kill before any Binder call can block.
            android.os.Process.killProcess(pid)
        } else runCatching {
            Messenger(binder).send(Message.obtain(null, KokoroInferenceService.STOP).apply {
                data = Bundle().apply { putString("token", token) }
            })
        }
    }
    override fun getInputStream(): InputStream = input
    override fun getErrorStream(): InputStream = errors
    override fun getOutputStream(): OutputStream = output
    override fun isAlive(): Boolean = exited.count != 0L
    override fun waitFor(): Int { exited.await(); return code }
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exited.await(timeout, unit)
    override fun exitValue(): Int { if (isAlive) throw IllegalThreadStateException(); return code }
    override fun destroy() {
        stopping.set(true)
        handler.post { if (!sent) finish("Startup cancelled") else killOwnedWorker() }
    }
    override fun destroyForcibly(): Process { destroy(); killOwnedWorker(); return this }

    companion object {
        private val handler = Handler(HandlerThread("kokoro-service-ipc").apply { start() }.looper)
        fun start(context: Context, builder: ProcessBuilder): Process {
            val pipes = mutableListOf<Array<ParcelFileDescriptor>>()
            try {
                repeat(3) { pipes.add(ParcelFileDescriptor.createPipe()) }
                return KokoroServiceProcess(context.applicationContext, builder, pipes).also { process ->
                    handler.post { process.bind() }
                }
            } catch (failure: Throwable) {
                pipes.forEach { pair -> pair.forEach { runCatching { it.close() } } }
                throw failure
            }
        }
    }
}
