> Historical beta notes. The regular version selects the runtime automatically and has no manual runtime switch.

# Beta 0.6.35-beta1 (55)

Build/sign the Android project with the existing app key and upload the AAB to the
Google Play testing track. This archive does not include a signed APK/AAB, and no
Play upload has been performed here.

Automatic selection is initially enabled, including for users upgrading from the
diagnostic version. After model installation, or when a saved test is stale for the
current app install/firmware, opening the app runs a real standard-runtime test.
If it passes, the service runtime is not tried. If it fails, its completed request
and confirmed worker retirement gate a single service test. Success is saved with
the test generation and renderer in one DataStore transaction. Subsequent ordinary
TTS requests use the saved runtime; ordinary reading never runs the fallback tests.

An interrupted test, a test that did not enter our own TTS service, or unresolved
startup/retirement does not prove incompatibility and cannot trigger fallback.
A timeout can be retried on the other host only after actual completion/retirement.
If both hosts fail, both reports remain in the copied diagnostics. Voices stay
advertised and the ToBe SAID recommendation remains available.

## Device test

1. Install the update, stop other reading and open SC Kokoro.
2. Leave automatic selection enabled. On a working Adreno device, expect
   `Successful runtime: executable` and exactly one attempt in diagnostics.
3. On affected Samsung devices, expect an executable failure followed by a service
   attempt. If successful, status shows `Automatic: Android service — speech verified`.
4. Press **Test speech and copy diagnostics** to repeat the full automatic selection
   and collect both reports. This explicitly retests the standard runtime first.
5. Close/reopen the app and test speech from a controller: successful selection should persist.
6. Test Stop, another request, voice changes, and background reading. The beta manual
   switch can force either path; **Use automatic selection** restores the automatic policy.

The app must be opened to perform compatibility selection; this build does not launch
UI tests from a background TTS request. Allow the first automatic test to complete
before testing from another app.

## Validation and limits

Native ARM64 Release executable and JNI shared-library builds succeeded using NDK
30.0.16248370. All app/test Kotlin sources compiled against API 37 and actual AndroidX/
Material jars (generated R/BuildConfig stand-ins). 41 focused JVM tests passed,
including standard success, fallback success, dual failure, cancellation, manual
selection, bounded evidence, and retirement gating. Prior diagnostic-build native
loader/control/JNI transport fixtures cover unchanged native logic.

Full Gradle APK/AAB packaging and physical-device automatic fallback have not been
verified here. The previous manual-service build was confirmed on the user's Tab
A9+; that does not establish success on Exynos or Android 17. Keep this on a testing
track until affected-device reports and lifecycle testing justify promotion.
