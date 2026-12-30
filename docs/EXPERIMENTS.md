# SC Kokoro experimental builds and benchmarking policy

Use **TTSBenchmark**, our companion Android app, to compare implementations inside one installed TTS engine. Version 0.1.10 introduced experimental voice comparisons and 0.1.11 improved them. Standard Android voice discovery and selection are sufficient. No dedicated benchmark API is required.

## Voice identifiers

Use the exact format `<original_voice_id>__experimental_<variant>`. Both underscores before the lowercase word `experimental` matter. Use Heart (`af_heart`) unless the experiment needs another voice. Keep the original identifier and its behavior unchanged as the baseline.

For example, the first silence experiment advertised these four voices.

```text
af_heart
af_heart__experimental_0.8f
af_heart__experimental_1.1f
af_heart__experimental_1.3f
```

Here the plain voice is 1.0. Variant labels can also name algorithms, native kernels or entire processing paths. Use an explicit mapping of supported labels. An unknown variant must never silently select the baseline.

## Implement a comparison

1. Start from the current GitHub source unless directed otherwise. Record the base commit and the engine and benchmark versions. Keep the experimental patch with the run so it can be reproduced.
2. In the experimental preview, advertise variants in `AdrenoTtsService.onGetVoices` only when their base voice is installed. Ensure `onIsValidVoiceName` and `onLoadVoice` accept exactly those identifiers.
3. Resolve the identifier in `onSynthesizeText` **before** ordinary default-voice fallback. Route the base ID through normal voice selection and the variant through the current request. Share the voice pack, weights, phonemizer and pronunciation resources. Never pass a suffixed ID to a model-file lookup.
4. Keep unrelated configuration identical, including pitch, rate, backend and power policy. Avoid process-wide flags and persistent settings. When a worker or kernel needs a different configuration, key its reuse accordingly. Isolate learned state that would bias the next variant.
5. Check original → variant → original, then switch directly between variants. Test cancellation followed by a baseline request. Verify the selected path in diagnostics before timing it. Keep logging overhead negligible and comparable across all paths.
6. Prefer a single APK with all variants. Voice selection usually eliminates the need for duplicate model files, new settings, switches or multiple APKs.

## Build and run

- Follow the [build instructions](../README.md#build) and use `./build_android.sh preview`. The preview package `com.labsii.voices.preview` coexists with the production app. Use release-optimized native code and production-equivalent compilation settings. Never measure performance with an unoptimized native debug build.
- Install `android/app/build/outputs/apk/preview/app-preview.apk`, finish setup and confirm that the baseline and all expected variants are available. A normal production candidate does not advertise these aliases.
- In TTSBenchmark use the experimental voice comparison with the preview engine and the original voice. Confirm the full list before starting. Use the same corpus, rate and pitch throughout. Keep the device cool, power state consistent and other speech clients idle. Record the actual test profile, pass count, order, thermal state and any timeouts.
- Warm each path comparably and rotate order across passes. Inspect per-pass variation and short versus long sentences. For energy comparisons, use a controlled workload with comparable starting temperatures and cooldowns. A serial timing report alone cannot establish energy savings.
- Export the JSON. For quality checks listen to matched samples, especially boundaries, breaths, consonants and long passages. When the report contains no WAVs, obtain audio separately. Avoid committing private test text or recordings.

## Read a result

Compare wall time for identical input, generation words per minute, generated duration, time to first audio, time to first speech and the distribution of completion times. Check quality, thermal and energy effects separately. A change that lengthens playback can buy the next request more time even when the device processes exactly the same number of words per second.

| Metric | Calculation across matching completed passes |
| --- | --- |
| Generation WPM | 60 × input words / wall seconds |
| Playback multiplier | Audio seconds / wall seconds |
| Real-time factor (RTF) | Wall seconds / audio seconds |
| Multiplier excluding edges | Sum of duration minus leading and trailing silence / wall seconds |
| Net playback time gained relative to baseline | Change in audio seconds minus change in wall seconds |

Use ratios of totals. Separate leading, trailing and internal silence. An average above 1× cannot establish gap-free playback or guarantee the next file will arrive in time. Validate under the real controller with its deadlines and measure underruns.

For compatible Versions serial JSON, use the standard-library reader from the repository root.

```sh
python3 scripts/compare_experiments.py /path/to/report.json --voice af_heart
```

The reader checks matched text and passes and prints aggregates without reproducing test text. It reports first PCM from `firstMs` separately from first speech (`speechMs`). Other report schemas may need an update to the reader.

## First experiment — Heart silence scaling

The native SC Kokoro implementation does not directly expose Sherpa-ONNX's `setSilenceScale()`. The experiment scaled silence in generated PCM before the usual pause processing. The question was whether longer natural pauses could help slower devices avoid underruns at little additional cost.

The 2026-12-30 SM-X210 report used Android 16, engine 1.0.10 (119), TTSBenchmark 0.1.10, English 1, Versions — Fast, Serial. A shared client warmed each selected voice before each pass. Four passes with a shuffled start and cyclic rotation yielded 32 requests per voice.

| Scale | Wall s | Audio s | Internal silence s | Active s | WPM | Playback × | Excluding edges × |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 0.8 | 188.99 | 192.17 | 33.16 | 138.70 | 166.36 | 1.017 | 0.909 |
| Original | 188.84 | 204.10 | 39.56 | 139.02 | 166.49 | 1.081 | 0.946 |
| 1.1 | 189.10 | 210.06 | 42.64 | 139.78 | 166.26 | 1.111 | 0.965 |
| 1.3 | 188.60 | 221.99 | 50.70 | 139.28 | 166.70 | 1.177 | 1.007 |

The 1.3 variant gained 11.14 seconds of measured internal silence over the baseline. Generation throughput was nearly unchanged. This is evidence for a playback-time trade-off on this device. The experiment also affected edge lengths. Its results do not measure the adaptive, internal-only production implementation. The serial report contained no WAV files.

## Promote a successful experiment

Remove experimental IDs, temporary logging, unused implementations and test-only configuration before release. Integrate the successful path into ordinary synthesis. Recheck the installed voice list, default selection, setup and cancellation. Benchmark the resulting build again. For silence scaling, exercise both an ample and a tight playback budget using the [device checks](../TEST_FIRST.md#adaptive-pause-checks). With neither timing signal the engine trims edges and can shorten eligible pauses at 0.85×. A plain serial export cannot exercise adaptive expansion. Compare the same input using generation WPM as well as playable duration.
