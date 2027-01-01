# SC Kokoro

**Now available on Google Play — [Download SC Kokoro](https://play.google.com/store/apps/details?id=com.labsii.voices).**

SC Kokoro is an Android system text-to-speech engine. It runs the full Kokoro-82M model on your device’s GPU using its own highly optimized OpenCL inference engine.
Our implementation started as a fork of [a8nova/adreno-llms](https://github.com/a8nova/adreno-llms) and has since evolved independently, with substantial architectural changes and optimizations specifically for Android text-to-speech engine.

> In our benchmark, SC Kokoro generates speech at **up to 17.8× real time across a mix of typical sentence lengths on the Samsung Galaxy S26 Ultra**. It also achieved **real-time speech generation on the Adreno 619**.

For [benchmarking](#experiments-and-benchmarks) we use **Heart (Original)** (`af_heart_original`) at the default speech rate and pitch (both 1.0×). It preserves the model’s original pauses and audio edges. These settings should be in line with most published Kokoro benchmarks that use default parameters. Check the text, timing method and silence handling before comparing results.

SC Kokoro installs 41 voices for English (US and UK), Spanish, French, Hindi, Italian and Brazilian Portuguese. They share one model and are available offline after setup. Use **Choose voice** to change the default narrator.

**Development of SC Kokoro is funded entirely by revenue from Speech Central.** If you find SC Kokoro useful, please consider supporting [Speech Central](https://play.google.com/store/apps/details?id=com.labsiisoftware.speechcentral).

The application and Android TTS engine are named **SC Kokoro**. Version **1.0.13** uses Android version code **122** and the package ID `com.labsii.voices`.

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

Use **Heart (Original)** (`af_heart_original`) as the experimental control so adaptive pause processing cannot change the comparison. Compare generation words per minute (GWPM) on identical text alongside the real-time multiplier. Longer pauses can raise the multiplier without making synthesis faster. Successful features apply across compatible devices by default. See [Experimental builds and benchmarking](docs/EXPERIMENTS.md) for voice IDs, device coverage, exceptions and the JSON comparison tool.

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

Use `./build_android.sh preview` for a locally signed, minified test APK named **SC Kokoro 1.0.13**. It uses the release settings and an independent package ID so it can coexist with the Play Store app. The default debug variant is named **SC Kokoro Debug**. See [TEST_FIRST.md](TEST_FIRST.md) for the device checks.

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

Select **Heart (Original)** (`af_heart_original`) for untrimmed audio. It uses the same pack as Heart and preserves leading, internal and trailing silence at 1.0× for every chunk, including timed playback. Speech rate and pitch still apply. For benchmarks record the voice ID, rate, pitch, generated audio duration and synthesis time. Retained silence counts toward audio duration.


SC Kokoro chooses pause timing per text chunk. The requested speech rate and pitch remain unchanged. A scale of 0.85× shortens eligible silences by about 15%. A scale of 1.3× extends eligible internal silences by 30%. Both refer to the duration of the pause itself.

Use the selected engine package, including any preview or debug suffix. The Android Bundle keys are `<enginePackage>:standalone` (Boolean) and [`<enginePackage>:buffer-until-ms`](docs/ENERGY.md) (Long).

| Client inputs | Pause decision |
| --- | --- |
| Neither key | Trim eligible edges. Allow 0.85× when speed permits. Never extend pauses. |
| Either Boolean value without a deadline | Start with zero playback buffer. Estimate opening cover using the audio already emitted in this request. |
| Deadline, with or without the Boolean | Account for elapsed time and estimated remaining work before projecting the reserve. |

### Timing measurements

The **reference speed** is the number of seconds of ordinarily trimmed audio generated per second of synthesis. Reference audio includes the usual leading trim and continuation limits, with silence at 1.0×. Every path counts those samples independently of the delivered output. This prevents added silence from making a slow device appear faster.

- The raw measurement covers all PCM at the requested speech rate, before trimming. It helps estimate remaining synthesis work. GPU scheduling and the watchdog retain their separate model timing measurements.
- The reference measurement determines the speed tier. At the first PCM of each text chunk the engine compares the current reference speed to its learned median and uses the slower value. Short headings below 1.2 s of reference audio prefer prior estimates. When HIGH history is available it supplies the capability estimate during deliberate LOW operation.
- Only delivered samples count toward the opening playback buffer, including any restored suffix from an earlier block. A pending file never extends the supplied deadline.

The engine uses separate rolling medians for raw and reference speed. Each requires at least three qualifying HIGH chunks and retains at most five, grouped by device, driver, backend and speech rate rounded to 0.1×. A setup estimate adjusted for the requested rate supplies the initial fallback. A reference history, a setup estimate of at least 3× or a current full-length measurement is needed to enable compression. Unknown speed retains normal trimming for ordinary clients. Successful HIGH chunks need at least 1.2 s of raw audio. Measurements exclude Android delivery time. Setup, retries, cancellation and failed requests do not train the policy. Locally stored numeric history expires after 30 days without a fresh measurement. No text or audio is stored.

### Adaptive decision table

Compression starts at a reference speed of 1.08×. A reader already using compression can retain it down to 1.05× if the reserve permits. These thresholds are provisional.

For opening requests, take unplayed audio already emitted, add the current reference duration and subtract the larger of actual synthesis time and estimated cost at the prior reference speed. Use this cover directly.

For deadline requests, subtract time already spent and estimated remaining work. The estimate uses 15 text units per second at 1×, expanded digits, a minimum of 16 units per chunk, the slower of live and learned raw speed and a 200 ms allowance per outstanding chunk. Project 30 seconds ahead by adding 30 × (reference speed − 1) seconds to the remaining budget. For example, 5 s at 0.95× projects to 3.5 s. Unknown speed adds zero. Elapsed deadlines indicate an empty buffer. Nonpositive timestamps, invalid types or values more than 24 hours ahead count as missing.

The table gives the target before recovery. **Trim** means ordinary edge cuts at 1.0×. **Keep** means preserve both edges at 1.0×. **Shorten** means trim and use 0.85× when eligible, otherwise trim. All expansion levels preserve both edges.

| Opening cover or projected reserve | ≥3× | 2–<3× | 1.5–<2× | 1.2–<1.5× | 1.08–<1.2× | <1.08× |
| --- | --- | --- | --- | --- | --- | --- |
| Over 15 s | Shorten | Shorten | Shorten | Shorten | Shorten | Trim¹ |
| 10–15 s | Shorten | Shorten | Shorten | Keep | Keep | Keep |
| 5–<10 s | Shorten | Shorten | Shorten | 1.1× | 1.1× | 1.1× |
| 2–<5 s | Shorten | Shorten | Keep | 1.1× | 1.2× | 1.2× |
| Under 2 s | Shorten | Trim | Keep | 1.1× | 1.2× | 1.3× |

¹ The 1.05× retention rule applies here. An opening without a speed estimate preserves both edges when cover is at most 15 s.

A deadline with less than one second of immediate budget preserves edges below 2×. If the remaining budget is already exhausted, even after accounting for outstanding work, protect edges on any hardware and allow the full expansion range according to the projected reserve. Starting from rest without a deadline does not trigger that override.

Increase protection immediately. For the same caller, backend and rate group with deadlines, ease by one step on the third consecutive comfortable request, subject to the current speed cap. Count a completed request only once, even with multiple chunks. Failed, cancelled or retried requests never advance recovery. An opening starts a new reserve estimate.

### Internal pauses and edges

At speech rate 1×, trimming keeps up to 50 ms at the start and up to 70 ms at the end for plain continuations, 90 ms for closing brackets, 110 ms for commas, 170 ms for dashes, 210 ms for colons and 230 ms for semicolons. Limits scale inversely with speech rate with a minimum of 20 ms per side. Ordinary trimming preserves sentence-ending tails. A short edge is never padded.

For compression, identify continuous near-zero runs of at least 200 ms with absolute amplitude at most 327 in signed 16-bit PCM. Check the entire region being removed with the stricter 5 ms silence detector (peak at most 256 and RMS at most 32). Remove about 15% from the middle of an eligible internal run with a 2 ms blend. A long sentence-ending tail may also be shortened near a zero sample. Restore its held suffix verbatim if another native block follows. Leave block heads, short gaps and continuation tail limits alone. A single decision applies throughout the text chunk.

For expansion, use the stricter detector for gaps of at least 50 ms with 10 ms of activity on both sides in one block. Extend the middle of each qualifying gap, ramping only inserted samples. A 200 ms internal gap can become 260 ms. Edges never receive extra silence. With no qualifying gap, expansion adds no time.
