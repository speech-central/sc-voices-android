// Derived from a8nova/adreno-llms. Modified by Labsii Ltd.
// SPDX-License-Identifier: Apache-2.0
#pragma once
#include "../profiler.h"
#include <string>
#include <unordered_map>

// Packed-int8 weights for the dot8 conv path: wq [oc][k][Cq] uints + per-oc
// scale + per-oc Σw_q. Built once per prefix from the fp16 weight image.
struct I8WCache { cl_mem wq = nullptr; cl_mem sw = nullptr; cl_mem wsum = nullptr; };

inline bool get_wn_conv_weight_dot8(std::unordered_map<std::string, I8WCache>& cache,
                                    cl_context ctx, cl_kernel pack, cl_command_queue queue,
                                    const std::string& prefix, cl_mem Wimg,
                                    int C_out, int C_in, int K, int K_pad,
                                    I8WCache* out) {
    auto it = cache.find(prefix);
    if (it != cache.end()) { *out = it->second; return it->second.wq != nullptr; }
    // Pre-insert a negative entry. Only publish handles after a successful
    // pack. Early returns and throwing OpenCL wrappers must release all parts.
    auto& entry = cache.try_emplace(prefix).first->second;
    struct Pending {
        I8WCache buffers;
        ~Pending() {
            if (buffers.wq) clReleaseMemObject(buffers.wq);
            if (buffers.sw) clReleaseMemObject(buffers.sw);
            if (buffers.wsum) clReleaseMemObject(buffers.wsum);
        }
    } pending;
    I8WCache& e = pending.buffers;
    auto allocate = [&](cl_mem& dest, size_t bytes) {
        cl_int err = CL_SUCCESS;
        dest = clCreateBuffer(ctx, CL_MEM_READ_WRITE, bytes, nullptr, &err);
        return err == CL_SUCCESS && dest != nullptr;
    };
    if (!allocate(e.wq, size_t(C_out) * K * (C_in / 4) * sizeof(cl_uint)) ||
        !allocate(e.sw, size_t(C_out) * sizeof(float)) ||
        !allocate(e.wsum, size_t(C_out) * sizeof(cl_int))) return false;
    clSetKernelArg(pack, 0, sizeof(cl_mem), &Wimg);
    clSetKernelArg(pack, 1, sizeof(cl_mem), &e.wq);
    clSetKernelArg(pack, 2, sizeof(cl_mem), &e.sw);
    clSetKernelArg(pack, 3, sizeof(cl_mem), &e.wsum);
    clSetKernelArg(pack, 4, sizeof(int), &C_in);
    clSetKernelArg(pack, 5, sizeof(int), &K);
    clSetKernelArg(pack, 6, sizeof(int), &K_pad);
    size_t gws = (size_t)C_out * 64;
    size_t lws = 64;
    if (nnopt_enqueue_profiled(queue, pack, 1, nullptr, &gws, &lws, 0, nullptr, nullptr) != CL_SUCCESS) {
        return false;
    }
    entry = e;
    e = {};
    *out = entry;
    return true;
}
