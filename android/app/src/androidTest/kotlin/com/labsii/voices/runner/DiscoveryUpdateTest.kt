package com.labsii.voices.runner

import androidx.test.platform.app.InstrumentationRegistry
import com.labsii.voices.system.InstalledKokoroVoiceCatalog
import java.io.File
import org.junit.Test

class DiscoveryUpdateTest {
    @Test fun installedVoicesSurviveStaleRuntimeMarker() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = InstalledKokoroVoiceCatalog(context).installed().map { it.id }
        check(before.isNotEmpty()) { "Complete setup first" }
        val marker = File(KokoroModelManager.runtimeDir(context), ".bundled_runtime_v1")
        val current = marker.readText()
        try {
            marker.writeText("previous-apk")
            check(!KokoroModelManager.isRuntimeReady(context))
            val after = InstalledKokoroVoiceCatalog(context).installed().map { it.id }
            check(before == after)
            check(marker.readText() == current)
        } finally {
            if (!marker.exists() || marker.readText() != current) marker.writeText(current)
        }
    }
}
