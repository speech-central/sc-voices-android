# SC Kokoro

**Now available on Google Play — [Download SC Kokoro](https://play.google.com/store/apps/details?id=com.labsii.voices).**

SC Kokoro is an Android system text-to-speech engine. It runs the full Kokoro-82M model on your device’s GPU using its own highly optimized OpenCL inference engine.
Our implementation started as a fork of [a8nova/adreno-llms](https://github.com/a8nova/adreno-llms) and has since evolved independently, with substantial architectural changes and optimizations specifically for Android text-to-speech engine.

> In our benchmark, SC Kokoro generates speech at **up to 17.8× real time across a mix of typical sentence lengths on the Samsung Galaxy S26 Ultra**. It also achieved **real-time speech generation on the Adreno 619**.

SC Kokoro installs 41 voices for English (US and UK), Spanish, French, Hindi, Italian and Brazilian Portuguese. They share one model and are available offline after setup. Use **Choose voice** to change the default narrator.

**Development of SC Kokoro is funded entirely by revenue from Speech Central.** If you find SC Kokoro useful, please consider supporting [Speech Central](https://play.google.com/store/apps/details?id=com.labsiisoftware.speechcentral).

The application and Android TTS engine are named **SC Kokoro**. Version **1.0.11** uses Android version code **120** and the package ID `com.labsii.voices`.

Reading apps can supply a [playback deadline](docs/ENERGY.md) when buffering in the background. On supported GPUs SC Kokoro can then reduce power use during locked, screen-off listening. The engine automatically chooses the performance hint. The default is HIGH.

Pitch changes from 76% through 124% are applied directly to the predicted voice pitch. Requests from 60% to 150% are supported. Beyond the native range, the waveform processor applies the remaining pitch change. See the [pitch listening checks](docs/PITCH_TESTING.md).

Requires **Android 11 (API 30)** or newer, matching Speech Central, and an
ARM64-capable Android system. This is a distribution baseline, not a guarantee
of sufficient performance; a working OpenCL FP16 driver is also required.

For uninterrupted screen-off reading on affected devices, allow SC Kokoro to
ignore battery optimization using Edit on the background reading card. The app checks the
actual Android exemption and offers the same control on its status screen.
In Samsung Galaxy Tab A9+ testing, adding this per-app exemption resolved the
screen-off stall; disabling device-wide idle modes was not needed.
See [RELEASE_NOTES.md](RELEASE_NOTES.md) for fixes and validation limits.

## What is included

- Android system `TextToSpeechService` and voice-discovery endpoints
- Automatic, resumable first-run Kokoro download with progress and retry
- Confirmation before metered downloads, including a switch away from unmetered Wi-Fi
- Automatic runtime selection: a failed compatibility test can retry in a private Android service. The working choice is saved.
- A persistent native `--serve-stream` process for warm synthesis
- Framed 16-bit PCM delivery to any Android TTS client
- Speech rates from 0.5× to 6× for playback and file export. Above 1.35×, the Android engine forms phonemes at 1.35× and shortens the pitch contour and decoder features together to match the requested timing up to 2×. For longer inputs that would exceed the decoder frame limit, it keeps the original timing path. Above 2×, pitch-preserving time compression applies to the 2× audio as before.
- Request-scoped cooperative cancellation with a bounded worker-retirement fallback
- Kokoro-82M C++/OpenCL source and kernels from adreno-llms
- Exact pronunciations, when the client asks for them: `[Patronus](/pətɹˈoʊnəs/)` in the text speaks the word from the phonemes between the slashes. See [phoneme marks](docs/PHONEME_MARKS.md)
- Build-time eSpeak NG phonemizer with restored clause-ending punctuation, and CLBlast integration
- Credits and license texts inside the application

No LLM, VLM, camera, chat, music-generation, MMS-TTS, or Edgi UI code is
included.

## Runtime download

On first launch the app downloads about **179 MB** from the public,
revision-pinned `a8nova/adreno-llms-weights` repository:

- Kokoro fp16 weights and metadata
- all 41 voice files
- the corresponding eSpeak NG pronunciation data

Partial files remain in private app storage and resume on the next launch.
On a metered connection, including most mobile-data connections, choose
**Download** or **Not now**. Declining leaves the files untouched; reopen the
app on an unmetered connection to continue, or use the Download button later.
Downloads pause for approval if the connection becomes metered. Approval
applies to the current download attempt, not all future downloads.

Every downloaded file is checked against a SHA-256 digest pinned to the same
repository revision before it is installed. A mismatching cached file is
discarded and downloaded again. After validation, the app broadcasts that new
TTS data is available.

## Compatibility mode

Leave **Compatibility mode** on **Automatic** for normal reading. Setup tests real speech on the device. It keeps the standard generator when synthesis succeeds without evidence of that fault, and can select compatibility mode when it confirms a known generator fault. If speech still sounds distorted, choose **Change mode → Use compatibility mode**. Switching back to Automatic restores the tested choice. Selection of the private Android service remains automatic.

## Startup and switching voices

When Android creates the TTS service, the engine starts reading the installed model in the background. It checks the installation and saved host and generator settings, then preloads the worker. Reading uploads follow tensor offsets in the model file. A burst of Android discovery calls shares an installed voice list, invalidated on installation or repair. A client that only needs the list should call `TextToSpeech.shutdown()` promptly.

A reading command identifies the voice and pronunciation language together. Changing the narrator loads the new voice pack on the worker thread. A language change also selects a new eSpeak voice. The worker keeps the model, GPU context and compiled programs across these requests. Host and generator changes, installation updates, failures, service destruction, memory pressure or two minutes of inactivity can still require a new worker.

When the TTS service restarts within the same application process, a new launch waits for the previous worker to exit. The startup thread can wait up to five seconds for this handoff. A timeout blocks that launch. An unresolved process creation still owns its slot. Reusing a warm worker adds no wait. Memory pressure during a request takes effect at the end of the utterance.

The automatic compatibility check and reference fallback use the original fixed-voice path. Short-interval rebinds can benefit from warm system caches. Measure starts after inactivity separately.

## GPU optimizations

Setup uses the original reference sample to choose the standard or compatibility generator. During reading, the worker checks the active OpenCL device and its capabilities. It uses fixed kernel layouts without a tuning pass.

| GPU and mode | Reading path |
| --- | --- |
| Adreno in standard mode, including the 619 | FP16 texture tiles for plBERT and the decoder, sliding windows and packed dilated convolution |
| DOT8-capable Adreno in standard mode, including the 840 | Integer dot products, reusable activation buffers and rolling convolution. KHR packed matrix tiles on supported drivers, with FP16 fallback |
| Samsung Xclipse 550 in standard mode | FP16 matrix tiles for plBERT and the decoder, with parallel CPU harmonic preparation |
| Samsung Xclipse 960 in standard mode | The same FP16 matrix tiles with serial harmonic preparation |
| Xclipse in compatibility mode, including the 540 | Strict FP32 generator, FP16 matrix tiles, selected FP32 convolutions and a double-precision inverse transform table |

Adreno and Xclipse compatibility paths also overlap harmonic preparation on the CPU with independent inference work. The existing generator and matrix implementations remain available on other devices and as fallbacks. Results depend on the driver, voice, speech rate and input. The optimizations can change samples and token timing.

## Background reading

The experience and status screens show the actual Android battery-optimization
exemption: Enabled, Not enabled, or Status unavailable. Choose **Edit** to review the instructions at any time.

After setup, Samsung, Xiaomi, Redmi and POCO users and anyone with an explicit
Android background restriction see a one-time explanation if battery optimization
is active. Only **Open settings** opens the Android list (or app details if
unavailable). Select SC Kokoro, disable optimization and return to verify.
Dismissing the explanation keeps reading available. No direct exemption request,
wake lock or foreground service is added.

The adaptive watchdog remains as bounded protection against native failures,
with at most one retry before audio has been delivered. It cannot grant
background execution. Cooperative cancellation, non-overlapping worker
retirement, memory budgets, scratch reclamation and idle cleanup remain enabled.
GPU priority stays low for interface responsiveness. The release setup check
uses two short measurements to select the generator. During playback the
release build retains failure and deadline warnings.
Native startup has a separate 30-second deadline, including process creation.
For developer troubleshooting, see [startup and British-voice testing](docs/STARTUP_TESTING.md)
and [the screen-off capture guide](docs/SCREEN_OFF_DIAGNOSTICS.md).

## Experiments and benchmarks

See [Experimental builds and benchmarking](docs/EXPERIMENTS.md) for TTSBenchmark voice IDs, the optimized preview workflow, a JSON comparison tool and the first Heart silence scaling results.

## Build

Requirements:

- Linux or macOS
- JDK 25 for the Gradle daemon. The app targets Java 17.
- Android SDK matching `compileSdk = 37`
- Android NDK **30.0.16248370** (r30), installed side by side
- CMake, Git, and curl (a connected device is not required to build)

The complete build is available as one command:

```bash
./build_android.sh
```

Its individual steps are:

```bash
export KOKORO_NDK_VERSION=30.0.16248370

./scripts/setup_deps.sh

cd native/kokoro-82m
./scripts/build.sh --release

cd ../../android
./scripts/prepare_assets.sh
./gradlew :app:assembleDebug
```

`prepare_assets.sh` packages the native executable as `libkokoro.so`, packages
`libclblast.so` and `libkokoro_opencl.so`, and copies the kernels and phoneme vocabulary into APK assets.
The private Android service uses the same inference implementation in `libkokoro_service.so`.
This staging is also a Gradle build task, so **Build APK** in Android Studio and
`./gradlew :app:assembleDebug` perform it automatically on a clean checkout.
The neutral OpenCL loader resolves the installed device driver at runtime.
No vendor driver is copied from a build phone or redistributed in the APK.

Use `./build_android.sh preview` for a locally signed, minified test APK named **SC Kokoro 1.0.11**. It uses the release settings and an independent package ID so it can coexist with the Play Store app. The default debug variant is named **SC Kokoro Debug**. See [TEST_FIRST.md](TEST_FIRST.md) for the device checks.

### Release builds and signing

The release build enables R8 code optimization and resource shrinking. Gradle
is allowed to strip native debug symbols during packaging; this matters
particularly for CLBlast. The inference executable is still packaged as an
extractable native library so Android can execute it. Debug builds keep their
usual debuggability. The generated native libraries and Kokoro runtime assets
are ignored by Git and recreated by the build.

For Google Play, use Android Studio's **Build > Generate Signed Bundle / APK**
workflow, choose **Android App Bundle**, and sign it using your private upload
key. Play App Signing handles the distributed app signing key. Signing
credentials and the keystore belong outside this repository and are never
needed for a contributor's debug build. Store the upload key securely and
retain the R8 `mapping.txt` from each release to decode stack traces. Before
publishing, inspect the signed bundle's native library sizes and install a
signed release build to verify voice discovery, model download, synthesis,
switching and cancellation on a device without a debugger.

The current native target is arm64-v8a and requires a device OpenCL driver. The
engine tries any accessible, working OpenCL FP16 device, with GPUs preferred.
Vendor names and preliminary capability checks do not block downloads. After
installation, the app runs a short, silent synthesis through the Android TTS service.
The test runs once per app installation/update or Android build change on all
GPUs. Failure offers **Retry device test** and an optional
link to the less demanding ToBe SAID offline TTS engine. It retains the
downloaded files and does not hide installed voices from other apps.
It does not imply that every OpenCL driver can run Kokoro successfully.

The loader checks standard Android 16 system, Pixel, Mali and PowerVR library
names, including `libOpenCL_system.so` and Pixel wrapper initialization, and
tries another library when a candidate lacks core functions or cannot enumerate
platforms.

Only debug builds expose detailed diagnostic reports and dispatch logs.
The reading estimate comes from the short reference setup test. Ordinary
reading can be faster. For continuous listening, use a reading app
that buffers upcoming passages. Even fast generation can leave gaps if the
app waits for each passage to finish playing before requesting the next one.
The short test does not guarantee sustained performance. See
[compatibility and installation checks](docs/COMPATIBILITY_TESTING.md).

Existing downloads are retained on upgrade and hashed once to migrate to
per-file verification receipts. Open the app once after updating to complete
verification and refresh packaged kernels/vocabulary. No full model download
is required if the existing files are intact.

### Default voice

Open **Default voice** from SC Kokoro's ready screen, or open this engine's
settings from Android text-to-speech settings. The selected voice is used by
apps that do not provide their own Kokoro voice picker. A valid voice selected
explicitly by a client app still takes priority. Settings use Preferences
DataStore; existing onboarding and device-test state migrates automatically
from the earlier `onboarding` SharedPreferences file.

### TTS client package visibility

Applications targeting Android 11 (API 30) or newer that enumerate installed
TTS engines must make the standard TTS service visible in their own manifest:

```xml
<queries>
    <intent>
        <action android:name="android.intent.action.TTS_SERVICE" />
    </intent>
</queries>
```

This declaration belongs to the client application. It is not required when a
client constructs `TextToSpeech` with an already known, explicit engine package.

## Source layout

```text
android/              Minimal system-engine app and Kokoro downloader
native/kokoro-82m/    Kokoro C++/OpenCL inference runtime
scripts/              OpenCL build dependency setup
```

## Licensing

SC Kokoro is distributed under [GPL-3.0-or-later](LICENSE). The native engine
uses [eSpeak NG](https://github.com/espeak-ng/espeak-ng) (GPL-3.0-or-later)
to convert text to phonemes and [Rubber Band](https://github.com/breakfastquay/rubberband)
(GPL-2.0-or-later, used here under GPLv3) for pitch adjustment.

The original Android `TextToSpeechService` integration was based in part on
the voice discovery and synthesis callback architecture of
[VoxSherpa TTS](https://github.com/CodeBySonu95/VoxSherpa-TTS) (GPL-3.0-or-later).
SC Kokoro does not include VoxSherpa’s neural inference engines.

Material from adreno-llms and Kokoro retains its Apache-2.0 terms. Some
eSpeak NG data files have separate licenses. See [`NOTICE`](NOTICE) for
attributions and [`LICENSES/`](LICENSES/) for the license texts.

### Branding and trademarks

The GPL-3.0-or-later license applies to the covered source code, but it does
not grant rights to the Speech Central or SC Kokoro branding. The supplied
gradient background, the launcher icon derived from it, and Labsii Ltd.'s
Speech Central names and branding are excluded from the project's open-source
license and are all rights reserved.

Forks and redistributed builds must replace these reserved assets and must not
present themselves as official Labsii Ltd. or Speech Central products. See
[`BRANDING.md`](BRANDING.md) and [`branding/README.md`](branding/README.md) for
the exact scope. Third-party names and marks remain the property of their
respective owners.

## Adaptive pauses

Use the selected engine package, including any preview or debug suffix. The Android Bundle keys are `<enginePackage>:standalone` (Boolean) and [`<enginePackage>:buffer-until-ms`](docs/ENERGY.md) (Long).

| Client inputs | Pause decision |
| --- | --- |
| Neither key | Trim excess silence at eligible edges, independent of device speed. |
| `standalone` present without a deadline | Start with zero playback buffer and estimate the opening reserve. Both Boolean values behave identically. |
| Deadline, with or without `standalone` | Estimate time left before the client's existing buffer runs out, allowing for the remaining text chunks. |

For an opening request, measure how much audio would remain after the proposed cuts. Subtract the larger of the measured generation time and the estimated cost of another such block using prior speed measurements. Count unplayed audio already emitted in this request, including any extended pauses. Each new request starts from its own timing information.

For an explicit deadline, account for time already spent in the queue, setup and synthesis. The engine estimates outstanding work at 15 text units per second at 1×, using expanded digits, a minimum of 16 units per chunk, the slower of live and learned RTF and a 200 ms allowance per outstanding chunk. Audio in an incomplete file never extends the client's supplied deadline. An elapsed positive timestamp means no reserve. Nonpositive, mistyped or implausible values more than 24 hours ahead count as missing.

### Adaptive decision table

At the first PCM block of each text chunk, estimate the client's reserve after remaining work. For a supplied deadline, project another 30 seconds of wall time using raw generation speed (audio duration / generation time). Projected seconds equal current reserve in seconds plus 30 × (speed − 1). For example, 5 seconds at 0.95× projects to 3.5 seconds and calls for 1.2× internal pauses.

| Projected reserve | Target internal scale | Trim eligible edges |
| --- | ---: | --- |
| More than 15 s | 1.0× | Yes |
| 10 through 15 s | 1.0× | No |
| 5 to under 10 s | 1.1× | No |
| 2 to under 5 s | 1.2× | No |
| Under 2 s | 1.3× | No |

Below one second of immediate cover, always preserve edges even when the forecast is comfortable. There is no lower speed cutoff. Blocks shorter than 1.2 seconds prefer the learned speed, otherwise the current measurement takes priority. With unknown speed the timed path assumes zero change in reserve.

For an opening request, start at 1.3× below 1.1× generation speed, 1.2× from 1.1×, 1.1× from 1.25× and normal trimming from 1.5×. A long opening can need less protection. Use the less protective of the speed recommendation and the table applied to opening cover, keeping the one-second edge safeguard. Unknown speed starts with preserved edges.

Increase protection immediately. For the same caller, backend and rate group, ease by one row on the third consecutive comfortable request. Count each completed request once, even with several chunks. Failed, cancelled or retried requests do not commit recovery. A new opening starts fresh. Ordinary clients with neither timing signal bypass this policy. Setup and power scheduling remain unchanged.

### Internal pauses and edges

The PCM pass targets quiet runs of at least 50 ms, including gaps at commas, with at least 10 ms of activity on both sides within a single block. It looks at 5 ms frames, with absolute peak at most 256 and RMS at most 32 in signed 16-bit audio. The engine extends the middle of the gap and ramps only the inserted samples. It leaves speech samples intact, never extends leading or trailing silence and never waits for another block to detect a gap. For example, a detected 200 ms internal pause can become 260 ms at the maximum setting. A block with no eligible gap gains no time.

When trimming at 1× speech rate, keep up to 50 ms at the start and up to 70 ms at the end for plain text, 90 ms for closing brackets, 110 ms for commas, 170 ms for dashes, 210 ms for colons and 230 ms for semicolons. Limits scale inversely with speech rate, with a minimum limit of 20 ms per side. Preserve sentence-ending tails and joins between native blocks. Never pad a short edge.

Setup supplies the initial speed estimate. Once at least three qualifying samples exist, the next adaptive request uses the median of up to five recent measurements for the same device, driver, backend and reading rate rounded to the nearest 0.1×. History expires after 30 days without a fresh measurement.

Only successful HIGH chunks with at least 1.2 seconds of raw audio qualify. Measurements use audio at the requested rate before any expansion or trimming and exclude Android delivery time. Setup, retries, cancellations and failed requests do not train the policy. The app stores numeric speed samples locally without keeping text or audio.
