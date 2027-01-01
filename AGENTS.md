# SC Kokoro

For experiments, benchmarks and rollout decisions, read
[docs/EXPERIMENTS.md](docs/EXPERIMENTS.md) first.

- Use **Heart (Original)** (`af_heart_original`) as the unchanged control. Advertise
  `af_heart_original__experimental_<variant>` in one optimized preview APK.
  Preserve original pauses on both sides. Keep experimental IDs out of production.
- Screen with Fast and confirm close decisions on broader text using Quick
  when practical. Rotate order and inspect individual passes before pooling.
  Compare GWPM on matched text, per-request duration changes and audio quality.
  Test combinations against the strongest individual change.
- **A green flag is general. Exclusions must be earned.** Enable a successful
  feature across compatible devices. Use representative checks to find exceptions.
  Missing measurements and differences within timing noise are insufficient
  reasons to exclude a device.
- Define the minimum supported capability or generation per platform and a
  general policy for non-Adreno GPUs. Prefer justified ranges over model lists.
  For untested hardware, document the inference and weigh missed gains as
  seriously as potential regressions. Preserve correctness and working fallbacks.

For adaptive playback timing, see [Adaptive pauses](README.md#adaptive-pauses)
and [the deadline contract](docs/ENERGY.md). See [TEST_FIRST.md](TEST_FIRST.md)
for device checks.
