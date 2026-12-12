// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#include "pitch_shift.h"
#include <cassert>
#include <chrono>
#include <iostream>
#include <limits>

static int checks = 0, cancel_at = 0;
static bool cancelled() { return cancel_at > 0 && ++checks >= cancel_at; }
static std::vector<int16_t> tone(size_t size) {
    std::vector<int16_t> pcm(size);
    for (size_t i = 0; i < size; ++i)
        pcm[i] = int16_t(12000 * std::sin(2 * 3.141592653589793 * 220 * i / 24000));
    return pcm;
}
static double frequency(const std::vector<int16_t>& pcm) {
    size_t crossings = 0, begin = pcm.size() / 4, end = 3 * pcm.size() / 4;
    for (size_t i = begin + 1; i < end; ++i)
        if (pcm[i - 1] <= 0 && pcm[i] > 0) ++crossings;
    return crossings * 24000.0 / (end - begin);
}
int main() {
    using namespace nnopt_tts;
    for (float p : {0.98f, 0.999999f, 1.f, 1.00001f, 1.02f,
                    std::numeric_limits<float>::quiet_NaN(), -1.f, 0.f}) {
        auto pcm = tone(48000), original = pcm;
        const auto* data = pcm.data();
        assert(effective_pitch(p) == 1.f);
        assert(adjust_audio(pcm, effective_pitch(p), 1.0, cancelled));
        assert(pcm == original && pcm.data() == data);
    }
    assert(effective_pitch(0.5f) == 0.76f && effective_pitch(2.f) == 1.24f);
    assert(effective_pitch(1.02001f) == 1.02001f);
    assert(effective_pitch(0.97999f) == 0.97999f);
    const auto started = std::chrono::steady_clock::now();
    for (float p : {0.76f, 0.9f, 0.979f, 1.021f, 1.1f, 1.24f}) {
        auto pcm = tone(48000);
        assert(adjust_audio(pcm, p, 1.0, cancelled));
        assert(pcm.size() == 48000);
        const double hz = frequency(pcm);
        assert(std::abs(hz - 220 * p) < 4.0);
        std::cout << "ratio=" << p << " measuredHz=" << hz << '\n';
    }
    for (size_t length : {size_t(1), size_t(240), size_t(1023), size_t(1024), size_t(1025), size_t(1440000)}) {
        for (float p : {0.76f, 1.24f}) {
            auto pcm = tone(length);
            assert(adjust_audio(pcm, p, 1.0, cancelled));
            assert(pcm.size() == length);
        }
    }
    // Combined pitch and tempo use one pass and retain independent controls.
    for (float p : {0.76f, 1.f, 1.24f}) {
        for (double ratio : {2.0 / 2.01, 0.8, 2.0 / 3.0, 0.5, 1.0 / 3.0}) {
            auto pcm = tone(48001);
            assert(adjust_audio(pcm, p, ratio, cancelled));
            assert(pcm.size() == size_t(std::llround(48001 * ratio)));
            assert(std::abs(frequency(pcm) - 220 * p) < 5.0);
        }
    }
    for (size_t len : {1, 63, 240, 2049, 4095, 4097}) {
        auto pcm = tone(len);
        assert(adjust_audio(pcm, 1.f, 1.0/3.0, cancelled));
        assert(pcm.size() == std::max<size_t>(1, std::llround(len/3.0)));
    }
    std::vector<int16_t> silence(24000);
    assert(adjust_audio(silence, 1.24f, 1.0, cancelled));
    for (auto sample : silence) assert(sample == 0);
    for (int stop : {1, 10, 55, 70}) {
        checks = 0; cancel_at = stop;
        auto pcm = tone(48000), original = pcm;
        assert(!adjust_audio(pcm, 0.76f, 0.5, cancelled));
        assert(pcm == original);
    }
    cancel_at = 0;
    auto next = tone(48000);
    assert(adjust_audio(next, 1.24f, 1.0, cancelled));
    const double seconds = std::chrono::duration<double>(std::chrono::steady_clock::now() - started).count();
    std::cout << "Pitch ratio, duration, neutral bypass, silence, bounds and cancellation passed ("
              << seconds << " s host test time)\n";
}
