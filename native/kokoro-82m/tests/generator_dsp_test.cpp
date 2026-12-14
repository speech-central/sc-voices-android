// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#include "../src/ops/generator_dsp.h"
#include <cstdio>
#include <cstring>
#include <random>

// Uncached equations are kept only in this host test, never in the runtime.
namespace reference {
constexpr int n_fft = 20, hop = 5, n_freq = 11;
inline int forward(const std::vector<float>& har_source, std::vector<float>& har_host) {
    const int T_audio_full = static_cast<int>(har_source.size());
    const int T_high_stft = T_audio_full / hop + 1;
    // STFT center=True with Hann periodic window
    std::vector<float> hann(n_fft);
    for (int i = 0; i < n_fft; ++i) hann[i] = (float)(0.5 * (1.0 - std::cos(2.0 * M_PI * i / n_fft)));
    for (int f = 0; f < T_high_stft; ++f) {
        if ((f & 1023) == 0 && nnopt_tts_cancelled()) return -2;
        int n0 = f * hop - n_fft / 2;
        for (int k = 0; k < n_freq; ++k) {
            double re = 0, im = 0;
            for (int t = 0; t < n_fft; ++t) {
                int n = n0 + t;
                if (n >= 0 && n < T_audio_full) {
                    double v = (double)har_source[n] * hann[t];
                    double ang = -2.0 * M_PI * k * t / n_fft;
                    re += v * std::cos(ang); im += v * std::sin(ang);
                }
            }
            har_host[k*T_high_stft + f] = (float)std::sqrt(re*re + im*im);
            har_host[(n_freq+k)*T_high_stft + f] = (float)std::atan2(im, re);
        }
    }
    return 0;
}

// cpost_host contains 11 log magnitudes followed by 11 phase rows.
// audio must be zero-initialized and have room for the centered transform.
inline void inverse(const std::vector<float>& cpost_host, std::vector<double>& audio) {
    const int T_audio = static_cast<int>(audio.size());
    const int L_cp = static_cast<int>(cpost_host.size() / (2 * n_freq));
    std::vector<double> hann(n_fft);
    for (int i = 0; i < n_fft; ++i) hann[i] = 0.5 * (1.0 - std::cos(2.0 * M_PI * i / n_fft));
    std::vector<double> norm_buf(T_audio, 0.0);
    for (int f = 0; f < L_cp; ++f) {
        for (int t = 0; t < n_fft; ++t) {
            double s = std::exp((double)cpost_host[0*L_cp + f]) * std::cos(std::sin((double)cpost_host[n_freq*L_cp + f]));
            for (int k = 1; k < n_freq - 1; ++k) {
                double mag_k = std::exp((double)cpost_host[k*L_cp + f]);
                double phase_k = std::sin((double)cpost_host[(n_freq+k)*L_cp + f]);
                double ang = 2.0 * M_PI * k * t / n_fft + phase_k;
                s += 2.0 * mag_k * std::cos(ang);
            }
            double mag_n = std::exp((double)cpost_host[(n_freq-1)*L_cp + f]);
            double phase_n = std::sin((double)cpost_host[(n_freq+n_freq-1)*L_cp + f]);
            s += mag_n * std::cos(M_PI * t + phase_n);
            s /= (double)n_fft;
            int oi = f * hop + t;
            if (oi < T_audio) {
                audio[oi] += hann[t] * s;
                norm_buf[oi] += hann[t] * hann[t];
            }
        }
    }
    for (int i = 0; i < T_audio; ++i) if (norm_buf[i] > 1e-10) audio[i] /= norm_buf[i];
}
} // namespace reference

int main() {
    std::mt19937 rng(708);
    std::uniform_real_distribution<float> noise(-1.f,1.f);
    for (int frames : {1, 91, 118, 400, 600}) {
        const int n = frames * 600;
        const int bins = (n / 5 + 1) * 11;
        std::vector<float> signal(n), old(2 * bins), optimized(2 * bins);
        // Leading silence, variable excitation, nearly constant tail and edges.
        for (int i = 0; i < n; ++i)
            signal[i] = i < n/10 ? 0.f : i > 9*n/10 ? 0.012f : std::sin(i*.032)*.15 + noise(rng)*.01;
        if (reference::forward(signal, old) || kokoro_dsp::forward(signal, optimized) ||
            std::memcmp(old.data(), optimized.data(), old.size()*sizeof(float))) return 1;
        std::vector<double> a(n + 20), b(n + 20);
        for (int i=0; i<bins; ++i) {
            old[i] = noise(rng)*4-4;
            old[i+bins] = noise(rng)*3;
        }
        reference::inverse(old, a);
        kokoro_dsp::inverse(old, b);
        if (std::memcmp(a.data(), b.data(), a.size()*sizeof(double))) return 2;
        std::printf("%d frames: forward and inverse match exactly\n", frames);
    }
    nnopt_tts_begin(1);
    nnopt_tts_cancel(1);
    std::vector<float> in(600), out(121 * 22);
    return kokoro_dsp::forward(in, out) == -2 ? 0 : 3;
}
