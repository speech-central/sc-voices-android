// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
// Host-only mock CL transfers. Link with ops/lstm.cpp, weights.cpp and the
// storage codec in utils.cpp using function sections and --gc-sections.
#include "weights.h"
#include "utils.h"
#include <cassert>
#include <cstdio>
#include <cstring>
#include <set>
#include <stdexcept>

struct _cl_mem {
    std::vector<nnopt_storage_t> values;
};
static std::set<cl_mem> live;
static int transfers = 0, fail_transfer = 0;
static bool fail_alloc = false;
extern "C" cl_mem CL_API_CALL clCreateBuffer(cl_context, cl_mem_flags, size_t bytes, void*, cl_int* err) {
    if (fail_alloc) { *err = CL_MEM_OBJECT_ALLOCATION_FAILURE; return nullptr; }
    auto mem = new _cl_mem;
    mem->values.resize(bytes / sizeof(nnopt_storage_t));
    live.insert(mem);
    *err = CL_SUCCESS;
    return mem;
}
extern "C" cl_int CL_API_CALL clReleaseMemObject(cl_mem mem) {
    assert(live.erase(mem) == 1);
    delete mem;
    return CL_SUCCESS;
}
extern "C" cl_int CL_API_CALL clEnqueueReadBuffer(cl_command_queue, cl_mem mem, cl_bool blocking,
        size_t offset, size_t bytes, void* data, cl_uint, const cl_event*, cl_event*) {
    assert(blocking && !offset && bytes <= mem->values.size()*sizeof(nnopt_storage_t));
    if (++transfers == fail_transfer) return CL_OUT_OF_RESOURCES;
    std::memcpy(data, mem->values.data(), bytes);
    return CL_SUCCESS;
}
extern "C" cl_int CL_API_CALL clEnqueueWriteBuffer(cl_command_queue, cl_mem mem, cl_bool blocking,
        size_t offset, size_t bytes, const void* data, cl_uint, const cl_event*, cl_event*) {
    assert(blocking && !offset && live.count(mem) && bytes == mem->values.size()*sizeof(nnopt_storage_t));
    if (++transfers == fail_transfer) return CL_OUT_OF_RESOURCES;
    std::memcpy(mem->values.data(), data, bytes);
    return CL_SUCCESS;
}
static nnopt_storage_t storage(float x) {
#ifdef NNOPT_USE_FP16
    return nnopt_f32_to_f16(x);
#else
    return x;
#endif
}
int main() {
    _cl_mem a[12], b[12];
    for (int i = 0; i < 12; ++i) {
        a[i].values.assign(1024, storage(i + 0.5f));
        b[i].values.assign(1024, storage(i - 0.25f));
    }
    {
        Weights model;
        auto& cache = model.lstm_bias;
        for (int n = 0; n <= 3; ++n) {
            fail_alloc = n == 0;
            transfers = 0;
            fail_transfer = n;
            try {
                LstmBuffer tmp;
                auto m = cache.get(nullptr, nullptr, a, b, 1024, tmp);
                assert(n == 0 && !m);
            } catch (const std::runtime_error& e) {
                // profiler.h turns transfer errors into exceptions.
                assert(n > 0 && transfers == n && std::strstr(e.what(), "OpenCL operation failed"));
            }
            assert(cache.size() == 0 && live.empty());
        }
        assert(live.empty());
        fail_transfer = 0;
        for (int run = 0; run < 3; ++run) {
            // Fill once, then consume the same entries in both orders.
            transfers = 0;
            for (int j = 0; j < 12; ++j) {
                const int i = run == 2 ? 11-j : j;
                LstmBuffer tmp;
                auto m = cache.get(nullptr, nullptr, a+i, b+i, 1024, tmp);
                assert(live.count(m) && m->values.size() == 1024);
                for (auto v : m->values) assert(v == storage(2*i+0.25f));
            }
            assert(live.size() == 12);
            assert(transfers == (run == 0 ? 36 : 0));
        }
        // A new pair or different size cannot alias an existing entry.
        for (int n : {512,1024}) {
            LstmBuffer tmp;
            auto m = cache.get(nullptr, nullptr, a, n == 512 ? b : b+1, n, tmp);
            assert(m && m == tmp.mem && m->values.size() == size_t(n));
        }
        assert(live.size() == 12);
    }
    assert(live.empty());
    // A new model with recycled input addresses must start cold.
    Weights next;
    transfers = 0;
    a[0].values[0] = storage(-5);
    LstmBuffer tmp;
    auto result = next.lstm_bias.get(nullptr, nullptr, a, b, 1024, tmp);
    assert(transfers == 3 && result && result->values.front() == storage(-5.25f));
    std::puts("Bias values, cold/warm transfers, failure cleanup and model isolation passed");
}
