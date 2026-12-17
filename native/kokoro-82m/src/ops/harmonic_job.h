// Copyright 2026 Labsii Ltd. Derived from a8nova/adreno-llms.
// SPDX-License-Identifier: Apache-2.0
#pragma once
#include "generator_dsp.h"
#include "../utils.h"
#include "../weights.h"
#include <algorithm>
#include <system_error>
#include <thread>

// One graph owns its input snapshots, transfer events and result. Only the
// inference thread submits commands. The helper waits for the three transfers,
// then uses no OpenCL objects or shared model/allocator state.
class HarmonicJob {
    cl_command_queue queue_ = nullptr;
    cl_event reads_[3] = {};
    unsigned pending_ = 0;
    std::vector<uint16_t> f0_;
    uint16_t weight_[9] = {}, bias_[1] = {};
    std::vector<float> spectrum_;
    std::thread worker_;
    int rc_ = -1;
    bool parallel_ = false;

    int read(cl_mem src, uint16_t* dst, size_t size) {
        if (!src) return -1;
        cl_int rc = clEnqueueReadBuffer(queue_, src, parallel_ ? CL_FALSE : CL_TRUE,
            0, size * sizeof(uint16_t), dst, 0, nullptr, parallel_ ? &reads_[pending_] : nullptr);
        if (rc != CL_SUCCESS) return -1;
        if (parallel_) ++pending_;
        return 0;
    }

    // Also drains partially submitted reads if setup or thread creation failed.
    int drain() {
        if (!pending_) return 0;
        const cl_int status = clWaitForEvents(pending_, reads_);
        if (status != CL_SUCCESS) clFinish(queue_);
        for (unsigned i = 0; i < pending_; ++i) clReleaseEvent(reads_[i]);
        pending_ = 0;
        return status == CL_SUCCESS ? 0 : -1;
    }

    int calculate() {
        if (nnopt_tts_cancelled()) return -2;
        const int T_dec_final = static_cast<int>(f0_.size());
        const int T_audio_full = T_dec_final * 300;
        std::vector<float> F0_host(T_dec_final);
        for (int i = 0; i < T_dec_final; ++i) F0_host[i] = nnopt_f16_to_f32(f0_[i]);
        spectrum_.resize(size_t(22) * (T_audio_full / kokoro_dsp::hop + 1));
        // F0 upsample to T_audio_full (linear)
        std::vector<float> f0_up(T_audio_full);
        for (int t = 0; t < T_audio_full; ++t) {
            if ((t & 4095) == 0 && nnopt_tts_cancelled()) return -2;
            double pos = (double)t * (double)(T_dec_final - 1) / (double)(T_audio_full - 1);
            int t0 = (int)pos; int t1 = std::min(t0 + 1, T_dec_final - 1);
            double frac = pos - t0;
            f0_up[t] = (float)((1.0 - frac) * F0_host[t0] + frac * F0_host[t1]);
        }
        int n_harm = 9;
        double samp_rate = 24000.0, voiced_th = 10.0, sine_amp = 0.1;
        std::vector<double> cumphase(T_audio_full);
        double acc = 0.0;
        for (int t = 0; t < T_audio_full; ++t) {
            if ((t & 4095) == 0 && nnopt_tts_cancelled()) return -2;
            acc += f0_up[t] / samp_rate; cumphase[t] = acc;
        }
        float lm_w[9], lm_b[1];
        for (int i = 0; i < 9; ++i) lm_w[i] = nnopt_f16_to_f32(weight_[i]);
        lm_b[0] = nnopt_f16_to_f32(bias_[0]);
        std::vector<float> har_source(T_audio_full);
        for (int t = 0; t < T_audio_full; ++t) {
            if ((t & 4095) == 0 && nnopt_tts_cancelled()) return -2;
            double u = f0_up[t] > voiced_th ? 1.0 : 0.0;
            double s = lm_b[0];
            for (int h = 0; h < n_harm; ++h) {
                double phi = 2.0 * M_PI * (double)(h + 1) * cumphase[t];
                s += (double)lm_w[h] * std::sin(phi) * sine_amp * u;
            }
            har_source[t] = (float)std::tanh(s);
        }
        return kokoro_dsp::forward(har_source, spectrum_);
    }

    void compute() {
        rc_ = calculate();
    }

public:
    HarmonicJob() = default;
    HarmonicJob(const HarmonicJob&) = delete;
    HarmonicJob& operator=(const HarmonicJob&) = delete;
    ~HarmonicJob() {
        if (worker_.joinable()) worker_.join();
        drain();
    }

    int prepare(cl_command_queue queue, cl_mem f0, Weights& model, int length, bool parallel) {
        cl_mem w = model.get_buffer("decoder.module.generator.m_source.l_linear.weight");
        cl_mem b = model.get_buffer("decoder.module.generator.m_source.l_linear.bias");
        return begin(queue, f0, w, b, length, parallel);
    }

    int begin(cl_command_queue queue, cl_mem f0, cl_mem weights, cl_mem bias,
              int length, bool parallel) {
        if (queue_ || length <= 0 || length > 1200) return -1;
        queue_ = queue;
        parallel_ = parallel;
        f0_.resize(length);
        if (read(f0, f0_.data(), f0_.size()) || read(weights, weight_, 9) || read(bias, bias_, 1))
            return -1;
        if (!parallel_) return 0;
        if (clFlush(queue_) != CL_SUCCESS) return -1;
        try {
            worker_ = std::thread([this] {
                try {
                    if (drain() == 0) compute();
                } catch (...) {
                    rc_ = -1;
                }
            });
        } catch (const std::system_error&) {
            // Thread quota exhausted. Finish the same snapshots serially.
            parallel_ = false;
            return drain();
        }
        return 0;
    }

    int finish(int length) {
        if (!queue_ || size_t(length) != f0_.size() || (parallel_ && !worker_.joinable())) return -1;
        if (parallel_) worker_.join();
        else compute();
        return rc_;
    }

    const std::vector<float>& spectrum() const { return spectrum_; }
    bool prepared() const { return queue_ != nullptr; }
};
