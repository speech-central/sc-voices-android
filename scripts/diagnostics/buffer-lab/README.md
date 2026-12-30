# SC Buffer Lab 2

Standalone Android client for the minified SC Kokoro 1.0.12 preview (121). It updates the earlier Energy Check app if the signing certificate matches. The simulator is outside all engine variants. It asks for notification permission so that progress and completion can appear while the screen is off.

## Tablet test

1. Open the preview and complete setup. Leave compatibility set to Automatic. Check that Heart is available. Keep other speech apps idle for this first run.
2. Open SC Buffer Lab and tap **Run buffer test**. Allow notifications. Leave the screen on while it warms up and performs a control with a deliberately large deadline.
3. At **Lock the screen now** use the power button. Leave the screen off until completion. The app uses a foreground service and a timed partial wake lock. It can finish while the activity is stopped. Allow roughly two minutes on an SM-X210. Setup or unusually slow synthesis can increase that time.
4. Reopen the app and tap **Copy results**. The most recent report is stored in the app for later copying. Copy it before starting another run.
5. Optionally run the wake test. At the prompt lock the tablet, count about five seconds, then wake it and leave it on. This tries to catch a three-sentence request already in LOW. A faster tablet may need an earlier wake.

The test does not change the system's default TTS engine. Each request writes the same temporary cache file, validates its length and deletes it. The client selects the installed preview and Heart at neutral pitch and speed. It never sends a mode. The initial screen-on test intentionally supplies a deadline to check that the engine independently enforces the screen rule. The locked phase tests no deadline, an expired deadline, a tight deadline, an ample deadline, an ordinary request after LOW and a three-sentence file. The read phase begins with a virtual 30-second buffer. It subtracts elapsed wall time continuously and credits actual audio duration only when each file completes. No real playback, preloaded audio or battery measurement is involved.

## Report

All times use milliseconds. Each request shows the initial budget, total file time, first client audio callback if available, output duration and remaining time at file completion. The preview replies through an Android ResultReceiver with one row per completed engine chunk. No input text appears in the reply.

- `LOW>LOW` means the driver accepted the LOW request. `LOW>HIGH` indicates fallback. HIGH means the ordinary default path. No row proves a clock speed.
- `left` on a chunk is time remaining at dispatch. `need` combines the estimate for the remaining request and the safety reserve. Zero means the policy returned before estimating.
- `gen` measures generation to the last PCM, excluding Android delivery time. `pcmAt` measures from engine request entry to the first PCM of this chunk. `retry` marks a recovery.
- `referenceSpeed` reports the speed used for the pause decision. `scale` and `trim` identify the selected pause treatment. `cadence` indicates that the extra reserve needed for steady narration kept this chunk out of LOW.
- `off`, `lock` and `interactive` describe dispatch. `saving` is the battery preference checked for eligible requests. `thermalFallback` indicates the thermal latch. A screen wake never stops the run.
- `gaps` and `gapMs` describe simulated playback starvation in the ten-request read phase. Deliberately expired control requests do not count. `invalidLOW` counts accepted LOW reports that violate the deadline or state check. Missing replies, size changes, screen transitions and fallbacks warrant review.

These checks cannot verify real Speech Central playback, wattage or a percentage saving. The full reading app must implement the [deadline contract](../../../docs/ENERGY.md).

## Rebuild

Use JDK 21, Android SDK platform 37.0, build-tools 36.0.0 and a local debug keystore. Build the preview first. Run `bash scripts/diagnostics/buffer-lab/build.sh /absolute/output/SC-Buffer-Lab-2.apk` from the repository root with ANDROID_HOME set. PLATFORM and BUILD_TOOLS can override the SDK folders.

For a JVM-only check from this directory, set CLASSES to the preview Kotlin compiler output directory and STDLIB to its Kotlin standard library JAR. The modeled timings are based on the earlier SM-X210 results.

```sh
OUT=$(mktemp -d)
javac -cp "$CLASSES:$STDLIB" -d "$OUT" Scenario.java ScenarioTest.java PolicyReplay.java
java -ea -cp "$OUT:$CLASSES:$STDLIB" com.labsii.voices.energycheck.ScenarioTest
java -ea -cp "$OUT:$CLASSES:$STDLIB" com.labsii.voices.energycheck.PolicyReplay
```
