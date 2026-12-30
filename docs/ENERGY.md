# Background reading and automatic power selection

## Contract for Speech Central

Power selection accepts an optional Android Bundle **Long** containing the absolute time in milliseconds at which contiguous, playable audio will run out. Use `SystemClock.elapsedRealtime()`. This clock includes time asleep. Make a new bundle for each request. Use the package of the selected engine.

| Engine | Bundle key |
| --- | --- |
| Play release | `com.labsii.voices:buffer-until-ms` |
| Preview | `com.labsii.voices.preview:buffer-until-ms` |
| Debug | `com.labsii.voices.debug:buffer-until-ms` |

```kotlin
// Snapshot the remaining playable duration and its timestamp together.
// Subtract already played samples and convert to wall time at actual playback speed.
val params = Bundle()
if (inBackground && bufferingAhead && playableWallMs > 0L) {
    params.putLong("$enginePackage:buffer-until-ms", snapshotElapsedMs + playableWallMs)
}
tts.synthesizeToFile(text, params, outputFile, utteranceId)
```

Send one request at a time. Exclude the pending file, downloads, gaps in the queue and future unrendered text. Apply any playback speed adjustment outside Kokoro once. If the audio already reflects a synthesis rate, use its resulting duration. The timestamp includes no extra padding. SC Kokoro owns the safety allowance and accounts for queue delay, preparation and prior chunks. Omit the key when foregrounded or when an immediate response is needed. Missing, nonpositive, expired, incorrectly typed or implausibly distant values cannot request LOW. The 24-hour upper bound catches wall-clock timestamps. The earlier preview's integer mode key has no effect.

On a seek, stop, or change of playback rate that invalidates the timestamp, cancel affected work and submit a fresh request if needed. There is no deadline update channel for an outstanding request. A complete file is needed by the deadline. The engine never stops speech just because the deadline has elapsed.

The same timestamp guides [adaptive pauses](../README.md#adaptive-pauses) even while the display is on. An elapsed deadline indicates an empty buffer. Either value of `<enginePackage>:standalone` without a deadline starts an opening buffer estimate. That key alone never enables LOW. Added silence counts toward playable duration after delivery. The engine always learns GPU cost from the original audio.

## How the engine chooses

1. Setup and recovery requests use HIGH. Interactive spoken accessibility also keeps HIGH, including under thermal pressure. The engine checks touch exploration or enabled spoken feedback services when a thermal override could matter.
2. HIGH is the ordinary fallback. Severe or higher Android thermal status activates NORMAL as the fallback. The latch clears below moderate. This is an experimental thermal policy. NORMAL is a dynamic preference with no verified cooling benefit.
3. For LOW the device must be non-interactive, the keyguard showing and the default display in STATE_OFF. A lit lock screen, always-on display, unavailable signal or disabled lock screen cannot qualify. The engine reads these signals itself.
4. A future deadline must accommodate a conservative estimate of **all remaining chunks** plus reserve. The engine checks again before every Android text chunk. Work already sent to the native worker can finish under its original hint. Android can queue other clients while one command is running. This is cooperative scheduling with no promise of immediate preemption.

## Cost estimates and safeguards

The service keeps HIGH samples in memory and reloads matching LOW and duration windows on configuration changes. Each valid observation measures generation time over model audio duration, excluding time in Android audio delivery. Above 2×, the engine reverses post-processing compression before recording the ratio. It estimates duration from expanded text size, actual duration per unit and model rate. Very short audio, failed, retried, cancelled and device-test observations stay out of the estimate. Only accepted LOW runs with eligible conditions at both ends can teach LOW speed. A slow observation affects the next prediction immediately.

Without reliable history, two usable HIGH chunks establish a baseline. LOW starts at 4× HIGH cost. After one clean LOW chunk, half the gap to that initial estimate remains if the measured cost is lower. After two, measured cost takes over. The larger of the latest and upper-percentile costs in the last twelve samples protects against slowdowns. Three usable LOW samples and three matching text duration samples permit a warm start. A late or interrupted LOW clears that estimate and requires three qualifying HIGH chunks.

The app stores numeric timing windows privately for up to 30 days since the last update per entry. GPU cost is shared across voices with matching backend, driver, OS build, generator profile, rate and pitch group. Small variations within 15% of the reference rate and 0.15 of the reference pitch share calibration. Each prediction still uses the current model rate. Text expansion stays separate by voice and timing group. No text or audio is saved by this policy. Android 15 and later can also receive an optional power efficiency hint for the native inference thread after the first measured chunk per mode.

The starting reserve is one second plus a wake allowance of 12% of predicted generation time, capped at 2.5 seconds, and a variability allowance. Variability starts at 35% and becomes 22% after calibration. It increases under thermal pressure. Battery Saver or Android's low-battery indicator while unplugged reduces only the calibrated variability allowance by 15%. The signals do not stack. These are provisional tuning values.

Short chunks use a minimum estimate of 16 units and remain eligible for LOW. Unusually large inputs and commands estimated above 30 seconds at LOW use the fallback. This limit applies to a prediction, so actual latency can exceed it. A device can use LOW temporarily even when it cannot sustain playback in LOW. As the buffer shrinks, the next command returns to the faster path. The existing synthesis watchdog remains separate and keeps a history for each applied mode.

### Protecting narration during LOW

When HIGH can sustain at least 1.08× reference speed, the scheduler checks that LOW would leave enough time to avoid a change in pause cadence. It reserves at least two seconds after predicted work. For HIGH speeds below 1.5× it also allows enough reserve to project over 15 seconds at HIGH across the next 30 seconds. The ordinary safety margin still applies if larger. A decision marked `cadence` returns to HIGH or the thermal NORMAL fallback. Slower devices retain the existing LOW eligibility checks. A deliberate LOW sample never trains the HIGH reference speed. The current deadline and estimated remaining work can still override compression.

## GPU support

The v3 worker advertises `energy=2`. SAY and SAYV keep their original frames. SAYE and SAYVE carry the internal hint after pitch. Their terminal frame includes the applied code (0, 1 or 2). The worker applies the hint on its existing OpenCL context and restores HIGH on completion, cancellation and error. A failed restoration must succeed before another synthesis or the worker is discarded. A missing Qualcomm extension, unavailable setter, older worker or rejected hint keeps the original behavior. A successful setter does not prove the GPU ran at a particular clock.

The [simulator](../scripts/diagnostics/buffer-lab/README.md) uses an additional private reply callback in the minified preview. Production has no such callback. Speech Central does not need a callback or screen-state permissions for this feature.

## Evidence behind the battery estimate

On an unplugged SM-X210 with Adreno 619, Power Lab 3 measured two LOW and two HIGH blocks, screen off, with identical speech volume and elapsed time. Each block generated 62.475 seconds of audio over about 171.2 seconds, with HIGH waiting between passages. Mean whole-device cost was 19.508 mWh at LOW and 24.046 mWh at HIGH, an estimated 18.9% reduction. Paired estimates were 14.7% and 23.1%. The app rounds this to up to 20% with a controlled-test qualification.

These were silent generation tests including pauses and a wake lock. They did not measure continuous Speech Central playback. LOW reached about 0.38× on this tablet and cannot sustain 1× playback here. A faster device may keep up, but its savings need separate measurement. Compare energy at matched output and elapsed time. Avoid interpreting instantaneous current alone as a saving.
