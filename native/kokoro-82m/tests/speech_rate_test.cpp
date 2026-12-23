// SPDX-License-Identifier: GPL-3.0-or-later
#include "speech_rate_gpu.h"
#include <cassert>
#include <cstring>
#include <iostream>
#include "half_codec.h"

// Exercise the actual kernel body, channel stride and fallback without a GPU.
struct half {
    uint16_t bits;
    operator float() const { return nnopt_f16_to_f32(bits); }
};
static half convert_half_rte(float x) { return {nnopt_f32_to_f16(x)}; }
static size_t gid[2], grid[2];
static size_t get_global_id(int axis) { return gid[axis]; }
static size_t get_global_size(int axis) { return grid[axis]; }
#define __kernel
#define __global
#include "rate_body.h"

OpenCLContext::OpenCLContext() : context_(reinterpret_cast<cl_context>(1)) {}
OpenCLContext::~OpenCLContext() = default;
cl_program nnopt_build_program_cached(cl_context, cl_device_id, const char*, const char*,
                                       const char*, cl_int*) { return reinterpret_cast<cl_program>(1); }
cl_kernel clCreateKernel(cl_program, const char*, cl_int*) { return reinterpret_cast<cl_kernel>(1); }
cl_int clReleaseProgram(cl_program) { return CL_SUCCESS; }
cl_int clReleaseKernel(cl_kernel) { return CL_SUCCESS; }

static int fail = -1, width, reads;
static cl_mem args[2];
cl_int clSetKernelArg(cl_kernel, cl_uint index, size_t bytes, const void* value) {
    if (int(index) == fail) return -1;
    if (index < 2) {
        assert(bytes == sizeof(cl_mem));
        args[index] = *static_cast<const cl_mem*>(value);
    } else {
        assert(index == 2 && bytes == sizeof(int));
        width = *static_cast<const int*>(value);
    }
    return CL_SUCCESS;
}
cl_int clEnqueueNDRangeKernel(cl_command_queue, cl_kernel, cl_uint dim, const size_t*,
        const size_t* size, const size_t*, cl_uint, const cl_event*, cl_event*) {
    assert(dim == 2);
    if (fail >= 3) return -1;
    grid[0] = size[0];
    grid[1] = size[1];
    for (gid[1] = 0; gid[1] < grid[1]; ++gid[1])
        for (gid[0] = 0; gid[0] < grid[0]; ++gid[0])
            retime_rows(reinterpret_cast<const half*>(args[0]), reinterpret_cast<half*>(args[1]), width);
    return CL_SUCCESS;
}
cl_int clEnqueueReadBuffer(cl_command_queue, cl_mem src, cl_bool blocking, size_t offset,
                           size_t bytes, void* data, cl_uint, const cl_event*, cl_event*) {
    ++reads;
    assert(blocking && !offset);
    if (fail == 4) return -1;
    std::memcpy(data, src, bytes);
    return CL_SUCCESS;
}
cl_int clEnqueueWriteBuffer(cl_command_queue, cl_mem dst, cl_bool blocking, size_t offset,
                            size_t bytes, const void* data, cl_uint, const cl_event*, cl_event*) {
    assert(blocking && !offset);
    if (fail == 5) return -1;
    std::memcpy(dst, data, bytes);
    return CL_SUCCESS;
}

int main() {
    using namespace speech_rate;
    const std::vector<int> title{15,2,2,1,1,1,1,1,1,2,2,3,2,2,2,2,1,2,2,4,11,6};
    auto test = [&](float rate, int decoder, int generator, bool enabled = true) {
        auto d = title;
        Timing t = schedule(d, rate, enabled);
        assert(t.decoder == decoder && t.generator == generator);
        return d;
    };
    assert(test(1,66,66) == title);
    test(1.25f,54,54);
    auto aligned = test(1.35f,51,51);
    assert(test(1.6f,51,44) == aligned);
    assert(test(2,51,38) == aligned);
    assert(test(6,51,38) == aligned);
    test(2,38,38,false);
    std::vector<int> longText(100,10);
    auto t = schedule(longText,2,true);
    assert(!t.compress() && t.decoder == 500 && longText.front() == 5);
    longText.assign(125,10);
    assert(schedule(longText,2,true).decoder > frameLimit);

    OpenCLContext ctx;
    auto queue = reinterpret_cast<cl_command_queue>(1);
    auto check = [&](Timing timing, int channels) {
        const int from = timing.decoder * 2, to = timing.generator * 2;
        std::vector<half> x(from*channels), y(to*channels+2);
        for (int i=0; i<from*channels; ++i) x[i] = convert_half_rte((i%1009-504)/8.f);
        auto src = reinterpret_cast<cl_mem>(x.data());
        auto dst = reinterpret_cast<cl_mem>(y.data()+1);
        assert(!retime(ctx,queue,src,src,timing,channels));
        for (fail=-1; fail<=5; ++fail) {
            reads = 0;
            std::fill(y.begin(),y.end(),convert_half_rte(999));
            assert(retime(ctx,queue,src,dst,timing,channels) == (fail < 4));
            assert(reads == (fail >= 0));
            assert(y.front() == 999 && y.back() == 999);
            if (fail >= 4) continue;
            for (int c=0; c<channels; ++c) {
                for (int j=0; j<to; ++j) {
                    const double p = (j+.5)*from/to-.5;
                    const int i = int(p);
                    const float w = float(p-i);
                    const float expected = x[c*from+i]*(1-w) + x[c*from+std::min(i+1,from-1)]*w;
                    assert(std::abs(float(y[1+c*to+j])-expected) <= .016f);
                }
            }
        }
    };
    check({51,44},1);
    check({51,38},512);
    check({600,599},512);
    check({600,1},1);
    std::cout << "Speech rate timing, pitch and feature interpolation, fallback and failures passed\n";
}
