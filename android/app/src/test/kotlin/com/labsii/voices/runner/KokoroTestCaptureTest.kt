package com.labsii.voices.runner
import com.labsii.voices.BuildConfig
import org.junit.Assert.*
import org.junit.Test
class KokoroTestCaptureTest {
    @org.junit.Test fun requiresMatchingNativeCommandAndNoAudio() {
        val c = KokoroTestCapture(KokoroWorkerMode.EXECUTABLE)
        c.nativeFailure(2,0,false)
        org.junit.Assert.assertFalse(c.generatorFailureBeforePcm)
        c.add("KOKORO_STAGE command=2 nativePid=7 monoMs=12 bootMs=12 generator_begin")
        for ((id,samples,emitted) in listOf(Triple(3L,0,false),Triple(2L,1,false),Triple(2L,0,true))) {
            c.nativeFailure(id,samples,emitted)
            org.junit.Assert.assertFalse(c.generatorFailureBeforePcm)
        }
        c.nativeFailure(2,0,false)
        org.junit.Assert.assertTrue(c.generatorFailureBeforePcm)
    }

    @Test fun compactSetupMarkerSurvivesWithoutLogging() {
        val capture = KokoroTestCapture(KokoroWorkerMode.ANDROID_SERVICE)
        capture.add("KOKORO_STAGE command=2 generator_begin")
        capture.nativeFailure(2, 0, false)
        assertTrue(capture.generatorFailureBeforePcm)
        if (!BuildConfig.DEBUG) assertEquals("", capture.report())
    }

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
            if (BuildConfig.DEBUG) {
                assertEquals(100, capture.report().lines().size)
                assertTrue(capture.report().startsWith("line20\n"))
                capture.add("x".repeat(10000))
                assertEquals(2000, capture.report().lines().last().length)
            } else {
                assertEquals("", capture.report())
            }
        } finally { KokoroTestCapture.end(capture) }
        assertNull(KokoroTestCapture.find(capture.token))
    }
}
