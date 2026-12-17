# Pitch checks for SC Kokoro 1.0

Use the same text, rate, and voice for each comparison. Include female and male voices and at least one additional language. Check playback and file synthesis.

- At 100%, the pitch path bypasses both F0 scaling and waveform pitch correction.
- At 98%, 99%, 101% and 102%, small changes should be preserved. Listen for continuity across the neutral point.
- At 76%, 80%, 90%, 110%, 120% and 124%, the engine scales the voiced F0 contour before the decoder and harmonic source. Listen for natural consonants, intonation and pauses.
- At 60%, 75%, 125%, 148% and 150%, the in-model shift stops at 76% or 124%. Rubber Band applies the requested ratio divided by that native ratio. A rejected pitch kernel leaves the full shift to Rubber Band. Values outside 60–150% are clamped. Invalid nonpositive values use neutral pitch.
- Repeat at 115% and above 200% speech rate. Above 200%, tempo processing can still be needed for neutral pitch.
- Include split utterances, cancellation and switching voices. Confirm there is no double pitch shift or leaked setting on the next utterance.

Run `scripts/test_native_f0.sh` and `scripts/test_native_pitch.sh` to check the native curve and waveform processor on the host. Listening on hardware remains necessary.
