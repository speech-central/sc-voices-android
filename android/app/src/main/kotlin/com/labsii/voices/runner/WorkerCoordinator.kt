/* Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0 */
package com.labsii.voices.runner

import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The TTS service may be destroyed and rebound while its native process is
 * retiring. All service instances in the application process share this slot.
 * A reservation also covers an in-flight factory, even if its caller times out.
 * Only the startup executor waits here. Never acquire a session lock from here.
 */
internal class WorkerCoordinator {
    companion object {
        val application = WorkerCoordinator()
    }

    class Lease(val id: Long, val mode: KokoroWorkerMode, val debug: Boolean) {
        var process: Process? = null // protected by the coordinator lock
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var current: Lease? = null
    private var sequence = 0L
    private var lastExitMs: Long? = null
    private var lastExitId = 0L

    private fun trace(lease: Lease, event: String, extra: String = "") {
        if (!lease.debug) return
        Log.i("KokoroSession", "KOKORO_WORKER event=$event token=${lease.id} host=${lease.mode.id} " +
            "worker=${System.identityHashCode(lease.process)} elapsedRealtimeMs=${SystemClock.elapsedRealtime()}$extra")
    }

    // Also recover a late exit after the bounded retirement observer gave up.
    private fun releaseIfDead(lease: Lease) {
        if (current !== lease || lease.process?.isAlive != false) return
        lastExitId = lease.id
        lastExitMs = if (lease.debug) SystemClock.elapsedRealtime() else null
        trace(lease, "exit_confirmed")
        current = null
        changed.signalAll()
    }

    fun reserve(mode: KokoroWorkerMode, debug: Boolean, timeoutMs: Long,
                aborted: () -> Boolean): Lease? = lock.withLock {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var waitingFor = 0L
        while (current != null) {
            if (aborted()) return null
            val old = checkNotNull(current)
            releaseIfDead(old)
            if (current == null) break
            val left = deadline - System.nanoTime()
            if (left <= 0) throw IOException("Previous Kokoro worker or launch did not retire within ${timeoutMs}ms")
            if (debug && waitingFor != old.id) {
                waitingFor = old.id
                Log.i("KokoroSession", "KOKORO_WORKER event=wait previous=$waitingFor " +
                    "pendingLaunch=${old.process == null} elapsedRealtimeMs=${SystemClock.elapsedRealtime()}")
            }
            changed.awaitNanos(left)
        }
        if (aborted()) return null
        val lease = Lease(++sequence, mode, debug)
        current = lease
        lease
    }

    // Never hold the lock during ProcessBuilder.start(), Binder IPC or pipe I/O.
    fun creating(lease: Lease) = lock.withLock {
        if (lease.debug) {
            val gap = lastExitMs?.let { SystemClock.elapsedRealtime() - it } ?: -1L
            trace(lease, "create_begin", " previous=$lastExitId gapMs=$gap")
        }
    }

    fun created(lease: Lease, process: Process) = lock.withLock {
        check(current === lease && lease.process == null)
        lease.process = process
        trace(lease, "created")
    }

    fun abandonLaunch(lease: Lease) = lock.withLock {
        if (current === lease && lease.process == null) {
            trace(lease, "launch_abandoned")
            current = null
            changed.signalAll()
        }
    }

    fun exited(lease: Lease) = lock.withLock { releaseIfDead(lease) }
    fun wakeCancelledStartup() = lock.withLock { changed.signalAll() }
}
