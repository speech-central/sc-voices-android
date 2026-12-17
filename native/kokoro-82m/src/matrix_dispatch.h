// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "runtime_plan.h"
#include "opencl_context.h"
#include "matrix_kernels.h"
#include <unordered_map>

namespace synthesis {
// One worker owns one model and one OpenCL context for its lifetime.
// The interleaved cache references immutable quantized model weights only.
enum Family {Texture, Dot};
struct Session {
    struct Variant { bool attempted=false; cl_kernel tile=nullptr; };
    Variant kernels[2][3]{};
    cl_kernel pack=nullptr;
    std::unordered_map<cl_mem,cl_mem> weights;
    ~Session() {
        for (auto& family:kernels) for (auto& v:family) if (v.tile) clReleaseKernel(v.tile);
        if (pack) clReleaseKernel(pack);
        for (auto& entry:weights) clReleaseMemObject(entry.second);
    }
    cl_kernel build(cl_command_queue q, Family family, int rows);
    cl_mem packed(cl_command_queue q, cl_mem w, int n, int k);
};
inline cl_context context(cl_command_queue queue) {
    cl_context ctx = nullptr;
    if (clGetCommandQueueInfo(queue,CL_QUEUE_CONTEXT,sizeof(ctx),&ctx,nullptr)) return nullptr;
    return ctx;
}
inline cl_kernel Session::build(cl_command_queue queue, Family family, int rows) {
    auto& variant = kernels[family][rows == 2 ? 0 : rows == 4 ? 1 : 2];
    if (variant.attempted) return variant.tile;
    variant.attempted = true;
    cl_context ctx = context(queue);
    cl_device_id dev = nullptr;
    if (!ctx || clGetCommandQueueInfo(queue,CL_QUEUE_DEVICE,sizeof(dev),&dev,nullptr)) return nullptr;
    const std::string code = family==Dot ? packedKhr(source) : source;
    if (code.empty()) return nullptr;
    std::string opts = "-cl-fast-relaxed-math -DROWS=" + std::to_string(rows);
    opts += family==Dot ? " -cl-std=CL3.0 -DTILE_DOT=1" : " -DTILE_TEXTURE=1";
    cl_int rc=0;
    cl_program p=nnopt_build_program_cached(ctx,dev,code.c_str(),opts.c_str(),
        family==Dot ? "packed_khr_tile" : "texture_tile",&rc);
    if (!p) return nullptr;
    if (family==Dot && !pack) pack=clCreateKernel(p,"interleave",&rc);
    if (!rc) variant.tile=clCreateKernel(p,"tile",&rc);
    clReleaseProgram(p);
    return variant.tile;
}
inline cl_mem Session::packed(cl_command_queue q, cl_mem w, int n, int k) {
    auto it = weights.find(w);
    if (it != weights.end()) return it->second;
    auto ctx = context(q);
    if (!ctx || !pack || weights.size() >= 18u) return nullptr;
    int width = k/4;
    cl_int rc = 0;
    cl_mem dst = clCreateBuffer(ctx,CL_MEM_READ_WRITE,size_t(n)*width*sizeof(cl_uint),nullptr,&rc);
    if (!dst) return nullptr;
    const size_t size[] = {size_t(n),size_t(width)};
    if (clSetKernelArg(pack,0,sizeof(w),&w) || clSetKernelArg(pack,1,sizeof(dst),&dst) ||
        clSetKernelArg(pack,2,sizeof(n),&n) || clSetKernelArg(pack,3,sizeof(width),&width) ||
        clEnqueueNDRangeKernel(q,pack,2,nullptr,size,nullptr,0,nullptr,nullptr)) {
        clReleaseMemObject(dst);
        return nullptr;
    }
    weights.emplace(w,dst);
    return dst;
}

inline bool tile(cl_command_queue q,Family family,int m,int n,int k,
                 cl_mem x,cl_mem w,cl_mem out,cl_mem sx=nullptr,
                 cl_mem sw=nullptr,cl_mem sums=nullptr) {
    const int id=matrixId(plan,matrixLayer(m,n,k),family==Dot);
    if (!id) return false;
    static thread_local Session session;
    auto launch = [&]() -> cl_int {
        const Layout cfg = layout(id);
        auto kernel = session.build(q,family,cfg.rows);
        if (!kernel) return CL_INVALID_KERNEL;
        auto weights = family == Dot ? session.packed(q,w,n,k) : w;
        if (!weights) return CL_INVALID_MEM_OBJECT;
        cl_int rc = 0;
        auto arg = [&](cl_uint i, auto value) {
            if (!rc) rc = clSetKernelArg(kernel,i,sizeof(value),&value);
        };
        arg(0,x); arg(1,weights); arg(2,out); arg(3,m); arg(4,n); arg(5,k);
        if (family == Dot) { arg(6,sx); arg(7,sw); arg(8,sums); }
        if (rc) return rc;
        const size_t g[] = {size_t(n/4),cfg.height(m)};
        const size_t l[] = {cfg.x,cfg.y};
        return clEnqueueNDRangeKernel(q,kernel,2,nullptr,g,cfg.x ? l : nullptr,0,nullptr,nullptr);
    };
    if (launch()!=CL_SUCCESS) return false;
    if (graph.trace) {
        if (graph.decoder) ++graph.decoderTiles;
        else ++graph.bertTiles;
        if (family==Dot) ++graph.dotMatrices;
    }
    return true;
}
}
