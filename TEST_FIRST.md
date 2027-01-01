# SC Kokoro 1.0.13 (122)

## Parallel BERT layer normalization

Run `bash scripts/test_candidate.sh` and, with g++ 13 or newer, `python3 scripts/test_parallel_norm.py`. The latter simulates local memory and several subgroup widths on the CPU.

Check a normal reading request in debug diagnostics on Adreno and a different GPU family. Each complete BERT graph has 24 eligible layers. The `norm local=… subgroup=…` counters count successful parallel launches. A sum below 24 indicates serial fallback on a completed graph. Setup and reference recovery should show zero. Check compatibility mode, switch voices, cancel a long request and read again. Confirm Android exposes no experimental aliases.

Benchmark the minified build against the previous build with Heart (Original), default pitch and rate, and rotated order. Listen to matched output, especially sentences with the largest duration shifts. See [benchmarking rules](docs/EXPERIMENTS.md).

## Heart (Original)

For [experimental voice comparisons](docs/EXPERIMENTS.md), select Heart (Original) and each `af_heart_original__experimental_<variant>` in TTSBenchmark. Verify the requested implementation ran and both sides preserved pauses unless pause handling is the variable under test.

Select `af_heart_original` in Android and as the app default. Test a multi-chunk passage with and without a playback deadline. Check debug logs for trim=false and scale=1.0 throughout. Switch to `af_heart` and confirm adaptive timing resumes without a new download.

## Adaptive pause checks

Run `./build_android.sh preview` from the source root on macOS or Linux. Install `android/app/build/outputs/apk/preview/app-preview.apk` alongside the Play app. Complete setup on each device and select **SC Kokoro 1.0.13**. For performance comparisons use this optimized preview. For detailed logs use `./build_android.sh debug` and select **SC Kokoro Debug**.

### First pass on both devices

1. Start with a cool device, Heart (`af_heart`), 100% rate and pitch, compatibility on Automatic. Warm up once and keep the same settings on each repeat.
2. Run the existing TTSBenchmark Quick serial test. Save the JSON for each device. Compare generation WPM, wall time, output duration and edge silence. Plain serial requests can shorten silence but never trigger buffer expansion.
3. In Speech Central, try a short heading, then a paragraph with commas and dialogue. Let a passage play for several minutes. Listen for lost consonants, clicks, uneven sentence joins and gaps. Repeat after seeking, at your normal rate and with the screen locked.
4. For per-chunk evidence use the matching [SC Buffer Lab](scripts/diagnostics/buffer-lab/README.md) preview client or capture debug logs.

   ```sh
   adb logcat -T 1 -v threadtime AdrenoTtsService:I '*:S' | grep KOKORO_PAUSE
   ```

| Device | Expected result at normal rate |
| --- | --- |
| S26 Ultra | With a reliable reference speed of at least 3×, expect `scale=0.85 trim=true` even on short openings. A spent deadline can override it. Short gaps can remain unchanged. |
| SM-X210 | Near real time, expect `scale=1.0 trim=true` for ordinary requests. With timing signals, look for preserved edges and 1.1× to 1.3× internal extensions as the reserve shrinks. |

These are speed-based expectations. The device model does not select the policy. Check `referenceSpeed` in the log or preview report. The 1.08× entry and 1.05× exit thresholds are especially worth checking on the tablet.

### Timing and regression checks

Use the actual engine package as the prefix on every Bundle key.

1. Send “She stopped,” and a longer clause with commas without either timing signal. Expect `source=DEFAULT trim=true` with scale 1.0 or 0.85. Check that ordinary continuation limits are unchanged.
2. With no deadline, send `standalone=false` and then true in separate requests. Both start with `source=OPENING`. Compare a short heading and a long sentence.
3. Measure wall time first. Try deadlines at `SystemClock.elapsedRealtime()` plus the measured duration plus 20000, 12000, 7500, 3500 and 500 ms. Repeat with the Boolean absent, true and false. Use `reserveMs` and `projectedMs` at PCM arrival to interpret each run. Expect `source=DEADLINE`. Try an already expired deadline on the phone and verify that it protects both edges.
4. Near real time check 1.0, 1.1, 1.2 and 1.3 against [the decision table](README.md#adaptive-decision-table). Above 1.0 verify `trim=false`. After 1.3×, repeat ample deadlines and check for one step down per three consecutive comfortable requests within the current speed cap. Verify immediate escalation when reserve falls again.
5. Compare matched recordings. Sum input and output samples across a chunk because a later block can restore a held tail. Use only the last `referenceTotal` per chunk. It counts ordinary trimmed samples at 24 kHz regardless of the selected scale. Inspect first and last speech, pauses around 200 ms and multi-block joins.
6. Verify that cancelling, changing voices and repeating setup leave no stale audio. During locked reading check the requested and applied energy modes. A `cadence` decision declines LOW to protect the reserve. Confirm that the production voice list has no experimental aliases.

## Tablet check for worker replacement

Build the debug variant with `./build_android.sh debug` and install `android/app/build/outputs/apk/debug/app-debug.apk` on the SM-X210. Use the same debug signing key as the earlier installation to retain app data. Open **SC Kokoro Debug** and finish setup. Confirm version **1.0.13 (122)**. Keep the previous host, compatibility profile, speech rate and pitch. The preview variant omits the detailed logs.

1. Start log capture before connecting to the engine. This command keeps the existing log buffer intact.

   ```sh
   adb logcat -T 1 -v threadtime KokoroSession:I AdrenoTtsService:I TtsBurst:I '*:S' > kokoro-122.txt
   ```

2. Use the existing TTS Benchmark with only **SC Kokoro Debug** selected. Repeat the Quick test with **af_heart** at 1×, including Serial, Queued and Startup & delivery. Repeat with **af_alloy** as a control. Save each JSON report. If using Burst diagnostic, retain its existing 0 / 50 ms settings.
3. Disconnect and reconnect rapidly. Repeat after cancelling a long passage. Confirm that the next short sentence completes once, with no stale audio. A client reconnect may reuse the same service. Check the worker tokens before attributing it to a process restart.
4. Stop log capture with Ctrl+C. If a request stalls, retain the log through the timeout, including the last successful request. Keep the benchmark version and timing unchanged for comparisons.

### Reading the debug trace

Within one application PID, follow the monotonically increasing `token` on `KOKORO_WORKER` records. The `worker` value identifies the Java process handle. The first request can come from a preload.

- `event=wait` means a previous worker or its pending launch still owns the slot. A launch that throws before it returns a process ends with `event=launch_abandoned`.
- For a replacement, expect `event=exit_confirmed` for the previous token before `event=create_begin` for the new token. `gapMs` measures elapsed time from exit observation to launch. A value of -1 means no earlier exit timestamp is available. The existing `destroy_returned` only confirms the termination call returned.
- `event=created` means the process handle exists. For the private service this can precede binding. Check `KOKORO_NATIVE_READY` for the same worker and `build=1.0.13` before assuming native startup completed. Exit confirmation uses process exit for the executable and the service host's death notification for a running private worker. It does not measure driver memory reclamation.
- `KOKORO_STARTUP` with `stage=reuse_ready` indicates a warm request. If the repeated short sentence stalls with the same worker, also inspect the last `KOKORO_STAGE`, `KOKORO_DEADLINE`, `KOKORO_CALLBACK` and `KOKORO_IO` lines.
- `KOKORO_PRESSURE event=deferred` during synthesis should be followed by `event=release` at the request boundary unless the service is destroyed first. A cancellation drains the queue once. The scratch arena is released above 512 MiB and otherwise stays warm.

## Xclipse standard reading

1. On a Galaxy A57 and an Exynos S26, leave compatibility on Automatic. Complete setup and check that standard mode is selected. Read a short and a long sentence with Heart at 1×. Compare pronunciation, pauses and noise with 1.0.8.
2. In a debug build, verify `xclipse-matrix-overlap` on the 550 and `xclipse-matrix` on the 960 during reading. Setup and unoptimized retries should use `reference`. Check cancellation and immediate restart, then change pitch and rate.
3. On a Galaxy A56, keep the working compatibility profile. Verify that the route remains `precise` and listen for distortion. Check an Adreno device for its previous reading route.

## GPU regression check

Compare the installed production engine and preview on the same tablet. Match voice, speed, pitch, battery permissions and screen state. Warm each engine once. Alternate the order over four runs of the same long passage. Compare median synthesis or file export time, since playback duration at a fixed rate can hide a speed change. Check cold first speech separately.

Try short dialogue, long sentences and stop/restart with Heart and a male voice. Repeat at the usual reading rate with pitch adjustment and the screen locked. Check for missing words, new pauses, crashes and increasing memory across repeated passages. Treat differences within run-to-run variation as inconclusive.

## Background reading prompt

On a non-exempt Samsung or Xiaomi device, verify the prompt appears after testing. Dismiss and reopen to confirm it stays dismissed. Choose Edit, open settings, grant the exemption and verify the refreshed status. Repeat with an already exempt device and an unrestricted non-target device to verify no automatic prompt.

## Locked playback

Use Speech Central with variable pitch and future deadlines. After calibration, check a short sentence with ample buffer. Only allow LOW with the screen fully off and the keyguard showing. Wake to the lock screen, then unlock. Check the next chunk after each transition. Repeat with no deadline and with an expired deadline. Both must prevent LOW.

## Automatic power selection on the SM-X210

1. Install the preview. If the debug certificate differs, remove only the previous preview first. Open **SC Kokoro 1.0.13**, finish setup if prompted and check the Speech Central card and its controlled-test qualification.
2. Install [SC Buffer Lab](scripts/diagnostics/buffer-lab/README.md) separately. Allow notifications. Tap **Run buffer test** and leave the screen on for the first two requests. At **Lock the screen now** press the power button once. Wait for the completion notification before waking the tablet.
3. Tap **Copy results**. Check for an interactive HIGH with a large deadline, HIGH without a deadline and for expired requests, an accepted LOW with sufficient time, and a return to HIGH as the virtual buffer shrinks. Look for gaps, rejected hints, missing reports, or LOW outside the allowed state. The number of LOW selections depends on measurements.
4. Optionally run **Run optional wake test**. Follow the lock prompt and wake the tablet about five seconds later. Check for LOW followed by HIGH within a single request. The first chunk can finish at LOW after the screen wakes.
5. Try stopping during LOW, then start a new test. Check normal synthesis with another client, as well as unsupported drivers. No engine preference or user-facing diagnostic controls should appear in the production app.
6. After three clean LOW chunks, stop and restart the preview process without clearing storage. Repeat with the same settings. Compare predicted times with the first run. The lab includes HIGH controls, so use a first eligible locked request with a generous deadline to test immediate LOW separately.

The lab makes temporary speech files without speaker playback. It checks the policy and timing. It cannot establish a battery saving. The complete reader still needs to supply the new parameter for automatic LOW selection.

## Listening regression test on the SM-X210

Install the preview APK and select **SC Kokoro 1.0.13** in Speech Central. The package is `com.labsii.voices.preview`. It can coexist with the Play Store app. If Android reports a signing conflict with an older preview, building from source with your existing debug key lets you retain its settings.

Use Heart (`af_heart`) at neutral pitch with compatibility set to **Automatic**. Compare the same text in the official app and the candidate. Start at **160%** and **200%**.

> Down the rabbit-hole
>
> Alice hurried down the rabbit-hole before she could change her mind.
>
> Wait! The rabbit looked at its watch and ran across the garden. Alice followed. At the far end of the path she saw a narrow opening under the hedge, just wide enough for a small animal to slip through. Was it safe? She took a breath and stepped into the dark.

Listen for missing consonants in “rabbit-hole”, blurred short words, cut-off endings and changes in pitch. Let a longer passage play for at least a minute and note any gaps between sentences. Record the voice, rate, exact phrase and whether a problem repeats.

| Speed | What to check |
| --- | --- |
| 100%, 135% | The original timing path is used. Compare voice, pacing and word endings. |
| 136%, 160%, 200% | Check the transition just above the threshold and clarity at higher rates. |
| 250%, 600% | Check that the existing extra compression still follows the requested speed. |

Repeat a short sentence with a second voice and a changed pitch. Stop in the middle, resume and try a passage long enough to split. Check playback and file export. Pause selection is automatic. There is no silence setting or persistent energy override.

## Building and broader tablet checks

1. Open `android/` in Android Studio. Select the **preview** build variant and build the APK. From the source root on macOS or Linux, `./build_android.sh preview` runs the build. The project needs the SDK, pinned NDK, JDK and dependencies described in [README.md](README.md).
2. Install `android/app/build/outputs/apk/preview/app-preview.apk`. Open **SC Kokoro 1.0.13**. Its separate package uses the local debug certificate and the release optimizer. The model download, settings and battery exemption are independent of your other installations.
3. Finish setup on the SM-X210. Leave compatibility on **Automatic**. Expect standard mode. Check the text, the Speech Central link, bottom controls, status bar, navigation buttons and display cutout in portrait and landscape. Check credits and voice selection with large text.
4. In Speech Central, select **SC Kokoro 1.0.13**. Check that all 42 voice choices load from 41 packs. Start with af_heart at 100% speed and pitch. Keep the same TTS client open and switch from Heart to Bella, British Alice, then back to Heart. Check the first word, accent and narrator after each change. Try a different language with matching text. Stop mid-sentence, restart and change voices again. Check that the first sentence plays once and playback resumes without duplicate audio.
5. Repeat the earlier mixed-length passage at 115% with pitch variation, on battery and with the screen off. Include short dialogue and the long sentence that split. Verify the preview app's battery exemption before comparing results. Listen for pauses, cutoffs, distortion and pitch changes. Check file export as well.
6. Switch to compatibility manually, synthesize a short clip, then return to Automatic. Confirm that no benchmark, trace, copy-report or export controls appear in the engine.

## Startup checks

After setup, close the reading client and allow the tablet to idle for several minutes. Reopen the client and time the first sentence, then repeat on the same connection. Close and reopen the client within a few seconds and try the same sentence again. Record the actual idle time and treat a quick restart separately from a start after inactivity. The system can keep cached data after either wait.

For discovery only, enumerate voices and immediately shut down the TTS client. Rebind and request a different first voice. Check for a missing first sentence, duplicate audio, or a request that hangs. Use a debug build to confirm one native ready banner across voice changes on the same connection. In 1.0.13 it includes `protocol=3 build=1.0.13 sayv=1 energy=2`. Device setup runs separately.

## Package choices

| Gradle task in android/ | ID | Purpose |
| --- | --- | --- |
| `:app:assemblePreview` | `com.labsii.voices.preview` | Tablet test with shrinking and release behavior |
| `:app:assembleDebug` | `com.labsii.voices.debug` | Troubleshooting with dispatch and timing logs |
| `:app:bundleRelease` | `com.labsii.voices` | Distribution with your existing signing process |

Preview and debug keep their own data. For a real upgrade check, use the official ID and a matching signing certificate. Verify retained voice selection, model files, battery settings, the refreshed silent test and the manual compatibility setting. A Play internal test is suitable when Google manages the signing key. Never upload the preview package as the public release.

## Engineering checks

The debug build logs the selected route as `KOKORO_PLAN`. A `dispatch bert=` line reports actual successful optimized launches per graph. The reference setup graph uses none. For a medium af_heart passage at neutral pitch with supported kernels, expect these counts.

| GPU | plBERT and decoder | Other checks |
| --- | --- | --- |
| Adreno 619 | 72 and 12 | 24 packed, 9 tuned |
| Adreno 840 with KHR | 72 and 12 | 84 integer matrices, 48 DOT8 convolutions, 32 rolling, 2 workspaces |
| Xclipse 550 and 960 in standard | 72 and 12 | Standard generator, no precise convolutions |
| Xclipse 540 in compatibility | 72 and 12 | 39 tuned, 3 packed, no DOT8 |

Very short inputs, splits, kernel fallbacks and large dimensions can change counts. Compare audible naturalness and sentence timing with the official version. No speed or sample identity is guaranteed across devices. Prior lab measurements do not validate a newly assembled APK.

Run `./scripts/test_candidate.sh` for the host checks. With the Android build environment installed, run `./gradlew :app:testDebugUnitTest :app:assemblePreview :app:bundleRelease` from `android/`. See [the pitch guide](docs/PITCH_TESTING.md) for boundary tests.
