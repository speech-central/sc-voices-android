// SPDX-License-Identifier: Apache-2.0
// Exercise the actual mapping, ordered uploads and error handling on the host.
// The recording OpenCL implementation stores only a tag for each tensor.
#include "weights.h"
#include <algorithm>
#include <cassert>
#include <cstring>
#include <fstream>
#include <iostream>
#include <thread>

struct _cl_mem { uint16_t tag; size_t size; };
static int sentinel;
static auto ctx = reinterpret_cast<cl_context>(&sentinel);
static const auto owner = std::this_thread::get_id();
static size_t live = 0;
static bool failSecond = false;
static std::vector<uint16_t> uploads;

extern "C" {
cl_mem CL_API_CALL clCreateBuffer(cl_context c, cl_mem_flags flags, size_t bytes, void* ptr, cl_int* rc) {
    assert(std::this_thread::get_id() == owner && c == ctx);
    assert(flags == (CL_MEM_READ_ONLY | CL_MEM_COPY_HOST_PTR) && bytes >= 2 && ptr);
    if (failSecond && live) { *rc = CL_MEM_OBJECT_ALLOCATION_FAILURE; return nullptr; }
    if (bytes == 524288) {
        for (int row = 0; row < 1024; ++row)
            for (int k = 0; k < 64; ++k) {
                uint64_t value;
                std::memcpy(&value, static_cast<unsigned char*>(ptr) + 8*(1024*k+row), 8);
                assert(value == uint64_t(row*64+k));
            }
    }
    uint16_t tag;
    std::memcpy(&tag, ptr, sizeof(tag));
    uploads.push_back(tag);
    ++live;
    *rc = CL_SUCCESS;
    return new _cl_mem{tag,bytes};
}
cl_int CL_API_CALL clReleaseMemObject(cl_mem object) {
    assert(object && live);
    delete object;
    --live;
    return CL_SUCCESS;
}
// Readback is disabled just as in the app.
cl_int CL_API_CALL clGetContextInfo(cl_context, cl_context_info, size_t, void*, size_t*) { std::abort(); }
cl_command_queue CL_API_CALL clCreateCommandQueue(cl_context, cl_device_id, cl_command_queue_properties, cl_int*) { std::abort(); }
cl_int CL_API_CALL clReleaseCommandQueue(cl_command_queue) { std::abort(); }
cl_int CL_API_CALL clEnqueueReadBuffer(cl_command_queue,cl_mem,cl_bool,size_t,size_t,void*,cl_uint,const cl_event*,cl_event*) { std::abort(); }
}

int main(int argc, char** argv) {
    assert(argc == 2);
    const std::string data = std::string(argv[1]) + "/weights.bin", meta = data + ".json";
    // Tensor offsets cross several page-hint windows and differ from key order.
    {
        std::ofstream out(data, std::ios::binary);
        uint16_t tag=0;
        for (size_t off : {0, 8, 8388608, 25165824}) {
            ++tag;
            out.seekp(off);
            out.write(reinterpret_cast<const char*>(&tag), 2);
        }
    }
    std::ofstream(meta) << R"({"tensors":{
        "last":{"offset":25165824,"size":2,"shape":[1],"dtype":"float16"},
        "first":{"offset":0,"size":8,"shape":[4],"dtype":"float16"},
        "third":{"offset":8388608,"size":4,"shape":[1],"dtype":"float32"},
        "second":{"offset":8,"size":2,"shape":[1],"dtype":"float16"}}})";
    for (bool ordered : {false,true}) {
        {
            Weights w;
            uploads.clear();
            assert(w.load(data,meta,ctx,ordered) && uploads.empty());
            assert(w.pre_allocate_all() && w.pre_allocate_all());
            if (!ordered) std::sort(uploads.begin(),uploads.end());
            assert((uploads == std::vector<uint16_t>{1,2,3,4}));
            assert(w.get_buffer("first")->tag==1 && w.get_buffer("first")->size==8);
            assert(w.get_buffer("third")->tag==3 && w.get_buffer("last")->tag==4);
        }
        assert(live==0);
    }
    {
        Weights w;
        failSecond = true;
        assert(w.load(data,meta,ctx,true));
        assert(!w.pre_allocate_all() && live==1);
    }
    assert(!live);
    {
        Weights w;
        std::ofstream(meta) << R"({"tensors":{"bad":{"offset":25165824,"size":4}}})";
        assert(w.load(data,meta,ctx,true) && !w.pre_allocate_all() && !live);
    }
#ifdef NNOPT_USE_FP16
    failSecond = false;
    uploads.clear();
    {
        std::ofstream f(data, std::ios::binary);
        for (uint64_t n = 0; n < 65536; ++n)
            f.write(reinterpret_cast<const char*>(&n), sizeof(n));
    }
    std::ofstream(meta) << R"({"tensors":{
        "test.weight_hh_l0":{"offset":0,"size_bytes":524288,"shape":[1024,256],"dtype":"float16"},
        "test.weight_hh_l0_reverse":{"offset":0,"size_bytes":524288,"shape":[1024,256],"dtype":"float16"}}})";
    {
        Weights w;
        assert(w.load(data,meta,ctx,true));
        assert(w.get_buffer("test.weight_hh_l0") && w.pre_allocate_all());
        assert(w.pre_allocate_all() && live == 2 && uploads.size() == 2);
    }
    assert(!live);
#endif
    std::cout << "Weight ordering, reuse, failure cleanup and bounds passed\n";
}
