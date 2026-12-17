// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace nnopt_tts {
inline float effective_pitch(float requested) {
    if (!std::isfinite(requested) || requested <= 0.f) return 1.f;
    return std::clamp(requested, 0.60f, 1.50f);
}

// time_ratio is output/input duration. Neutral pitch and tempo bypass allocation.
// Returns false on cancellation; pcm is unchanged until processing succeeds.
bool adjust_audio(std::vector<int16_t>& pcm, float pitch, double time_ratio,
                 bool (*cancelled)());
}
