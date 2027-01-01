# Unreleased

- Parallelize BERT layer normalization for all voices on supported FP16 OpenCL devices, including compatibility mode. Use subgroups when available, then local memory, with the original serial kernel as fallback. Setup and reference recovery retain the original implementation.

# SC Kokoro 1.0.13 (122)

- Added Heart (Original), `af_heart_original`. It shares Heart’s voice pack and keeps all pauses and audio edges at 1.0× silence scale. Regular Heart remains the default.

# SC Kokoro 1.0.12 (121)

- Measure speed using ordinary trimmed audio so shorter or longer pauses cannot bias the next decision.
- On fast devices shorten eligible long internal and sentence-ending pauses to about 85% while retaining the usual leading trim. Leave short pauses, speech rate and pitch alone.
- Use reference speed and playback reserve together for opening and buffered requests. Keep short headings responsive on fast devices and preserve the full range of recovery options near real time.
- Prefer the faster power mode when LOW would leave too little reserve for the current cadence. Keep thermal and deadline safeguards.
- See [the decision table](README.md#adaptive-decision-table) and [device checks](TEST_FIRST.md#adaptive-pause-checks).

# SC Kokoro 1.0.11 (120)

- Use the playback deadline for adaptive pauses even when the client omits `standalone`. With either Boolean value and no deadline, estimate the opening reserve from audio duration and generation speed. With neither signal, trim eligible pauses.
- Forecast buffer changes over 30 seconds and extend internal pauses of at least 50 ms by up to 30%, including on slower devices. Ease protection one step per three comfortable requests. Keep both edges intact whenever scaling is active. Raw generation measurements, setup and power selection stay independent of added playback time.
- See [device checks](TEST_FIRST.md#adaptive-pause-checks) and [the experimental build guide](docs/EXPERIMENTS.md).

# SC Kokoro 1.0.10 (119) · Tablet test build

- Coordinate native worker launches across TTS service instances. A replacement waits for the previous launch to resolve and its worker to exit, including during preloading and recovery.
- Finish the active utterance before acting on memory pressure. Hiding the settings screen alone keeps the worker warm.
- Reclaim oversized generator scratch buffers after cancellation using the existing GPU drain.
- Release partial DOT8 weight allocations and incomplete generator buffers when setup fails.
- In debug builds, record worker launch, exit confirmation, replacement timing and deferred memory pressure. See [tablet checks](TEST_FIRST.md).

# SC Kokoro 1.0.9 (118)

- Speed up standard-mode speech synthesis on Samsung Xclipse 550 and 960 GPUs using optimized FP16 matrix operations.
- On Xclipse 550, prepare harmonics on the CPU while the GPU processes the text and decoder.
- Keep automatic compatibility selection, the standard waveform generator and existing fallbacks unchanged.

# SC Kokoro 1.0.8 (117)

- Preserve natural pauses when synthesis runs below 1.25× real time. At a continuation ending in a comma, the engine still shortens excess trailing silence.
- Keep pause handling consistent while reading. Measurements from successful reading sessions can override the setup estimate in either direction when the next session starts.
- Keep the existing standalone parameter, setup audio, power selection and timeout behavior.

# SC Kokoro 1.0.7 (116)

- Reduce temporary GPU memory used during speech generation on supported Adreno devices.
- Reorder FP16 recurrent weights during upload so adjacent GPU lanes read adjacent groups of weights. The model file and persistent weight buffer sizes stay unchanged.
- Run both directions of eligible recurrent layers together. Retain the existing separate launches for unsupported cases and as a fallback.

# SC Kokoro 1.0.6 (115)

Added optional background reading guidance after setup. No new permissions.

# SC Kokoro 1.0.4 (113)

- Allow short utterances to use LOW when the screen is off, the keyguard is showing and sufficient playback time remains.
- Keep timing estimates across small pitch and rate changes. Ignore stale deadlines on arrival.
- Shorten excess leading silence and adjust pauses at internal text splits.
- Preserve the final tail by default. Readers can set the standalone parameter to false for punctuation-aware continuation.
- Add the Emulate book narration benefit to the Speech Central card.

# SC Kokoro 1.0.3 (111)

- Background reading learns LOW synthesis cost across launches and starts with a 4× estimate on a new configuration.
- On Android 15 and later, normal reading requests power efficiency when supported. CPU priority is unchanged.
- Background readers can send an optional [buffer deadline](docs/ENERGY.md). The engine checks the available time, device state and measured synthesis speed before each sentence.
- LOW requires a locked device with the display off. HIGH remains the default. Severe thermal pressure can trigger NORMAL. The manual hint from the earlier preview is obsolete.
- Existing speech generation, scheduling priority, model precision, language support, startup and voice switching are unchanged.
- The Speech Central card explains buffering, the screen-off battery estimate and funding in six interface languages.
- A [separate simulator](scripts/diagnostics/buffer-lab/README.md) can exercise the preview. Physical screen transitions, driver behavior, playback continuity and energy savings still require device validation.

# SC Kokoro 1.0.2 (108)

- Improves pronunciation at higher reading speeds by giving phonemes more time to form before waveform generation.
- Keeps the existing timing through 1.35× and the existing pitch-preserving speed adjustment above 2×.
- Keeps the full beginning and end of each utterance. There are no new settings or changes to voice selection.

# SC Kokoro 1.0.1 (107)

- Starts loading the installed model when Android creates the speech service.
- Reads weights in file order and reuses the installed voice list during discovery.
- Switches narrators and pronunciation languages within a reading session while keeping the model loaded.
- Retains the 1.0 GPU paths for standard Adreno, DOT8-capable Adreno and Xclipse in compatibility mode.

# SC Kokoro 1.0 (106)

- Speeds up speech generation with separate paths for standard Adreno, DOT8-capable Adreno, and Xclipse in compatibility mode. The device chooses automatically.
- Changes pitch in the model wherever possible, including small changes near 100%. The engine accepts requests from 60% to 150%.
- Keeps controls clear of system bars, display cutouts, and the on-screen keyboard.
- Adds a note about how Speech Central funds SC Kokoro in all six interface languages.
- Retains the silent setup check, manual compatibility override, voice selection, and background reading settings. Detailed reports are available in debug builds.

# 0.6.44 (68) — Faster synthesis and lower GPU memory use

- Reuse temporary GPU buffers to reduce memory pressure and avoid unnecessary retries on longer passages.
- Reduce repeated calculations in the audio transforms and cache constant LSTM biases while the model is loaded.
- Clarify whether the device can generate speech in real time and when a reading app with audio buffering can help. Updated all six interface languages.

The improvements apply to standard and compatibility modes. Existing verified models and voices can be reused.

# 0.6.43 (64) — Automatic generator recovery

Setup can try compatibility mode after a confirmed native generator failure before PCM.

# 0.6.42 (63) — Compatibility mode

Regular release following 0.6.40 (60) and 0.6.41-beta2 (62). A new **Compatibility mode** setting lets listeners override Automatic if speech sounds distorted. Setup checks the fixed reading sample for the generator problem reported on a Samsung Xclipse GPU. It keeps a working standard result when the comparison is inconclusive. During reading a specific numerical failure before any audio can be retried once. Service-host fallback stays automatic. The diagnostic comparison screen and audio exports are not part of this release.

# 0.6.40 (60) — Faster reading

Android TTS clients can request speeds up to 6×. Above 2×, Kokoro generates at 2× and shortens the audio without raising the requested pitch. Rates below 0.5× still use the native 0.5× minimum. Applies to playback and file export.

# 0.6.39 (59) — Localized interface

Adds Spanish, French, Hindi, Italian and Brazilian Portuguese interface translations alongside English, including setup, voice selection and reading estimates.

# 0.6.38 (58) — Automatic GPU compatibility fallback

Retains all six languages and 41 voices. Setup tries the standard executable first. After an eligible failed speech test it tries the private Android service once and saves the successful host for reading. The beta demonstrated this fallback on the SM-A576B (Xclipse 550, Android 16).

# 0.6.37 (57) — Six languages

All 41 voices install automatically. Existing voice preferences and verified files are reused. New installations choose an initial voice using the device language preferences.

# 0.6.36 (56) — French language pack

Adds French (France), language-aware installation and Manage languages. Based on regular 0.6.32, without the experimental Exynos runtime.

# 0.6.32 — Samsung OpenCL provider selection

- Try canonical absolute Android OpenCL paths before generic sonames, matching
  the discovery order used by OpenCL capability tools that work on affected
  Samsung firmware. Open candidates with lazy, local symbol binding.
- Keep rejected vendor handles loaded for the worker lifetime and skip absolute
  aliases that resolve to the same file. This avoids unloading and reopening a
  driver after unsuccessful platform enumeration.
- Pin both the Android plugin and the custom native staging build to NDK
  **30.0.16248370**. A changed NDK invalidates the staging task and forces a
  clean native CMake configuration.
- Include the Android version code in copied device diagnostics so tester
  reports distinguish builds that share the same version name.

This is source version **0.6.32 (50)**. Model files, voice files, protocol 3,
default-voice behavior and synthesis behavior are unchanged.

Validation: all ten mock OpenCL provider scenarios and the native device-limit
checks pass, including absolute-path precedence, lazy/local loading, wrapper
reentry, rejected-provider isolation and fallback. A physical-device result is
still required to confirm the Samsung firmware fix.

# 0.6.31 — Persistent engine default voice

- Add a dedicated Material voice-settings activity, advertised through the
  Android TTS engine metadata and linked from SC Kokoro's ready screen. Group
  all installed voices into US and UK English sections.
- Persist the engine default with Preferences DataStore. Migrate the existing
  onboarding completion, tested renderer and tested generation values from the
  legacy `onboarding` SharedPreferences file.
- Return the saved voice from `onGetDefaultVoiceNameFor()` for supported
  English locales and use it when a synthesis request does not contain a valid
  explicit voice. Valid client-selected voices continue to take priority.
- Cache the selected ID inside the running TTS service and update it from the
  DataStore flow so synchronous Android voice callbacks do not perform storage
  reads. A one-time service startup read establishes the correct value after a
  process restart.

This is source version **0.6.31 (48)**. The Android 16 OpenCL fallback and the
optional alternative-engine recommendation from 0.6.30 are retained.

Validation: the changed production Kotlin sources compile against Android and
AndroidX API stand-ins; all 41 existing JVM tests pass in isolated test-class
runs and the three new default-voice policy tests pass. The nine mock OpenCL
loader scenarios and device-limit checks pass. A complete Gradle build and
physical Android voice-picker test remain required in Android Studio because
this environment cannot download the Gradle 9.8 distribution or DataStore AAR.

# 0.6.30 — Android 16 system OpenCL fallback

- Try Android 16's direct `libOpenCL_system.so` provider, including system and
  system-ext paths, when the generic OpenCL ICD loads but reports no platforms.
  Declare that provider as an optional native library in the Android manifest.
- Add a regression scenario in which `libOpenCL.so` returns
  `CL_PLATFORM_NOT_FOUND_KHR` and `libOpenCL_system.so` provides the working
  platform, while retaining candidate validation and thread-safe dispatch.
- After the actual Kokoro speech test fails, retain retry and diagnostics and
  offer an optional Google Play link to ToBe SAID as a less demanding offline
  TTS alternative. Download and network failures do not show that suggestion.

This is source version **0.6.30 (47)**. Existing models, voices, hashes,
protocol 3, pitch processing, watchdogs, cancellation, and all 0.6.29 OpenCL
routes are preserved. The host checks validate fallback behavior; final support
still requires synthesis testing on each vendor/Android driver combination.

Validation: production Kotlin compilation against Android/AndroidX jars, all
41 JVM tests, full host native compilation and linking, nine mock OpenCL loader
scenarios, and kernel resource-limit tests. APK/AAB packaging and physical
Galaxy S24 synthesis could not be performed in this environment.

# 0.6.29 — OpenCL compatibility and installation

- Synchronize the vendored Kokoro runtime through adreno-llms commit
  `8129c946db14d33adee935aecf48fc6076c990fc` (2026-10-08), the upstream HEAD
  checked for this release. Add PowerVR Rogue work sizing and avoid cached
  decoder kernels that exceed local-memory or work-group limits. Retain our
  existing unsupported-int8-kernel cache and all local inference safeguards.
- Add Pixel OpenCL library discovery and wrapper initialization, plain Mali
  and PowerVR library names, and matching optional Android manifest entries.
  Reject unusable library candidates before committing to a provider. Keep
  successful symbol lookups cached without a lock in the normal dispatch path.
- Associate contexts explicitly with their platform. Report driver discovery,
  context, queue and FP16 test errors with bounded diagnostics.
- Install the model regardless of preliminary GPU-probe results, then attempt
  actual speech through the shared Android TTS service on every GPU. Failed
  tests offer retry and copyable diagnostics, preserve installed files, and
  leave voices available to clients. No claim of Pixel or Mali compatibility
  is made solely from a successful lightweight probe.
- Ask before using a metered connection: Download or Not now. Pause for consent
  if an unapproved download switches to a metered network. Keep partial files
  for retry; show a specific offline message when no internet network exists.
- Display download sizes and required free storage in decimal MB (1,000,000
  bytes), with matching calculations. Update the README download estimate.

This is source version **0.6.29 (46)**. Native model weights, pinned file hashes,
low GPU priority, startup/inference watchdogs, cancellation, British voice
selection and pitch processing are preserved. No CPU inference fallback,
engine wake lock or foreground service is introduced.

Validation: production Kotlin compilation against Android/AndroidX jars with
generated-resource stand-ins, all 41 JVM tests, full host native compilation
and linking, eight mock OpenCL loader scenarios and kernel resource-limit tests.
The checks exercise library fallback, wrapper reentry, rejected-provider
function-cache isolation, concurrent dispatch, metered consent and bounded
probe output. Android APK/AAB packaging and physical-device synthesis could
not be tested in this environment. See
[device acceptance checks](docs/COMPATIBILITY_TESTING.md) before publishing.

# 0.6.28 — Bound native startup and trace British voice initialization

- Apply a 30-second startup deadline before setup begins, covering voice-file
  metadata, previous-worker retirement, process creation and native readiness.
  Previously the 120-second coroutine timeout covered only native readiness;
  the adaptive inference watchdog did not run during startup.
- Run blocking startup on a dedicated thread. Timeout and Android onStop can
  release the synthesis caller without waiting for process creation to return.
  Track and retire a process that arrives after cancellation or timeout, and
  refuse overlapping launches until the earlier startup/worker has retired.
- Add debug-only startup markers for OpenCL, weights, voice-pack loading and
  eSpeak initialization, actual voice selection and vocabulary loading.
- Preserve low GPU priority, neutral-pitch bypass and existing inference
  recovery. No engine wake lock or foreground service is added.

Validation: all 27 JVM tests pass, including startup timeout, cancellation,
late-process retirement, recovery and stale-timer isolation. Production Kotlin
compiles against Android/AndroidX stand-ins. Changed native files compile and
link into the full host executable. The pinned eSpeak NG 1.52.0 library and
checksum-verified English data pass US and British integration checks; the
British voice identifier is verified as `gmw/en`.

This fixes a confirmed timeout-coverage gap, not a proven cause of the reported
British-voice stall. A complete Android APK build and device test remain needed.
See [startup testing](docs/STARTUP_TESTING.md).

# 0.6.27 — Formant-preserving pitch trial

- Honor Android synthesis pitch requests, clamped to 0.76–1.24. Ratios are
  literal, without the proposed optional softened mapping.
- Inclusive 0.98–1.02 neutral band skips pitch processing completely. Invalid
  or nonpositive ratios use 1.0. Default PCM is untouched.
- Use Rubber Band 4.0.0 R3 offline, formant-preserving processing in the native
  worker. Output sample rate and duration are unchanged; speech rate remains
  controlled by Kokoro as before. No automatic punctuation pitch contours.
- Check cancellation between analysis, processing and output blocks. Pitch
  changes are per request and do not restart the worker. The watchdog includes
  processing time, and failures propagate through the existing error path.
- Advance the worker protocol to v3 to carry pitch safely and reject stale
  v2 binaries. Include the pinned dependency source and license notices.
- Retain 0.6.26 punctuation fixes, theme changes and Android 11 minimum.

See docs/PITCH_TESTING.md for device listening checks and validation limits.

# 0.6.26 — Restore punctuation for native Kokoro intonation

- Restore sentence/clause-ending punctuation omitted by eSpeak NG's IPA API:
  periods, questions, exclamations, commas, semicolons, colons, ellipses and
  clause-ending dashes. Feed these as existing Kokoro vocabulary tokens.
- Account for eSpeak NG 1.52's UTF-8 lookahead so punctuation is attached to
  the correct clause. Keep its original input and word pronunciation intact.
- Avoid introducing sentence-ending periods after common abbreviations and
  initials within a sentence; retain decimal, number and time handling.
- Correct British eSpeak voice lookup: its downloaded name is `en`, while
  its language tag is `en-gb`. Android voice names remain unchanged.
- No added pitch post-processing, artificial pitch contours or audio chunking.
- Include Speech Central's exact Vibrant light/dark colors and an optional
  high-contrast theme overlay. Automatic contrast selection is not enabled.
- Minimum Android version is now Android 11 (API 30); ARM64 remains required.

Validation: host C++ integration tests use the pinned eSpeak NG 1.52.0 library,
checksum-verified English download files and the shipped Kokoro vocabulary.
See docs/PUNCTUATION_TESTING.md for listening checks and validation limits.

# 0.6.25 — Download retry feedback

- Every download attempt publishes an immediate preparing state with a spinner.
- Immediate failures retain visible attempt feedback for at least 700 ms before showing the result.
- Retry remains single-flight and is available again when the failure is displayed.
- Offline, unreachable-host and timeout failures receive actionable connection messages.
- Adds ACCESS_NETWORK_STATE (no runtime permission prompt) to distinguish no active network.
- Existing file validation, resumable downloads and synthesis behavior remain unchanged.

Validation: Kotlin compilation against Android API 36 and AndroidX/Material dependencies with resource-ID/BuildConfig stand-ins; XML parsing. Full Gradle/NDK APK build and on-device network testing were not available.
