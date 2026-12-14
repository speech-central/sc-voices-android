// Copyright 2026 Labsii Ltd. Derived from a8nova/adreno-llms.
// SPDX-License-Identifier: Apache-2.0
#pragma once
#include "../cancellation.h"
#include <cmath>
#include <vector>

namespace kokoro_dsp {
constexpr int n_fft = 20, hop = 5, n_freq = 11;

// Match the original angle expression exactly. The window is still rounded to
// float and multiplied into the sample first: phase near zero is sensitive to it.
struct SpectrumTable {
    double re[n_freq][n_fft], im[n_freq][n_fft];
    SpectrumTable() {
        for (int k = 0; k < n_freq; ++k) {
            for (int t = 0; t < n_fft; ++t) {
                double ang = -2.0 * M_PI * k * t / n_fft;
                re[k][t] = std::cos(ang);
                im[k][t] = std::sin(ang);
            }
        }
    }
};

inline int forward(const std::vector<float>& har_source, std::vector<float>& har_host) {
    const int T_audio_full = static_cast<int>(har_source.size());
    const int T_high_stft = T_audio_full / hop + 1;
    static const SpectrumTable table;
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
                    re += v * table.re[k][t];
                    im += v * table.im[k][t];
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
        double mag[n_freq], phase[n_freq];
        for (int k = 0; k < n_freq; ++k) {
            mag[k] = std::exp((double)cpost_host[k*L_cp + f]);
            phase[k] = std::sin((double)cpost_host[(n_freq+k)*L_cp + f]);
        }
        const double dc = mag[0] * std::cos(phase[0]);
        for (int t = 0; t < n_fft; ++t) {
            double s = dc;
            for (int k = 1; k < n_freq - 1; ++k) {
                double mag_k = mag[k];
                double phase_k = phase[k];
                double ang = 2.0 * M_PI * k * t / n_fft + phase_k;
                s += 2.0 * mag_k * std::cos(ang);
            }
            double mag_n = mag[n_freq-1];
            double phase_n = phase[n_freq-1];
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
} // namespace kokoro_dsp
