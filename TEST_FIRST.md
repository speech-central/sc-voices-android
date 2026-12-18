# SC Kokoro 1.0.1 (107) release candidate

## Tablet check

1. Open `android/` in Android Studio. Select the **preview** build variant and build the APK. From the source root on macOS or Linux, `./build_android.sh preview` runs the build. The project needs the SDK, pinned NDK, JDK and dependencies described in [README.md](README.md).
2. Install `android/app/build/outputs/apk/preview/app-preview.apk`. Open **SC Kokoro 1.0.1 RC**. Its separate package uses the local debug certificate and the release optimizer. The model download, settings and battery exemption are independent of your other installations.
3. Finish setup on the SM-X210. Leave compatibility on **Automatic**. Expect standard mode. Check the text, the Speech Central link, bottom controls, status bar, navigation buttons and display cutout in portrait and landscape. Check credits and voice selection with large text.
4. In Speech Central, select **SC Kokoro 1.0.1 RC**. Check that all 41 voices load. Start with af_heart at 100% speed and pitch. Keep the same TTS client open and switch from Heart to Bella, British Alice, then back to Heart. Check the first word, accent and narrator after each change. Try a different language with matching text. Stop mid-sentence, restart and change voices again. Check that the first sentence plays once and playback resumes without duplicate audio.
5. Repeat the earlier mixed-length passage at 115% with pitch variation, on battery and with the screen off. Include short dialogue and the long sentence that split. Verify the preview app's battery exemption before comparing results. Listen for pauses, cutoffs, distortion and pitch changes. Check file export as well.
6. Switch to compatibility manually, synthesize a short clip, then return to Automatic. Confirm that no benchmark, trace, copy-report or export controls appear in the engine.

## Startup checks

After setup, close the reading client and allow the tablet to idle for several minutes. Reopen the client and time the first sentence, then repeat on the same connection. Close and reopen the client within a few seconds and try the same sentence again. Record the actual idle time and treat a quick restart separately from a start after inactivity. The system can keep cached data after either wait.

For discovery only, enumerate voices and immediately shut down the TTS client. Rebind and request a different first voice. Check for a missing first sentence, duplicate audio, or a request that hangs. Use a debug build to confirm one native ready banner across voice changes on the same connection. In 1.0.1 it includes `protocol=3 build=1.0.1 sayv=1`. Device setup runs separately.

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
| Xclipse 540 in compatibility | 72 and 12 | 39 tuned, 3 packed, no DOT8 |

Very short inputs, splits, kernel fallbacks and large dimensions can change counts. Compare audible naturalness and sentence timing with the official version. No speed or sample identity is guaranteed across devices. Prior lab measurements do not validate a newly assembled APK.

Run `./scripts/test_candidate.sh` for the host checks. With the Android build environment installed, run `./gradlew :app:testDebugUnitTest :app:assemblePreview :app:bundleRelease` from `android/`. See [the pitch guide](docs/PITCH_TESTING.md) for boundary tests.
