// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "speech_rate.h"
#include "opencl_context.h"
#include "utils.h"
#include <cstdlib>

namespace speech_rate {
inline bool supported() {
#ifdef NNOPT_USE_FP16
    const char* gpu = std::getenv("NNOPT_GPU_FP32_GENERATOR");
    const char* host = std::getenv("NNOPT_HOST_GENERATOR");
    return gpu && gpu[0] == '1' && !(host && host[0] == '1');
#else
    return false;
#endif
}

// F0 and the decoder features have two samples per alignment frame. Use
// the same sample centres for both. Only the time axis changes, never Hz.
inline constexpr const char* kernelSource = R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#pragma OPENCL FP_CONTRACT OFF
__kernel void retime_rows(__global const half *src, __global half *dst, int width) {
    const int t = (int)get_global_id(0);
    const int c = (int)get_global_id(1);
    const int target = (int)get_global_size(0);
    const int num = (2 * t + 1) * width - target;
    const int den = 2 * target;
    const int lo = num / den;
    const int hi = lo + (lo + 1 < width);
    const float w = (float)(num - den * lo) / (float)den;
    const float a = (float)src[c * width + lo];
    const float b = (float)src[c * width + hi];
    dst[c * target + t] = convert_half_rte(a * (1.0f - w) + b * w);
}
)CLC";

class Kernel {
    cl_context context_ = nullptr;
    cl_device_id device_ = nullptr;
    cl_kernel kernel_ = nullptr;
public:
    Kernel() = default;
    Kernel(const Kernel&) = delete;
    Kernel& operator=(const Kernel&) = delete;
    ~Kernel() { if (kernel_) clReleaseKernel(kernel_); }

    cl_kernel get(OpenCLContext& ctx) {
        if (context_ == ctx.context() && device_ == ctx.device()) return kernel_;
        if (kernel_) clReleaseKernel(kernel_);
        kernel_ = nullptr;
        context_ = ctx.context();
        device_ = ctx.device();
        cl_int rc = CL_SUCCESS;
        auto program = nnopt_build_program_cached(context_, device_, kernelSource, "",
                                                   "speech_rate_v1", &rc);
        if (program) {
            kernel_ = clCreateKernel(program, "retime_rows", &rc);
            clReleaseProgram(program);
        }
        return kernel_;
    }
};

inline bool retime(OpenCLContext& ctx, cl_command_queue queue, cl_mem src, cl_mem dst,
                   Timing timing, int channels) {
    if (!queue || !src || !dst || src == dst || !timing.compress() ||
        timing.generator <= 0 || timing.decoder > frameLimit ||
        (channels != 1 && channels != 512)) return false;
    const int width = 2 * timing.decoder, target = 2 * timing.generator;
    const size_t grid[] = {size_t(target), size_t(channels)};
    static thread_local Kernel kernel;
    cl_kernel k = kernel.get(ctx);
    // This operation is optional on the GPU. Bypass the mandatory-operation
    // macros so an unsupported kernel can use the same mapping on the CPU.
    if (k && (clSetKernelArg)(k, 0, sizeof(src), &src) == CL_SUCCESS &&
        (clSetKernelArg)(k, 1, sizeof(dst), &dst) == CL_SUCCESS &&
        (clSetKernelArg)(k, 2, sizeof(width), &width) == CL_SUCCESS &&
        clEnqueueNDRangeKernel(queue, k, 2, nullptr, grid, nullptr, 0, nullptr, nullptr) == CL_SUCCESS)
        return true;

    std::vector<uint16_t> input(width * channels), output(target * channels);
    if ((clEnqueueReadBuffer)(queue, src, CL_TRUE, 0, input.size() * sizeof(uint16_t),
                              input.data(), 0, nullptr, nullptr) != CL_SUCCESS) return false;
    for (int t = 0; t < target; ++t) {
        const int num = (2*t + 1)*width - target, den = 2*target;
        const int lo = num / den, hi = std::min(lo + 1, width - 1);
        const float w = float(num - den*lo) / float(den);
        for (int c = 0; c < channels; ++c) {
            const float a = nnopt_f16_to_f32(input[c*width + lo]);
            const float b = nnopt_f16_to_f32(input[c*width + hi]);
            const float value = a * (1.0f - w) + b * w;
            if (!std::isfinite(value)) return false;
            output[c*target + t] = nnopt_f32_to_f16(value);
        }
    }
    return (clEnqueueWriteBuffer)(queue, dst, CL_TRUE, 0, output.size() * sizeof(uint16_t),
                                   output.data(), 0, nullptr, nullptr) == CL_SUCCESS;
}
} // namespace speech_rate
