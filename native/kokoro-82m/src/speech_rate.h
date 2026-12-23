// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <cmath>
#include <vector>

namespace speech_rate {
constexpr float articulationRate = 1.35f;
constexpr int frameLimit = 600;

struct Timing {
    int decoder;
    int generator;
    bool compress() const { return generator < decoder; }
};

// Preserve the engine's one-frame minimum and rounding carry. Compute the
// requested length independently of the more detailed decoder alignment.
inline int scaleDurations(std::vector<int>& durations, float rate) {
    double carry = 0.0;
    int total = 0;
    for (int& duration : durations) {
        const double scaled = double(duration) / rate + carry;
        if (scaled <= 1.0) {
            duration = 1;
            carry = 0.0;
        } else {
            duration = int(std::floor(scaled + 0.5));
            carry = scaled - duration;
        }
        total += duration;
    }
    return total;
}

inline Timing schedule(std::vector<int>& durations, float rate, bool canCompress) {
    rate = std::isfinite(rate) ? std::clamp(rate, 0.5f, 2.0f) : 1.0f;
    if (canCompress && rate > articulationRate) {
        auto aligned = durations;
        const int target = scaleDurations(durations, rate);
        const int frames = scaleDurations(aligned, articulationRate);
        // Don't introduce extra splits on long phrases or stretch a shorter
        // alignment when the two rounding carries happen to cross.
        if (frames <= frameLimit && frames >= target) {
            durations.swap(aligned);
            return {frames, target};
        }
        return {target, target};
    }
    const int frames = scaleDurations(durations, rate);
    return {frames, frames};
}
} // namespace speech_rate
