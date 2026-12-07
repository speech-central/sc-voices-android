package com.labsii.voices.runner
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
class KokoroRuntimeSelectionTest {
    private val exe = KokoroWorkerMode.EXECUTABLE
    private val service = KokoroWorkerMode.ANDROID_SERVICE
    private fun result(mode: KokoroWorkerMode, pass: Boolean, safe: Boolean = true) =
        KokoroRuntimeSelection.Attempt(mode, pass, safe, null, mode.id)
    @Test fun standardPassSkipsFallbackEvenIfServiceWasPreviouslySelected() = runBlocking {
        val calls = mutableListOf<KokoroWorkerMode>()
        val results = KokoroRuntimeSelection.test(true, service) { calls.add(it); result(it, true) }
        assertEquals(listOf(exe), calls); assertTrue(results.single().passed)
    }
    @Test fun failureTriesServiceExactlyOnce() = runBlocking {
        val calls = mutableListOf<KokoroWorkerMode>()
        val results = KokoroRuntimeSelection.test(true, exe) { calls.add(it); result(it, it == service) }
        assertEquals(listOf(exe, service), calls); assertEquals(service, results.last().mode); assertTrue(results.last().passed)
    }
    @Test fun bothFailuresRemainAvailableInReport() = runBlocking {
        val results = KokoroRuntimeSelection.test(true, exe) { result(it, false) }
        assertEquals(2, results.size); assertTrue(results.none { it.passed })
    }
    @Test fun unsafeOrInterruptedFailureDoesNotRetry() = runBlocking {
        var count = 0
        KokoroRuntimeSelection.test(true, exe) { count++; result(it, false, false) }
        assertEquals(1, count)
    }
    @Test fun manualModeUsesOnlySpecifiedRuntime() = runBlocking {
        val results = KokoroRuntimeSelection.test(false, service) { result(it, false) }
        assertEquals(service, results.single().mode)
    }
    @Test fun coroutineCancellationPropagatesWithoutFallback() = runBlocking {
        var count = 0
        try {
            KokoroRuntimeSelection.test(true, exe) { count++; throw CancellationException("cancel") }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { assertEquals(1, count) }
    }
}
