package com.labsii.voices.runner

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test

class CatalogueDeviceTest {
    // Install all model assets in the main app before running this test.
    @Test fun everyVoiceProducesNonSilentAudio() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            check(KokoroModelManager.isReady(context)) { "Open the app and finish setup first" }
            for (voice in KokoroVoices.all) {
                try {
                    val mode = com.labsii.voices.settings.AppSettings(context).snapshot().workerMode
                    val capture = KokoroTestCapture.begin(mode)
                    try { KokoroSelfTest.run(context, capture, voice.id) }
                    finally { KokoroTestCapture.end(capture) }
                } catch (failure: Exception) {
                    throw AssertionError("Synthesis failed for ${voice.id} (${voice.phonemizerVoice})", failure)
                }
            }
        }
    }
}
