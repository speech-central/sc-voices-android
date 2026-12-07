> Historical beta notes. The regular version selects the runtime automatically and has no manual runtime switch.

> Historical notes for diagnostic build 54. For this beta, follow BETA_TESTING.md.

# Experimental service: 0.6.34-diag2 (54)

## What to install and where to find it

Open this archive's `android` directory in Android Studio, let Gradle sync, then
build/install as usual. The build stages both native hosts automatically using
NDK 30.0.16248370. No model redownload is needed for an update installed with the
same signing key. This ZIP contains source, not a signed APK or AAB.

Confirm **0.6.34-diag2 (54)** in copied diagnostics. The main screen always has a
**Compatibility testing** card with **Experimental Android service**, including
on previously working devices. It is disabled only while settings load or a test runs.

1. Stop reading in other apps.
2. With the switch off, press **Test speech and copy diagnostics** and save the report.
3. Turn **Experimental Android service** on. A short silent test runs if models are installed.
4. Press **Test speech and copy diagnostics** to capture the selected path's report.
5. Try regular reading, Stop, another request, US/GB voice change, and background playback.
6. Turn the switch off to restore the executable path. Stop reading before switching modes.

The switch affects subsequent system TTS requests from other apps. Active requests
retain their original mode. If Android has not yet delivered a settings update to
the TTS service, the explicit in-app test passes its chosen mode with a private token.
An unavailable or failing service path reports failure; it never silently uses the executable.

## What this test can establish

If executable enumeration fails but Android-service synthesis passes, the service
host resolves the failure for that device/firmware and tested voice. It does not
establish support for all Samsung GPUs or Android 17. If both fail, their reports
identify the selected host and last native stages. A modified integration's failure
alone is not proof of an upstream adreno-llms defect. An unmodified upstream/Edgi
comparison remains optional follow-up evidence, not required to use this app.

The normal initialization path now attempts real model work after context/queue
creation; it no longer rejects solely on synthetic FP16 tests or advertised flags.
The old standalone --device-info probe remains available for manual investigation,
but the UI never runs it before or uses it to veto real speech.

## Lifecycle

The private `:kokoro_inference` service is not exported and is not a foreground or
isolated-UID service. It retains ordinary app-process native loading. It runs one
native lifetime, then exits its own process. The client retains a Binder death link
and three pipe endpoints. The service also observes the client's Binder death.
Cancellation first uses the normal protocol; timeout kills the owned worker process.
Replacement waits for confirmed process/Binder death, not an early EXITING message.
Default executable startup and vendor search environment are retained.

Only whitelisted NNOPT settings enter the JNI host. LD_LIBRARY_PATH, LD_PRELOAD and
linker configuration overrides are not transplanted from the executable. The service
library statically links private dependencies and exports only its JNI entry point.

## Validation performed

- NDK 30.0.16248370 ARM64 Release build: executable and JNI service library succeeded.
- ELF check: service exports only nativeRun, needs libc/libm/libdl, no RPATH/RUNPATH
  and no DT_NEEDED dependency on bundled OpenCL/CLBlast/C++ libraries.
- All application and test Kotlin sources compiled against Android API 37.0 and
  actual Material/AndroidX dependencies. R and BuildConfig were generated stand-ins.
- 34 focused JVM tests passed: session ownership/cancellation/reuse/deadlines,
  runtime routing/failure, protocol, probe parsing and diagnostic capture.
- Native loader's 10 mocked provider cases, device-limit checks and native protocol/
  cancellation tests passed.
- Five native bridge scenarios passed using a fake JNI interface and fake inference:
  normal pipe/argument transport, invalid directory, invalid environment,
  inference exception, invalid descriptors.

A pre-existing test race was corrected to wait for the aborted startup executor's
cleanup after fake process exit. The production refusal to overlap startup remains.

Not validated here: full Gradle APK/AAB/resource packaging (Gradle network access
was unavailable), real Android Binder lifecycle, or real GPU inference. The Kotlin
compile and host fixtures do not substitute for a device test. Treat this as an
opt-in diagnostic build, not a production promotion.
