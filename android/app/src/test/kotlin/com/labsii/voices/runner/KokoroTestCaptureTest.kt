package com.labsii.voices.runner
import org.junit.Assert.*
import org.junit.Test
class KokoroTestCaptureTest {
    @Test fun unknownModeKeepsExistingRuntime() {
        assertEquals(KokoroWorkerMode.EXECUTABLE, KokoroWorkerMode.fromId(null))
        assertEquals(KokoroWorkerMode.EXECUTABLE, KokoroWorkerMode.fromId("invalid"))
        assertEquals(KokoroWorkerMode.ANDROID_SERVICE, KokoroWorkerMode.fromId("android_service"))
    }
    @Test fun captureRequiresExactTokenAndIsBounded() {
        val capture = KokoroTestCapture.begin(KokoroWorkerMode.ANDROID_SERVICE)
        try {
            assertNull(KokoroTestCapture.find(null))
            assertNull(KokoroTestCapture.find("wrong"))
            assertSame(capture, KokoroTestCapture.find(capture.token))
            repeat(120) { capture.add("line$it") }
            assertEquals(100, capture.report().lines().size)
            assertTrue(capture.report().startsWith("line20\n"))
            capture.add("x".repeat(10000))
            assertEquals(2000, capture.report().lines().last().length)
        } finally { KokoroTestCapture.end(capture) }
        assertNull(KokoroTestCapture.find(capture.token))
    }
}
