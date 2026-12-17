// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "opencl_context.h"

namespace native_pitch {
// In-order queue. The predictor, this kernel and both readers share one buffer.
// The source uses a 10 Hz voicing threshold. Leave unvoiced samples untouched,
// ease into the requested ratio across transitions and preserve voiced contours.
inline constexpr const char* source = R"CLC(
#ifdef NNOPT_USE_FP16
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
typedef half sample16;
#else
typedef float sample16;
#endif
__kernel void pitch16(__global sample16 *curve, float ratio) {
    size_t i = get_global_id(0);
#ifdef NNOPT_USE_FP16
    float hz = (float)curve[i];
#else
    float hz = curve[i];
#endif
    if (hz <= 10.0f) return;
    float weight = smoothstep(10.0f, 50.0f, hz);
    float shifted = hz * (1.0f + weight * (ratio - 1.0f));
#ifdef NNOPT_USE_FP16
    curve[i] = convert_half_rte(shifted);
#else
    curve[i] = shifted;
#endif
}
)CLC";

inline bool eligible(float ratio) {
    return ratio >= .76f && ratio <= 1.24f && ratio != 1.f;
}

class Kernel {
    cl_kernel kernel = nullptr;
    bool attempted = false;
public:
    Kernel() = default;
    Kernel(const Kernel&) = delete;
    Kernel& operator=(const Kernel&) = delete;
    ~Kernel() { if (kernel) clReleaseKernel(kernel); }

    cl_kernel get(OpenCLContext& ctx) {
        if (attempted) return kernel;
        attempted = true;
#ifdef NNOPT_USE_FP16
        const char* options = "-DNNOPT_USE_FP16=1";
#else
        const char* options = "";
#endif
        cl_int err = CL_SUCCESS;
        cl_program program = nnopt_build_program_cached(ctx.context(), ctx.device(),
            source, options, "pitch16_guarded_v1", &err);
        if (program) {
            kernel = clCreateKernel(program, "pitch16", &err);
            clReleaseProgram(program);
        }
        return kernel;
    }
};

// A failed argument or launch leaves the buffer unchanged. Callers keep the
// waveform shift in that case.
inline bool apply(cl_command_queue q, cl_kernel k, cl_mem f0, size_t n, float ratio) {
    if (!k || !f0 || !n || !eligible(ratio)) return false;
    if (clSetKernelArg(k, 0, sizeof(f0), &f0) != CL_SUCCESS ||
        clSetKernelArg(k, 1, sizeof(ratio), &ratio) != CL_SUCCESS) return false;
    return clEnqueueNDRangeKernel(q, k, 1, nullptr, &n, nullptr, 0, nullptr, nullptr)==CL_SUCCESS;
}
}
