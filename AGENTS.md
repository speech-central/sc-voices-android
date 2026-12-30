# SC Kokoro

For experimental builds, voice variants, benchmarks or performance comparisons, read
[docs/EXPERIMENTS.md](docs/EXPERIMENTS.md) first. TTSBenchmark uses
`<original_voice_id>__experimental_<variant>` in a single optimized preview APK.
Keep the original voice as the baseline. Do not ship experimental IDs in production.

For adaptive playback timing, see [Adaptive pauses](README.md#adaptive-pauses)
and [the deadline contract](docs/ENERGY.md). See [TEST_FIRST.md](TEST_FIRST.md)
for device checks.
