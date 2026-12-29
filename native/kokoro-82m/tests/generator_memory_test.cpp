// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
// Exercise the production command boundary and DOT8 cache with mock OpenCL.
#include "ops/generator_memory.h"
#include "ops/dot8_weights.h"
#include <cassert>
#include <cstdio>
#include <set>

static size_t held;
static int drains, releases;
static bool drainFailed;
extern "C" size_t nnopt_gen_scratch_retained_bytes() { return held; }
extern "C" void nnopt_gen_reclaim_scratch_after_drain() {
    assert(!drainFailed && drains == 1);
    ++releases;
    held = 0;
}
extern "C" cl_int CL_API_CALL clFinish(cl_command_queue) {
    ++drains;
    return drainFailed ? -1 : CL_SUCCESS;
}

struct _cl_mem {};
static std::set<cl_mem> live;
static int fault, calls;
extern "C" cl_mem CL_API_CALL clCreateBuffer(cl_context, cl_mem_flags, size_t, void*, cl_int* rc) {
    if (++calls == fault) {
        *rc = CL_MEM_OBJECT_ALLOCATION_FAILURE;
        return nullptr;
    }
    *rc = CL_SUCCESS;
    auto mem = new _cl_mem;
    live.insert(mem);
    return mem;
}
extern "C" cl_int CL_API_CALL clReleaseMemObject(cl_mem mem) {
    assert(live.erase(mem) == 1);
    delete mem;
    return CL_SUCCESS;
}
extern "C" cl_int CL_API_CALL (clSetKernelArg)(cl_kernel, cl_uint, size_t, const void*) {
    return fault == 4 ? CL_INVALID_KERNEL : CL_SUCCESS;
}
cl_int nnopt_enqueue_profiled(cl_command_queue,cl_kernel,cl_uint,const size_t*,const size_t*,
                              const size_t*,cl_uint,const cl_event*,cl_event*) {
    if (fault == 5) return CL_INVALID_KERNEL;
    return nnopt_require_enqueue(fault == 6 ? CL_INVALID_KERNEL : CL_SUCCESS);
}

int main() {
    const size_t limit = 512ULL * 1024 * 1024;
    for (bool cancel : {false,true}) for (size_t n : {limit-1,limit,limit+1}) {
        for (bool fail : {false,true}) {
            held=n; drains=releases=0; drainFailed=fail;
            const bool mustDrain = cancel || n>limit;
            const bool trim = n>limit && !fail;
            const int rc=nnopt_gen_trim_scratch_between_utterances(nullptr,cancel);
            assert((rc!=0)==(mustDrain && fail));
            assert(drains==int(mustDrain) && releases==int(trim));
            assert(held==(trim ? 0 : n));
        }
    }
    for (fault=0; fault<=6; ++fault) {
        std::unordered_map<std::string,I8WCache> cache;
        I8WCache out;
        calls=0;
        auto pack=[&] {
            return get_wn_conv_weight_dot8(cache,nullptr,nullptr,nullptr,"layer",nullptr,256,256,11,12,&out);
        };
        bool ok=false, threw=false;
        try { ok=pack(); } catch (const std::runtime_error&) { threw=true; }
        assert(threw==(fault==4 || fault==6));
        assert(ok==(fault==0));
        assert(live.size()==(ok ? 3U : 0U));
        const int allocated=calls;
        assert(pack()==ok && calls==allocated);
        if (ok) {
            for (auto m : {out.wq,out.sw,out.wsum}) clReleaseMemObject(m);
        } else assert(!out.wq && !out.sw && !out.wsum);
        assert(live.empty());
    }
    std::puts("Generator memory checks passed, including cancellation, failed drain and partial DOT8 packing.");
}
