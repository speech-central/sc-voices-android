// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
// Host allocator test only. No device kernels or inference are simulated.
// Compile as a single translation unit with -ffunction-sections -fdata-sections
// and -Wl,--gc-sections so only the allocator needs OpenCL stubs.
#include "../src/ops/_generator_fp32.cpp"
#include <cassert>
#include <set>

OpenCLContext::OpenCLContext() = default;
OpenCLContext::~OpenCLContext() = default;
struct _cl_mem { size_t bytes; };
static std::set<cl_mem> live;
static size_t total;
static bool fail_next;
extern "C" cl_mem CL_API_CALL clCreateBuffer(cl_context, cl_mem_flags, size_t bytes, void*, cl_int* err) {
    if (fail_next) {
        fail_next = false;
        *err = CL_MEM_OBJECT_ALLOCATION_FAILURE;
        return nullptr;
    }
    auto m = new _cl_mem{bytes};
    live.insert(m);
    total += bytes;
    *err = CL_SUCCESS;
    return m;
}
extern "C" cl_int CL_API_CALL clReleaseMemObject(cl_mem mem) {
    assert(live.erase(mem) == 1);
    total -= mem->bytes;
    delete mem;
    return CL_SUCCESS;
}
static int drains;
extern "C" cl_int CL_API_CALL clFinish(cl_command_queue) { ++drains; return CL_SUCCESS; }

static void graph(OpenCLContext& ctx, int frames, bool reuse, bool half_in, bool half_out, bool compact=false) {
    g_gen_arena.reset();
    std::set<cl_mem> active;
    for (int stage=0; stage<2; ++stage) {
        const int C = stage ? 128 : 256;
        const int T = stage ? 120*frames+1 : 20*frames;
        ResidualScratch shared;
        for (int i=0;i<4;++i) {
            // Branch outputs live across the temporary uses. Force the slot
            // vector to grow while we still hold handles from the first call.
            assert(active.insert(alloc_fp32(ctx, C*T)).second);
            ResidualScratch single;
            auto& work = reuse ? shared : single;
            auto before = g_gen_arena.pos;
            assert(work.prepare(ctx,C,T,half_in,half_out,compact));
            assert(g_gen_arena.pos == before + (reuse && i ? 0 : (compact ? 2 : 4)));
            assert((work.tmp1 == work.tmp2) == compact);
            assert((work.c1 == work.c2) == compact);
            std::set<cl_mem> distinct{work.tmp1,work.tmp2,work.c1,work.c2};
            assert(distinct.size() == (compact ? 2 : 4));
            for (auto m : distinct) {
                if (reuse && i) assert(active.count(m) == 1);
                else assert(active.insert(m).second);
                assert(live.count(m) == 1);
                bool half = (m == work.tmp1 || m == work.tmp2) ? half_in : half_out;
                assert(m->bytes >= size_t(C)*T*(half ? 2 : 4));
            }
            assert(!work.prepare(ctx,C,T+1,half_in,half_out,compact));
            assert(!work.prepare(ctx,C,T,!half_in,half_out,compact));
        }
    }
    assert(total == g_gen_arena.retained);
    assert(active.size() == (compact ? 12 : (reuse ? 16 : 40)));
}

int main() {
    OpenCLContext ctx;
    g_gen_arena_active=true;
    for (int mode=0; mode<3; ++mode) {
        bool hi=mode!=0, ho=mode==2;
        graph(ctx,250,false,hi,ho);
        const size_t baseline=total;
        nnopt_gen_reclaim_scratch_after_drain();
        assert(live.empty());
        graph(ctx,250,true,hi,ho);
        assert(total < baseline);
        const size_t warm=total;
        graph(ctx,91,true,hi,ho);
        assert(total==warm);
        graph(ctx,510,true,hi,ho);
        assert(total>warm);
        // Simulate other live generator slots and cross the trim threshold once.
        if (mode==0) alloc_fp32(ctx,50000000);
        const auto peak=total;
        graph(ctx,91,true,hi,ho);
        assert(nnopt_gen_trim_scratch_between_utterances(nullptr)==0);
        assert(total==(peak>512ULL*1024*1024 ? 0 : peak));
        nnopt_gen_reclaim_scratch_after_drain();
        assert(live.empty());
    }
    assert(drains==1);
    // The compact Adreno layout aliases two temporary pairs. Small cancels
    // preserve reusable memory, large cancels reclaim it with just one drain.
    graph(ctx,110,true,true,true,true);
    auto small = total;
    assert(nnopt_gen_trim_scratch_between_utterances(nullptr,true)==0);
    assert(drains==2 && total==small && small>0);
    g_gen_arena.get(nullptr,480ULL*1024*1024);
    assert(total > 512ULL*1024*1024);
    assert(nnopt_gen_trim_scratch_between_utterances(nullptr,true)==0);
    assert(drains==3 && total==0 && live.empty());
    // Partial allocation, abort, drain and fresh smaller graph.
    g_gen_arena.budget=16*1024*1024;
    try { graph(ctx,110,true,false,false); assert(false); }
    catch (const std::runtime_error& e) { assert(std::strstr(e.what(),"budget exceeded")); }
    assert(total>0 && total<=g_gen_arena.budget);
    nnopt_gen_reclaim_scratch_after_drain();
    graph(ctx,4,true,false,false);
    fail_next=true;
    try { graph(ctx,6,true,false,false); assert(false); }
    catch (const std::runtime_error& e) { assert(std::strstr(e.what(),"allocation failed")); }
    assert(total==g_gen_arena.retained);
    nnopt_gen_reclaim_scratch_after_drain();
    assert(live.empty() && total==0);
    std::puts("Scratch layout, growth, pressure, failed allocation and cleanup passed");
}
