package com.labsii.voices.runner

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

class KokoroSessionTest {
    private class Pipe : InputStream() {
        private val bytes = LinkedBlockingQueue<Int>()
        @Volatile private var closed = false
        fun put(value: ByteArray) { value.forEach { bytes.put(it.toInt() and 255) } }
        override fun read(): Int {
            if (closed && bytes.isEmpty()) return -1
            return bytes.take().also { if (it < 0) closed = true }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val first = read()
            if (first < 0) return -1
            buffer[offset] = first.toByte()
            var count = 1
            while (count < length) {
                val next = bytes.poll() ?: break
                if (next < 0) { closed = true; break }
                buffer[offset + count++] = next.toByte()
            }
            return count
        }
        override fun close() { closed = true; bytes.offer(-1) }
    }

    private class FakeProcess(
        private val closeGate: CountDownLatch? = null,
        private val refuseExit: Boolean = false,
        private val destroyGate: CountDownLatch? = null,
        private val failDestroy: Boolean = false,
        private val forceExit: Boolean = false,
        private val announceReady: Boolean = true,
        val handle: (FakeProcess, String) -> Unit,
    ) : Process() {
        val audio = Pipe()
        val errors = Pipe()
        val ended = CountDownLatch(1)
        val alive = AtomicBoolean(true)
        val input = object : OutputStream() {
            val line = ByteArrayOutputStream()
            override fun write(value: Int) {
                if (!alive.get()) throw IOException("closed")
                if (value == 10) { val text = line.toString("UTF-8"); line.reset(); handle(this@FakeProcess, text) }
                else line.write(value)
            }
            override fun close() { closeGate?.await() }
        }
        init { if (announceReady) event("ready. protocol=3 build=test sayv=1") }
        fun event(value: String) = errors.put((value + "\n").toByteArray())
        fun success(id: String, energy: String = "") {
            event("KOKORO_PCM_BEGIN $id 2 24000")
            audio.put(byteArrayOf(100, 0, -100, -1))
            event("KOKORO_UTT_END $id OK$energy")
        }
        override fun getOutputStream(): OutputStream = input
        override fun getInputStream(): InputStream = audio
        override fun getErrorStream(): InputStream = errors
        override fun isAlive() = alive.get()
        override fun waitFor(): Int { ended.await(); return 0 }
        override fun waitFor(timeout: Long, unit: TimeUnit) = ended.await(timeout, unit)
        override fun exitValue(): Int { if (alive.get()) throw IllegalThreadStateException(); return 0 }
        override fun destroy() {
            if (failDestroy) throw IOException("simulated destroy failure")
            if (refuseExit) { destroyGate?.await(); return }
            exitNow()
            destroyGate?.await()
        }
        fun exitNow() {
            alive.set(false); audio.close(); errors.close(); ended.countDown()
        }
        override fun destroyForcibly(): Process {
            if (forceExit) exitNow() else destroy()
            return this
        }
    }

    // Deliberately runs a cancelled task too: simulates one already executing
    // when finishRequest() cancels its future, then delayed acquiring the lock.
    private class ManualDeadlines : ScheduledThreadPoolExecutor(1) {
        val tasks = mutableListOf<Runnable>()
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            tasks.add(command)
            return super.schedule({}, 1, TimeUnit.DAYS)
        }
    }

    private suspend fun fixture(
        factory: () -> FakeProcess,
        timeout: Long = 1000,
        scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(),
        retirementTimeout: Long = 5000,
        idleTimeout: Long = 120000,
        diagnostics: Boolean = false,
        startupTimeout: Long = 30_000,
        onBuilder: (ProcessBuilder) -> Unit = {},
        body: suspend (KokoroSession) -> Unit,
    ) {
        val dir = Files.createTempDirectory("kokoro-session-test").toFile()
        File(dir, "libkokoro.so").writeText("fixture")
        val session = KokoroSession(dir.path, dir, { builder -> onBuilder(builder); factory() }, timeout, 50, scheduler,
            retirementTimeout, idleTimeout, diagnostics, startupTimeout)
        try { body(session) } finally { session.close(); scheduler.shutdownNow(); dir.deleteRecursively() }
    }

    // Fake process exit can precede the startup executor's finally block.
    private suspend fun startAfterAbortedStartup(session: KokoroSession, request: KokoroSession.Request) {
        withTimeout(1000) {
            while (true) {
                try { session.start(request, "heart", "en-us"); break }
                catch (failure: IOException) {
                    if (failure.message != "Previous native startup is still retiring; refusing overlapping launch") throw failure
                    delay(1)
                }
            }
        }
    }

    @Test fun nativeReadinessTimeoutRetiresWorkerAndNextVoiceRecovers() = runBlocking {
        var starts = 0
        lateinit var stalled: FakeProcess
        fixture({
            starts++
            FakeProcess(announceReady = starts > 1) { p, line -> p.success(line.split(' ')[1]) }
                .also { if (starts == 1) stalled = it }
        }, startupTimeout = 100) { session ->
            val first = session.beginRequest()
            try {
                withTimeout(1000) { session.start(first, "alice", "en-gb") }
                fail("Expected startup timeout")
            } catch (failure: KokoroSession.StartupDeadlineException) {
                assertTrue(failure.message!!.contains("native_ready"))
            }
            session.finishRequest(first)
            assertTrue(stalled.ended.await(1, TimeUnit.SECONDS))
            val next = session.beginRequest()
            startAfterAbortedStartup(session, next)
            session.speak(next, "Recovered.", 1f) {}
            session.finishRequest(next)
        }
    }

    @Test fun blockedProcessCreationTimesOutWithoutOverlappingLateWorker() = runBlocking {
        val launchGate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val lateExited = CountDownLatch(1)
        var starts = 0
        lateinit var late: FakeProcess
        try {
            fixture({
                if (++starts == 1) {
                    entered.countDown()
                    launchGate.await()
                    FakeProcess { p, line -> p.success(line.split(' ')[1]) }.also {
                        late = it
                        Thread { it.ended.await(); lateExited.countDown() }.start()
                    }
                } else {
                    assertFalse("Late process must exit before replacement", late.isAlive)
                    FakeProcess { p, line -> p.success(line.split(' ')[1]) }
                }
            }, startupTimeout = 100) { session ->
                val first = session.beginRequest()
                try {
                    withTimeout(1000) { session.start(first, "alice", "en-gb") }
                    fail("Expected startup timeout")
                } catch (failure: KokoroSession.StartupDeadlineException) {
                    assertTrue(entered.await(1, TimeUnit.SECONDS))
                    assertTrue(failure.message!!.contains("process_create"))
                }
                session.finishRequest(first)
                val blocked = session.beginRequest()
                try {
                    session.start(blocked, "heart", "en-us")
                    fail("Must not overlap a launch whose result is unknown")
                } catch (failure: IOException) {
                    assertTrue(failure.message!!.contains("overlapping"))
                } finally { session.finishRequest(blocked) }
                assertEquals(1, starts)
                launchGate.countDown()
                withContext(Dispatchers.IO) { assertTrue(lateExited.await(1, TimeUnit.SECONDS)) }
                val recovered = session.beginRequest()
                startAfterAbortedStartup(session, recovered)
                session.speak(recovered, "Recovered.", 1f) {}
                session.finishRequest(recovered)
                assertEquals(2, starts)
            }
        } finally { launchGate.countDown() }
    }

    @Test fun onStopDuringProcessCreationReturnsBeforeLaunchCompletes() = runBlocking {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val exited = CountDownLatch(1)
        try {
            fixture({
                entered.countDown(); gate.await()
                FakeProcess { _, _ -> }.also { process ->
                    Thread { process.ended.await(); exited.countDown() }.start()
                }
            }) { session ->
                val request = session.beginRequest()
                supervisorScope {
                    val starting = async { session.start(request, "alice", "en-gb") }
                    withContext(Dispatchers.IO) { assertTrue(entered.await(1, TimeUnit.SECONDS)) }
                    session.requestCancel(request)
                    try { withTimeout(500) { starting.await() }; fail("Expected cancellation") }
                    catch (_: IOException) {}
                    session.finishRequest(request)
                    gate.countDown()
                    withContext(Dispatchers.IO) { assertTrue(exited.await(1, TimeUnit.SECONDS)) }
                }
            }
        } finally { gate.countDown() }
    }

    @Test fun staleStartupTimerCannotRetireSuccessfulWorker() = runBlocking {
        val timers = ManualDeadlines()
        val process = FakeProcess { p, line -> p.success(line.split(' ')[1]) }
        fixture({ process }, scheduler = timers) { session ->
            val request = session.beginRequest()
            session.start(request, "alice", "en-gb")
            timers.tasks.first().run()
            assertTrue(process.isAlive)
            session.speak(request, "Still ready.", 1f) {}
            session.finishRequest(request)
        }
    }

    @Test fun pitchIsPerCommandAndDoesNotRestartWorker() = runBlocking {
        var starts = 0
        val commands = mutableListOf<String>()
        fixture({ starts++; FakeProcess { p, line ->
            commands += line
            p.success(line.split(' ')[1])
        } }) { session ->
            for (pitch in listOf(0.76f, 1.01f, 1.24f, 1f)) {
                val request = session.beginRequest()
                session.start(request, "heart", "en-us")
                session.speak(request, "Hello.", 1.25f, pitch = pitch) {}
                session.finishRequest(request)
            }
            assertEquals(1, starts)
            assertEquals(listOf("0.76", "1.01", "1.24", "1.0"), commands.map { it.split(' ')[3] })
            assertTrue(commands.all { it.split(' ')[2] == "1.250" })
        }
    }

    @Test fun consecutiveSentencesReuseWorkerAndDoNotLoseTerminalFrames() = runBlocking {
        var starts = 0
        fixture({ starts++; FakeProcess { p, line -> p.success(line.split(' ')[1]) } }) { session ->
            repeat(3) {
                val request = session.beginRequest()
                session.start(request, "heart", "en-us")
                var samples = 0
                repeat(2) { session.speak(request, "Hello.", 1f) { samples += it.samples.size } }
                assertEquals(4, samples)
                session.finishRequest(request)
            }
            assertEquals(1, starts)
        }
    }

    @Test fun consecutiveRequestsKeepLowPriorityWorker() = runBlocking {
        val priorities = mutableListOf<String?>()
        fixture({ FakeProcess { p, line -> p.success(line.split(' ')[1]) } },
            onBuilder = { priorities += it.environment()["NNOPT_QCOM_PRIORITY"] }) { session ->
            repeat(3) {
                val request = session.beginRequest()
                session.start(request, "heart", "en-us")
                session.speak(request, "Hello.", 1f) {}
                session.finishRequest(request)
            }
            assertEquals(listOf("low"), priorities)
        }
    }

    @Test fun debugNativeTimingIsAttributedToTheActiveCommand() = runBlocking {
        fixture({ FakeProcess { process, line ->
            val id = line.split(' ')[1]
            process.event("KOKORO_PCM_BEGIN $id 2 24000")
            process.audio.put(byteArrayOf(100, 0, -100, -1))
            process.event("KOKORO_TIMING $id 1000000 2000000 3000000 2")
            process.event("KOKORO_UTT_END $id OK")
        } }) { session ->
            val request = session.beginRequest()
            val timing = KokoroSession.DebugTiming()
            session.start(request, "heart", "en-us")
            session.speak(request, "Hello.", 1f, timing) {}
            assertEquals(1_000_000L, timing.phonemizeNs.get())
            assertEquals(2_000_000L, timing.inferenceNs.get())
            assertEquals(3_000_000L, timing.nativeWriteNs.get())
            assertEquals(2L, timing.nativeSamples.get())
            assertTrue(timing.pcmReadNs.get() >= 0)
            session.finishRequest(request)
        }
    }

    @Test fun debugStagesDoNotChangeProtocolOrGpuPriority() = runBlocking {
        fixture({ FakeProcess { process, line ->
            val id = line.split(' ')[1]
            process.event("KOKORO_STAGE command=$id nativePid=100 monoMs=20 bootMs=20 bert_begin")
            process.event("KOKORO_STAGE command=$id nativePid=100 monoMs=21 bootMs=21 bert_end")
            process.success(id)
        } }, diagnostics = true, onBuilder = { builder ->
            assertEquals("1", builder.environment()["NNOPT_DIAGNOSTICS"])
            assertEquals("low", builder.environment()["NNOPT_QCOM_PRIORITY"])
            assertEquals("0", builder.environment()["NNOPT_RECORD"])
        }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            var samples = 0
            session.speak(request, "Test.", 1f) { samples += it.samples.size }
            assertEquals(2, samples)
            session.finishRequest(request)
        }
    }

    @Test fun completedSynthesisDeadlineCannotRetireReusedWorker() = runBlocking {
        val scheduler = ManualDeadlines()
        val process = FakeProcess { p, line -> p.success(line.split(' ')[1]) }
        fixture({ process }, scheduler = scheduler) { session ->
            val first = session.beginRequest()
            session.start(first, "heart", "en-us")
            session.speak(first, "First.", 1f) {}
            val oldDeadline = scheduler.tasks.last()
            session.finishRequest(first)
            val next = session.beginRequest()
            session.start(next, "heart", "en-us")
            oldDeadline.run() // Simulate a cancelled timer delivered late.
            assertTrue(process.isAlive)
            session.speak(next, "Second.", 1f) {}
            session.finishRequest(next)
        }
    }

    @Test fun delayedOldWatchdogCannotKillNewRequest() = runBlocking {
        val scheduler = ManualDeadlines()
        val process = FakeProcess { p, line -> if (line.startsWith("SAY")) p.success(line.split(' ')[1]) }
        fixture({ process }, scheduler = scheduler) { session ->
            val old = session.beginRequest()
            session.start(old, "heart", "en-us")
            session.requestCancel(old)
            session.finishRequest(old)
            val replacement = session.beginRequest()
            session.start(replacement, "heart", "en-us")
            scheduler.tasks.forEach { it.run() }
            assertTrue(process.isAlive)
            session.speak(replacement, "Still speaking.", 1f) {}
            session.finishRequest(replacement)
        }
    }

    @Test fun partialPcmIsCoveredByDeadline() = runBlocking {
        lateinit var process: FakeProcess
        fixture({ FakeProcess { p, line -> p.event("KOKORO_PCM_BEGIN ${line.split(' ')[1]} 20 24000"); p.audio.put(byteArrayOf(0, 0)) }.also { process = it } }, timeout = 1000) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            try { session.speak(request, "Stalled.", 1f, timeoutMs = 80) {}; fail("Expected timeout") }
            catch (_: KokoroSession.InferenceDeadlineException) { /* independent timer retires blocked readFully */ }
            assertTrue(process.ended.await(1, TimeUnit.SECONDS))
            session.finishRequest(request)
        }
    }

    @Test fun stopDoesNotWaitBehindBlockedWriter() = runBlocking {
        val entered = CountDownLatch(1)
        lateinit var process: FakeProcess
        fixture({ FakeProcess { _, _ -> entered.countDown(); CountDownLatch(1).await() }.also { process = it } }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            supervisorScope {
                val speaking = async { session.speak(request, "Blocked input.", 1f) {} }
                withContext(Dispatchers.IO) { assertTrue(entered.await(1, TimeUnit.SECONDS)) }
                val before = System.nanoTime()
                session.requestCancel(request)
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before) < 100)
                try { speaking.await(); fail("Expected retired worker") } catch (_: IOException) {}
            }
            assertTrue(process.ended.await(1, TimeUnit.SECONDS))
            session.finishRequest(request)
        }
    }

    @Test fun exitBetweenReadyAndSubmissionIsRemembered() = runBlocking {
        val process = FakeProcess { _, _ -> }
        fixture({ process }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            process.destroy()
            withTimeout(500) {
                try { session.speak(request, "Hello.", 1f) {}; fail("Expected closed worker") }
                catch (_: IOException) {}
            }
            session.finishRequest(request)
        }
    }

    @Test fun nonFiniteBeforeAudioStartsOneCleanCompatibilityWorkerAndDeliversOnce() = runBlocking {
        val profiles = mutableListOf<String>()
        val workers = mutableListOf<FakeProcess>()
        fixture(factory = {
            if (workers.isNotEmpty()) assertFalse(workers.last().isAlive)
            val precise = profiles.last() == "precise"
            FakeProcess { worker, line ->
                val id = line.split(' ')[1]
                if (precise) worker.success(id) else worker.event("KOKORO_UTT_END $id NONFINITE")
            }.also { workers.add(it) }
        }, onBuilder = { builder ->
            profiles.add(builder.environment().getValue("NNOPT_GENERATOR_PROFILE"))
            assertEquals("off", builder.environment()["NNOPT_GENERATOR_PROBE"])
        }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            var deliveries = 0
            session.speakWithRecovery(request, "heart", "en-us", "Hello.", 1f, null, 1000, 1f) { deliveries++ }
            assertEquals(listOf("standard", "precise"), profiles)
            assertEquals(1, deliveries)
            assertTrue(request.recovered)
            session.finishRequest(request)
        }
    }

    @Test fun partialAudioReferenceErrorsSetupAndPreciseNonFiniteDoNotRetry() = runBlocking {
        for (condition in listOf("partial", "priorChunk", "generic", "setup", "precise", "secondAttempt")) {
            var launches = 0
            var commands = 0
            fixture(factory = {
                launches++
                FakeProcess { w, line ->
                    val id = line.split(' ')[1]
                    commands++
                    if (condition == "priorChunk" && commands == 1) w.success(id)
                    else {
                        if (condition == "partial") {
                            w.event("KOKORO_PCM_BEGIN $id 1 24000")
                            w.audio.put(byteArrayOf(100,0))
                        }
                        w.event("KOKORO_UTT_END $id " + if (condition == "generic") "ERROR" else "NONFINITE")
                    }
                }
            }) { session ->
                val request = session.beginRequest(profile = if (condition == "precise") GeneratorProfile.COMPATIBLE
                    else GeneratorProfile.STANDARD, deviceTest = condition == "setup")
                if (condition == "generic") request.optimizedReading = false
                session.start(request, "heart", "en-us")
                var audio = 0
                suspend fun read() = session.speakWithRecovery(request, "heart", "en-us", "Test.", 1f,
                    null, 1000, 1f) { audio++ }
                if (condition == "priorChunk") read()
                try { read(); fail("Expected failure: $condition") } catch (_: IOException) {}
                assertEquals(condition, if (condition == "secondAttempt") 2 else 1, launches)
                assertEquals(condition, if (condition in setOf("partial", "priorChunk")) 1 else 0, audio)
                assertFalse(request.recovered)
                session.finishRequest(request)
            }
        }
    }

    @Test fun optimizedNativeFailureRetriesOnceWithoutTilesBeforeAnyAudio() = runBlocking {
        val options = mutableListOf<String>()
        fixture(factory = {
            val optimize = options.last() == "1"
            FakeProcess { worker, line ->
                val id = line.split(' ')[1]
                if (optimize) worker.event("KOKORO_UTT_END $id ERROR") else worker.success(id)
            }
        }, onBuilder = { options.add(it.environment().getValue("NNOPT_OPTIMIZE")) }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            var deliveries = 0
            session.speakWithRecovery(request, "heart", "en-us", "Hello.", 1f, null, 1000, 1.48f) { deliveries++ }
            assertEquals(listOf("1", "0"), options)
            assertEquals(1, deliveries)
            assertTrue(request.retried)
            assertFalse(request.recovered)
            session.finishRequest(request)
        }
    }

    @Test fun fixtureMeasurementsNeverCarryOverToOrdinaryReading() = runBlocking {
        val probes = mutableListOf<String>()
        fixture(factory = { FakeProcess { p, msg -> p.success(msg.split(' ')[1]) } },
            onBuilder = { probes.add(it.environment().getValue("NNOPT_GENERATOR_PROBE")) }) { session ->
            val test = session.beginRequest(deviceTest = true)
            test.measureFixture = true
            session.start(test, "heart", "en-us")
            session.finishRequest(test)
            assertTrue(session.awaitTestRetirement())
            val normal = session.beginRequest()
            session.start(normal, "heart", "en-us")
            assertEquals(listOf("heart1", "off"), probes)
            session.finishRequest(normal)
        }
    }

    @Test fun partialAudioFollowedByNativeErrorIsNotSuccess() = runBlocking {
        fixture({ FakeProcess { p, line ->
            val id = line.split(' ')[1]
            p.event("KOKORO_PCM_BEGIN $id 1 24000"); p.audio.put(byteArrayOf(10, 0))
            p.event("ERROR: Synthesis failed rc=-1 samples=0 (main.cpp:509)")
            p.event("KOKORO_UTT_END $id ERROR")
        } }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            try { session.speak(request, "Hello.", 1f) {}; fail("Expected inference error") }
            catch (error: IOException) {
                assertTrue(error.message!!.contains("Synthesis failed rc=-1"))
                assertTrue(error.message!!.contains("samples=1"))
            }
            session.finishRequest(request)
        }
    }

    @Test fun cooperativeCancellationKeepsWarmWorkerForNextSentence() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var starts = 0
        var says = 0
        fixture({ starts++; FakeProcess { p, line ->
            val id = line.split(' ')[1]
            if (line.startsWith("CANCEL")) p.event("KOKORO_UTT_END $id CANCELLED")
            else if (++says == 1) started.complete(Unit)
            else p.success(id)
        } }) { session ->
            val old = session.beginRequest()
            session.start(old, "heart", "en-us")
            coroutineScope {
                val speaking = async { session.speak(old, "Cancel me.", 1f) {} }
                started.await()
                session.requestCancel(old)
                speaking.await()
            }
            session.finishRequest(old)
            val next = session.beginRequest()
            session.start(next, "heart", "en-us")
            session.speak(next, "Replacement.", 1f) {}
            session.finishRequest(next)
            assertEquals(1, starts)
        }
    }

    @Test fun cancellationBeforeStartupLaunchesNothing() = runBlocking {
        var starts = 0
        fixture({ starts++; FakeProcess { _, _ -> } }) { session ->
            val request = session.beginRequest()
            session.requestCancel(request)
            session.start(request, "heart", "en-us")
            session.speak(request, "Cancelled.", 1f) { fail("Unexpected audio") }
            session.finishRequest(request)
            assertEquals(0, starts)
        }
    }

    @Test fun voiceChangeWaitsForPreviousWorkerExit() = runBlocking {
        var previous: FakeProcess? = null
        var starts = 0
        fixture({
            previous?.let { assertFalse("Workers must not overlap", it.isAlive) }
            starts++
            FakeProcess { p, line -> p.success(line.split(' ')[1]) }.also { previous = it }
        }) { session ->
            for (voice in listOf("heart", "bella", "heart")) {
                val request = session.beginRequest()
                session.start(request, voice, "en-us")
                session.speak(request, "Voice change.", 1f) {}
                session.finishRequest(request)
            }
            assertEquals(3, starts)
        }
    }

    @Test fun blockedPipeCloseCannotDelayReplacementAfterWorkerExit() = runBlocking {
        val closeGate = CountDownLatch(1)
        var starts = 0
        try {
            fixture({
                starts++
                FakeProcess(closeGate = if (starts == 1) closeGate else null) { p, line ->
                    p.success(line.split(' ')[1])
                }
            }, retirementTimeout = 500) { session ->
                val first = session.beginRequest()
                session.start(first, "heart", "en-us")
                session.speak(first, "First.", 1f) {}
                session.finishRequest(first)
                val second = session.beginRequest()
                withTimeout(1000) { session.start(second, "bella", "en-us") }
                session.speak(second, "Second.", 1f) {}
                session.finishRequest(second)
                assertEquals(2, starts)
            }
        } finally { closeGate.countDown() }
    }

    @Test fun destroyBlockedAfterExitCannotPreventReplacement() = runBlocking {
        val destroyGate = CountDownLatch(1)
        var starts = 0
        var previous: FakeProcess? = null
        try {
            fixture({
                previous?.let { assertFalse("Workers must not overlap", it.isAlive) }
                starts++
                FakeProcess(destroyGate = if (starts == 1) destroyGate else null) { p, line ->
                    p.success(line.split(' ')[1])
                }.also { previous = it }
            }, retirementTimeout = 500) { session ->
                val first = session.beginRequest()
                session.start(first, "heart", "en-us")
                session.speak(first, "Large request completed.", 1f) {}
                session.finishRequest(first)
                val second = session.beginRequest()
                withTimeout(1500) { session.start(second, "bella", "en-us") }
                session.speak(second, "Replacement works.", 1f) {}
                session.finishRequest(second)
                assertEquals(2, starts)
            }
        } finally { destroyGate.countDown() }
    }

    @Test fun failedRetirementDoesNotPoisonSessionAfterWorkerEventuallyExits() = runBlocking {
        var starts = 0
        lateinit var old: FakeProcess
        fixture({
            if (starts > 0) assertFalse("Workers must not overlap", old.isAlive)
            starts++
            FakeProcess(failDestroy = starts == 1) { p, line ->
                p.success(line.split(' ')[1])
            }.also { if (starts == 1) old = it }
        }, retirementTimeout = 5000) { session ->
            val first = session.beginRequest()
            session.start(first, "heart", "en-us")
            session.finishRequest(first)
            val blocked = session.beginRequest()
            try {
                session.start(blocked, "bella", "en-us")
                fail("A live old worker must block replacement")
            } catch (_: IOException) {
                assertTrue(old.isAlive)
                assertEquals(1, starts)
            } finally {
                session.finishRequest(blocked)
            }
            old.exitNow() // Delayed OS/driver cleanup, after retirement already failed.
            val recovered = session.beginRequest()
            session.start(recovered, "heart", "en-us")
            session.speak(recovered, "Well!", 1f) {}
            session.finishRequest(recovered)
            assertEquals(2, starts)
        }
    }

    @Test fun forceKillDoesNotWaitForBlockedGracefulDestroy() = runBlocking {
        val destroyGate = CountDownLatch(1)
        var starts = 0
        lateinit var old: FakeProcess
        try {
            fixture({
                if (starts > 0) assertFalse("Workers must not overlap", old.isAlive)
                starts++
                FakeProcess(
                    refuseExit = starts == 1,
                    destroyGate = if (starts == 1) destroyGate else null,
                    forceExit = starts == 1,
                ) { p, line -> p.success(line.split(' ')[1]) }
                    .also { if (starts == 1) old = it }
            }, retirementTimeout = 2500) { session ->
                val first = session.beginRequest()
                session.start(first, "heart", "en-us")
                session.finishRequest(first)
                val second = session.beginRequest()
                withTimeout(3500) { session.start(second, "bella", "en-us") }
                session.speak(second, "Still works.", 1f) {}
                session.finishRequest(second)
                assertEquals(2, starts)
            }
        } finally { destroyGate.countDown() }
    }

    @Test fun unresponsiveWorkerRetirementHasDeadlineAndNeverOverlaps() = runBlocking {
        var starts = 0
        val old = FakeProcess(refuseExit = true) { p, line -> p.success(line.split(' ')[1]) }
        try {
            fixture({
                starts++
                old
            }, retirementTimeout = 80) { session ->
                val first = session.beginRequest()
                session.start(first, "heart", "en-us")
                session.finishRequest(first)
                val second = session.beginRequest()
                try { session.start(second, "bella", "en-us"); fail("Expected retirement timeout") }
                catch (error: IOException) { assertTrue(error.message!!.contains("did not retire")) }
                session.finishRequest(second)
                assertEquals(1, starts)
            }
        } finally { old.exitNow() }
    }

    @Test fun recreationWaitsForExitAcrossBothHostsAndPreload() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-rebind").toFile()
        val voice = namedVoice("af_heart")
        try {
            File(dir, "libkokoro.so").createNewFile()
            File(dir, "libkokoro_service.so").createNewFile()
            for (mode in KokoroWorkerMode.entries) {
                val old = FakeProcess(refuseExit = true) { _, _ -> }
                val launched = CountDownLatch(1)
                fun launch(builder: ProcessBuilder): Process {
                    launched.countDown()
                    assertFalse("Launched ${builder.command()[0]} before confirmed exit", old.isAlive)
                    return FakeProcess { p, line -> p.success(line.split(' ')[1]) }
                }
                val first = KokoroSession(dir.path, dir, { old }, serviceProcessFactory = { old })
                val next = KokoroSession(dir.path, dir, ::launch, serviceProcessFactory = ::launch)
                try {
                    first.preload(mode, GeneratorProfile.STANDARD, voice)
                    first.close()
                    val other = KokoroWorkerMode.entries.first { it != mode }
                    val start = async(start = CoroutineStart.UNDISPATCHED) {
                        if (mode == KokoroWorkerMode.EXECUTABLE) next.preload(other, GeneratorProfile.STANDARD, voice)
                        val req = next.beginRequest(other)
                        next.start(req, voice.localPath, voice.phonemizerVoice)
                        next.speak(req, "Hello.", 1f) {}
                        next.finishRequest(req)
                    }
                    assertFalse(launched.await(100, TimeUnit.MILLISECONDS))
                    old.exitNow()
                    withTimeout(2000) { start.await() }
                    assertEquals(0L, launched.count)
                } finally {
                    if (old.isAlive) old.exitNow()
                    first.close()
                    next.close()
                }
            }
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun abandonedSessionKeepsReservationUntilLateFactoryReturnsAndChildExits() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-late-factory").toFile()
        File(dir, "libkokoro.so").createNewFile()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val nextLaunch = CountDownLatch(1)
        val old = FakeProcess(refuseExit = true) { _, _ -> }
        val a = KokoroSession(dir.path, dir, {
            entered.countDown()
            // Model a launch that cannot be interrupted by shutdownNow.
            while (true) try { unblock.await(); break } catch (_: InterruptedException) {}
            returned.countDown()
            old
        })
        val b = KokoroSession(dir.path, dir, {
            nextLaunch.countDown()
            assertFalse(old.isAlive)
            FakeProcess { _, _ -> }
        })
        try {
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { a.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, namedVoice("af_heart")) }
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            a.close()
            assertTrue(first.await().isFailure)
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                b.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, namedVoice("af_alloy"))
            }
            assertFalse(nextLaunch.await(100, TimeUnit.MILLISECONDS))
            unblock.countDown()
            assertTrue(returned.await(2, TimeUnit.SECONDS))
            assertFalse(nextLaunch.await(100, TimeUnit.MILLISECONDS))
            old.exitNow()
            withTimeout(2000) { second.await() }
            assertEquals(0L, nextLaunch.count)
        } finally {
            unblock.countDown()
            if (old.isAlive) old.exitNow()
            a.close()
            b.close()
            dir.deleteRecursively()
        }
    }

    @Test fun crossSessionTimeoutAndCancelledWaitCannotFreeAnotherOwner() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-owner").toFile()
        File(dir, "libkokoro.so").createNewFile()
        val owner = FakeProcess(refuseExit = true) { _, _ -> }
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val a = KokoroSession(dir.path, dir, { owner })
        val b = KokoroSession(dir.path, dir, {
            starts.incrementAndGet()
            FakeProcess { _, _ -> }
        }, retirementTimeoutMs = 120)
        val v = namedVoice("af_heart")
        try {
            a.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, v)
            a.close()
            val cancel = b.beginRequest()
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { b.start(cancel, v.localPath, v.phonemizerVoice) }
            }
            b.requestCancel(cancel)
            withTimeout(1000) { waiting.await() }
            b.finishRequest(cancel)
            val r = b.beginRequest()
            val failure = runCatching { startAfterAbortedStartup(b, r) }.exceptionOrNull()
            assertTrue(failure is IOException && "did not retire" in failure.message.orEmpty())
            assertEquals(0, starts.get())
            b.finishRequest(r)
            owner.exitNow()
            val retry = b.beginRequest()
            withTimeout(2000) { b.start(retry, v.localPath, v.phonemizerVoice) }
            b.finishRequest(retry)
            assertEquals(1, starts.get())
        } finally {
            if (owner.isAlive) owner.exitNow()
            a.close()
            b.close()
            dir.deleteRecursively()
        }
    }

    @Test fun pressureIsConsumedOnceAtTheEndOfTheEntireRequest() = runBlocking {
        val spawned = CopyOnWriteArrayList<FakeProcess>()
        fixture({ FakeProcess { p, line -> p.success(line.split(' ')[1]) }.also { spawned.add(it) } }) { session ->
            val r = session.beginRequest()
            session.start(r, "heart", "en-us")
            repeat(2) {
                session.releaseIdleWorker("test pressure")
                session.speak(r, "Still reading.", 1f) {}
                assertTrue(spawned.single().isAlive)
            }
            session.finishRequest(r)
            assertTrue(spawned.single().ended.await(1, TimeUnit.SECONDS))
            repeat(2) {
                val next = session.beginRequest()
                session.start(next, "heart", "en-us")
                session.finishRequest(next)
            }
            assertEquals(2, spawned.size)
            assertTrue(spawned.last().isAlive)
            session.releaseIdleWorker("idle pressure")
            assertTrue(spawned.last().ended.await(1, TimeUnit.SECONDS))
        }
    }

    @Test fun hiddenActivityIsNotALowMemorySignal() {
        for (level in listOf(0, 5, 20)) assertFalse(isWorkerMemoryPressure(level))
        for (level in listOf(10, 15, 40, 60, 80)) assertTrue(isWorkerMemoryPressure(level))
    }

    @Test fun idleWorkerReleasesNativeMemory() = runBlocking {
        var starts = 0
        lateinit var process: FakeProcess
        fixture({
            starts++
            FakeProcess { p, line -> p.success(line.split(' ')[1]) }.also { process = it }
        }, idleTimeout = 50) { session ->
            val first = session.beginRequest()
            session.start(first, "heart", "en-us")
            session.finishRequest(first)
            assertTrue(process.ended.await(1, TimeUnit.SECONDS))
            val second = session.beginRequest()
            session.start(second, "heart", "en-us")
            session.speak(second, "Still works.", 1f) {}
            session.finishRequest(second)
            assertEquals(2, starts)
        }
    }
    @Test fun bothHostsIsolateSetupAndEnableOptimizationsForReading() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-setup-isolation").toFile()
        val launches = mutableListOf<Pair<String, String>>()
        fun spawn(builder: ProcessBuilder): Process {
            launches.add(File(builder.command().first()).name to builder.environment().getValue("NNOPT_OPTIMIZE"))
            assertFalse(builder.environment().containsKey("NNOPT_DIAGNOSTICS"))
            return FakeProcess { p, msg -> p.success(msg.split(' ')[1]) }
        }
        try {
            for (mode in KokoroWorkerMode.entries) {
                val suffix = if (mode == KokoroWorkerMode.EXECUTABLE) ".so" else "_service.so"
                val normal = "libkokoro$suffix"
                File(dir, normal).writeText("fixture")
                launches.clear()
                val session = KokoroSession(dir.path, dir, processFactory = ::spawn, serviceProcessFactory = ::spawn)
                try {
                    for (kind in listOf("fixture", "reading")) {
                        val request = session.beginRequest(mode, profile = GeneratorProfile.COMPATIBLE,
                            deviceTest = kind != "reading")
                        request.measureFixture = request.deviceTest
                        session.start(request, "heart", "en-us")
                        session.speak(request, "test", 1f) {}
                        session.finishRequest(request)
                        if (request.deviceTest) assertTrue(session.awaitTestRetirement())
                    }
                    assertEquals(listOf(normal to "0", normal to "1"), launches)
                } finally { session.close() }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun serviceModeUsesOnlyServiceFactoryAndRetiresBeforeModeChange() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-mode-test").toFile()
        File(dir, "libkokoro.so").writeText("fixture")
        File(dir, "libkokoro_service.so").writeText("fixture")
        var executableStarts = 0
        var serviceStarts = 0
        lateinit var service: FakeProcess
        val session = KokoroSession(dir.path, dir, processFactory = {
            assertFalse(service.isAlive)
            executableStarts++
            FakeProcess { p, line -> p.success(line.split(' ')[1]) }
        }, serviceProcessFactory = {
            serviceStarts++
            FakeProcess { p, line -> p.success(line.split(' ')[1]) }.also { service = it }
        })
        try {
            repeat(2) {
                val request = session.beginRequest(KokoroWorkerMode.ANDROID_SERVICE)
                session.start(request, "voice.bin", "en-us")
                session.speak(request, "test", 1f) {}
                session.finishRequest(request)
            }
            assertEquals(1, serviceStarts)
            assertEquals(0, executableStarts)
            val request = session.beginRequest(KokoroWorkerMode.EXECUTABLE)
            session.start(request, "voice.bin", "en-us")
            session.speak(request, "test", 1f) {}
            session.finishRequest(request)
            assertEquals(1, executableStarts)
        } finally { session.close(); dir.deleteRecursively() }
    }

    @Test fun serviceLaunchFailureDoesNotSilentlyFallBackToExecutable() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-mode-failure").toFile()
        File(dir, "libkokoro_service.so").writeText("fixture")
        var executableStarts = 0
        val session = KokoroSession(dir.path, dir, processFactory = {
            executableStarts++
            FakeProcess { _, _ -> }
        }, serviceProcessFactory = { throw IOException("Service unavailable") })
        try {
            val request = session.beginRequest(KokoroWorkerMode.ANDROID_SERVICE)
            try { session.start(request, "voice.bin", "en-us"); fail("Expected startup failure") }
            catch (expected: IOException) { assertTrue(expected.message!!.contains("Service unavailable")) }
            session.finishRequest(request)
            assertEquals(0, executableStarts)
        } finally { session.close(); dir.deleteRecursively() }
    }

    @Test fun fallbackRequiresConfirmedWorkerRetirement() = runBlocking {
        fixture({ FakeProcess { _, _ -> } }) { session ->
            val request = session.beginRequest()
            session.start(request, "heart", "en-us")
            assertFalse(session.awaitTestRetirement())
            session.failRequest(request)
            assertTrue(session.awaitTestRetirement())
            session.finishRequest(request)
        }
    }


    private fun namedVoice(id: String) = KokoroVoices.all.single { it.id == id }

    @Test fun preloadedWorkerReadsEveryManifestVoiceOnBothHostsAndProfiles() = runBlocking {
        val dir = Files.createTempDirectory("kokoro-sayv").toFile()
        File(dir, "libkokoro.so").writeText("fixture")
        File(dir, "libkokoro_service.so").writeText("fixture")
        try {
            for (mode in KokoroWorkerMode.entries) for (profile in GeneratorProfile.entries) {
                val frames = LinkedBlockingQueue<String>()
                val launches = mutableListOf<String>()
                fun spawn(builder: ProcessBuilder): Process {
                    launches.add(File(builder.command().first()).name)
                    assertEquals("1", builder.environment()["NNOPT_OPTIMIZE"])
                    assertEquals(profile.id, builder.environment()["NNOPT_GENERATOR_PROFILE"])
                    assertEquals("off", builder.environment()["NNOPT_GENERATOR_PROBE"])
                    assertFalse(builder.environment().containsKey("NNOPT_DIAGNOSTICS"))
                    return FakeProcess { p, line ->
                        frames.add(line)
                        p.success(line.split(' ')[1])
                    }
                }
                val session = KokoroSession(dir.path, dir, processFactory = ::spawn, serviceProcessFactory = ::spawn)
                try {
                    session.preload(mode, profile, namedVoice("af_heart"))
                    assertTrue(frames.isEmpty())
                    assertEquals(1, launches.size)
                    for (v in KokoroVoices.all.reversed() + namedVoice("af_heart")) {
                        val req = session.beginRequest(mode, profile = profile)
                        session.start(req, v.localPath, v.phonemizerVoice)
                        session.speak(req, "Hello\nWorld", 1f, pitch = 1.15f) {}
                        session.finishRequest(req)
                        val fields = frames.remove().split(' ')
                        assertEquals("SAYV", fields[0])
                        assertEquals(listOf("1.000", "1.15", v.id, v.phonemizerVoice, "Hello", "World"), fields.drop(2))
                    }
                    val lib = if (mode == KokoroWorkerMode.EXECUTABLE) "libkokoro.so" else "libkokoro_service.so"
                    assertEquals(listOf(lib), launches)
                } finally { session.close() }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun requestWithDifferentVoiceJoinsPreloadWithoutLaunchingAgain() = runBlocking {
        val process = FakeProcess(announceReady = false) { p, line ->
            assertTrue(line.endsWith(" bf_alice en-gb Hello."))
            p.success(line.split(' ')[1])
        }
        val launched = CompletableDeferred<Unit>()
        var count = 0
        fixture({ count++; launched.complete(Unit); process }) { session ->
            val preload = async { session.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, namedVoice("af_heart")) }
            withTimeout(2000) { launched.await() }
            val req = session.beginRequest()
            val alice = namedVoice("bf_alice")
            val joining = async(start = CoroutineStart.UNDISPATCHED) {
                session.start(req, alice.localPath, alice.phonemizerVoice)
            }
            assertFalse(joining.isCompleted)
            process.event("ready. protocol=3 sayv=1")
            withTimeout(2000) { preload.await(); joining.await() }
            session.speak(req, "Hello.", 1f) {}
            session.finishRequest(req)
            assertEquals(1, count)
        }
    }

    @Test fun discoveryShutdownInterruptsPreloadWhileWaitingForNativeReadiness() = runBlocking {
        val process = FakeProcess(announceReady = false) { _, _ -> fail("unexpected synthesis") }
        val launched = CompletableDeferred<Unit>()
        fixture({ launched.complete(Unit); process }) { session ->
            val loading = async {
                runCatching { session.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, namedVoice("af_heart")) }
            }
            withTimeout(2000) { launched.await() }
            session.close()
            assertTrue(withTimeout(2000) { loading.await() }.isFailure)
            assertTrue(process.ended.await(2, TimeUnit.SECONDS))
        }
    }

    @Test fun failedPreloadCanBeRetriedByRealRequestAndLatePreloadSkipsIt() = runBlocking {
        var count = 0
        val voice = namedVoice("af_bella")
        fixture({
            if (++count == 1) throw IOException("simulated failure")
            FakeProcess { p, line -> p.success(line.split(' ')[1]) }
        }) { session ->
            assertTrue(runCatching {
                session.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, voice)
            }.isFailure)
            val req = session.beginRequest()
            session.preload(req.mode, req.profile, voice)
            assertEquals(1, count)
            session.start(req, voice.localPath, voice.phonemizerVoice)
            session.speak(req, "Hello.", 1f) {}
            session.finishRequest(req)
            assertEquals(2, count)
        }
    }

    @Test fun preloadedVoiceCannotLeakIntoCalibrationOrAChangedProfile() = runBlocking {
        val launched = mutableListOf<ProcessBuilder>()
        val frames = LinkedBlockingQueue<String>()
        val voice = namedVoice("af_heart")
        fixture({ FakeProcess { p, line -> frames.add(line); p.success(line.split(' ')[1]) } },
            onBuilder = { launched.add(it) }) { session ->
            session.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, voice)
            for (test in listOf(false,true)) {
                val req = session.beginRequest(profile = GeneratorProfile.COMPATIBLE, deviceTest = test)
                req.measureFixture = test
                session.start(req, voice.localPath, voice.phonemizerVoice)
                session.speak(req, HeartFixture.text, 1f) {}
                assertEquals(if (test) "SAY" else "SAYV", frames.remove().substringBefore(' '))
                session.finishRequest(req)
            }
            assertEquals(listOf("standard","precise","precise"), launched.map { it.environment()["NNOPT_GENERATOR_PROFILE"] })
            assertEquals(listOf("off","off","heart1"), launched.map { it.environment()["NNOPT_GENERATOR_PROBE"] })
        }
    }

    @Test fun unusedPreloadRetiresAndFilesOrMissingCapabilitiesCannotBeReusedSilently() = runBlocking {
        val voice = namedVoice("af_heart")
        val p = FakeProcess { _, _ -> fail() }
        fixture({ p }, idleTimeout = 50) { session ->
            session.preload(KokoroWorkerMode.EXECUTABLE, GeneratorProfile.STANDARD, voice)
            assertTrue(p.ended.await(2, TimeUnit.SECONDS))
        }
        val old = FakeProcess(announceReady = false) { _, _ -> fail() }
        old.event("ready. protocol=3 build=old")
        fixture({ old }) { session ->
            val req = session.beginRequest()
            assertTrue(runCatching { session.start(req, voice.localPath, voice.phonemizerVoice) }.exceptionOrNull() is IOException)
            assertTrue(old.ended.await(2, TimeUnit.SECONDS))
            session.finishRequest(req)
        }
        assertTrue(runCatching {
            KokoroProtocol.say(1, 1f, "Hello", voice = voice.copy(id = "../bad"))
        }.isFailure)
    }
    @Test fun energyPreferenceIsScopedToOneRequestOnAWarmWorker() = runBlocking {
        var starts = 0
        val frames = LinkedBlockingQueue<String>()
        fixture({
            starts++
            FakeProcess(announceReady = false) { p, line ->
                frames.add(line)
                val fields = line.split(' ')
                p.success(fields[1], if (fields[0] == "SAYVE") " ${fields[4]}" else "")
            }.also { it.event("ready. protocol=3 sayv=1 energy=2") }
        }) { session ->
            val voice = namedVoice("af_heart")
            for (code in listOf(2, null, 1, 0)) {
                val req = session.beginRequest()
                if (code != null) req.energy = EnergyPreference.entries[code]
                session.start(req, voice.localPath, voice.phonemizerVoice)
                repeat(2) {
                    session.speak(req, "Hello", 1f) {}
                    assertEquals(req.energy, req.appliedEnergy)
                    val fields = frames.remove().split(' ')
                    assertEquals(if (code == 2 || code == 1) "SAYVE" else "SAYV", fields[0])
                    if (code == 2 || code == 1) assertEquals(code.toString(), fields[4])
                    assertEquals(listOf("af_heart", "en-us", "Hello"), fields.takeLast(3))
                }
                session.finishRequest(req)
            }
            assertEquals(1, starts)
        }
    }

    @Test fun oldWorkerStillReceivesCompatibleCommands() = runBlocking {
        val frames = LinkedBlockingQueue<String>()
        fixture({ FakeProcess { p, line -> frames.add(line); p.success(line.split(' ')[1]) } }) { session ->
            val req = session.beginRequest()
            req.energy = EnergyPreference.LOW
            session.start(req, "heart", "en-us")
            session.speak(req, "Hello", 1f) {}
            assertEquals(EnergyPreference.HIGH, req.appliedEnergy)
            assertEquals("SAY", frames.remove().substringBefore(' '))
            session.finishRequest(req)
        }
    }

    @Test fun phonemeMarksAreScopedToOneRequestAndASupportingWorker() = runBlocking {
        for ((ready, marked) in listOf("ready. protocol=3 sayv=1 marks=1" to "SAYM", "ready. protocol=3 sayv=1" to "SAY")) {
            val frames = LinkedBlockingQueue<String>()
            fixture({
                FakeProcess(announceReady = false) { p, line -> frames.add(line); p.success(line.split(' ')[1]) }
                    .also { it.event(ready) }
            }) { session ->
                for (marks in listOf(false, true, false)) {
                    val req = session.beginRequest()
                    req.phonemeMarks = marks
                    session.start(req, "heart", "en-us")
                    session.speak(req, "Hello", 1f) {}
                    assertEquals(if (marks) marked else "SAY", frames.remove().substringBefore(' '))
                    session.finishRequest(req)
                }
            }
        }
    }

    @Test fun energyCommandsValidateAndPreserveSpokenText() {
        assertEquals(EnergyPreference.HIGH, KokoroProtocol.end("KOKORO_UTT_END 1 OK 0").applied)
        assertEquals(EnergyPreference.LOW, KokoroProtocol.end("KOKORO_UTT_END 1 OK 2").applied)
        assertTrue(runCatching { KokoroProtocol.end("KOKORO_UTT_END 1 OK 3") }.isFailure)
        assertEquals("SAYE 5 1.000 1.0 2 turn left",
            KokoroProtocol.say(5, 1f, "turn left", energy = EnergyPreference.LOW))
        assertEquals("SAY 6 1.000 1.0 SAYE 2", KokoroProtocol.say(6, 1f, "SAYE 2"))
        assertEquals("SAYM 7 1.000 1.0 turn left", KokoroProtocol.say(7, 1f, "turn left", phonemeMarks = true))
        assertEquals("SAYEM 8 1.000 1.0 2 turn left",
            KokoroProtocol.say(8, 1f, "turn left", energy = EnergyPreference.LOW, phonemeMarks = true))
    }
}
