# SC Kokoro experimental builds and benchmarking policy

Use **TTSBenchmark**, our companion Android app, to compare implementations inside one installed TTS engine. Version 0.1.10 introduced experimental voice comparisons and 0.1.11 improved them. Standard Android voice discovery and selection are sufficient. No dedicated benchmark API is required.

## Voice identifiers

Use **Heart (Original)** (`af_heart_original`) as the unchanged control for experimental voices. Use the exact format `af_heart_original__experimental_<variant>`. Both underscores before the lowercase word `experimental` matter.

For example, a preview comparing two parallel reductions advertises this group.

```text
af_heart_original
af_heart_original__experimental_norm
af_heart_original__experimental_softmax
```

Heart (Original) shares the `af_heart` pack. Resolve aliases to the **catalog entry** `af_heart_original` so `originalPauses` stays true. For every chunk, preserve leading, internal and trailing silence at 1.0× on both sides, with and without a deadline. If pause handling itself is under test, vary only the declared treatment. Regular Heart remains the app default and the control for production adaptive-pause checks.

Use an explicit mapping of supported labels. An unknown or unavailable variant must never silently select the baseline.

## Device coverage

**A green flag is general. Exclusions must be earned.** Once a feature proves useful and correct, ship it by default wherever its requirements are met. Apply the same capability rules to preview discovery so untested devices can participate.

1. **Define the supported range.** State the minimum capabilities for each platform. Use a generation floor when the limitation follows a generation. Enable portable paths on compatible non-Adreno GPUs by default. Gate specialized instructions on actual support. For example, a portable reduction can run on Xclipse even when an integer dot product variant cannot.
2. **Look for exceptions.** Use a few representative checks, including the low end and a different GPU family where practical. A win on Adreno 840 and a result within noise on 619 support enabling both when compatible. Neither a neutral result nor a missing benchmark establishes harm.
3. **Decide under uncertainty.** Give the cost of withholding a likely gain the same weight as the risk of a slowdown. Use related hardware, driver behavior and the algorithm's requirements to make an informed decision. Record what was measured, what was inferred and why.
4. **Justify exclusions.** A reproducible material slowdown, audio defect, instability or credible technical limitation can justify an exception. Prefer a capability, driver range or platform minimum that explains the problem. Reserve model-specific exceptions for genuinely isolated faults. Record the reason and what would allow the exception to be removed.

Keep runtime capability checks and safe production fallbacks. If a requested experiment cannot run, hide the unsupported variant or report the failed trial. Never count fallback timing as a successful trial of that variant.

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
- In TTSBenchmark select the preview engine and Heart (Original) as the reference. Confirm the full list before starting. Use the same corpus, rate and pitch throughout. Keep the device cool, power state consistent and other speech clients idle. Record the actual test profile, pass count, order, thermal state and any timeouts.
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
python3 scripts/compare_experiments.py /path/to/report.json
```

The reader defaults to `af_heart_original`. For historical regular Heart reports, add `--voice af_heart`. The reader checks matched text and passes and prints aggregates without reproducing test text. It reports first PCM from `firstMs` separately from first speech (`speechMs`). Other report schemas may need an update to the reader.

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

Remove experimental IDs, temporary logging, unused implementations and test-only configuration before release. Apply the [device coverage policy](#device-coverage) when integrating the successful path into ordinary synthesis. Recheck the installed voice list, default selection, setup and cancellation. Benchmark the resulting build again. For silence scaling, exercise both an ample and a tight playback budget using the [device checks](../TEST_FIRST.md#adaptive-pause-checks). With neither timing signal the engine trims edges and can shorten eligible pauses at 0.85×. A plain serial export cannot exercise adaptive expansion. Compare the same input using generation WPM as well as playable duration.
