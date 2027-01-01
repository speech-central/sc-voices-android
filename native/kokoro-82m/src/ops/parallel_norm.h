// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "runtime_plan.h"
#include "opencl_context.h"

namespace synthesis {
inline constexpr char normSource[]=R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#ifdef USE_SUBGROUPS
#pragma OPENCL EXTENSION cl_khr_subgroups : enable
#endif
static inline float sum_row(float v, __local float* scratch) {
    int lane=get_local_id(0);
#ifdef USE_SUBGROUPS
    float part=sub_group_reduce_add(v);
    if (get_num_sub_groups()==1) return part;
    if (!get_sub_group_local_id()) scratch[get_sub_group_id()]=part;
    barrier(CLK_LOCAL_MEM_FENCE);
    if (!lane) {
        float a=scratch[0];
        for (uint j=1;j<get_num_sub_groups();++j)
            a+=scratch[j];
        scratch[0]=a;
    }
    barrier(CLK_LOCAL_MEM_FENCE);
#else
    scratch[lane]=v;
    barrier(CLK_LOCAL_MEM_FENCE);
    for (int step=32;step;step>>=1) {
        if (lane<step) {
            float b=scratch[lane+step];
            scratch[lane]+=b;
        }
        barrier(CLK_LOCAL_MEM_FENCE);
    }
#endif
    float result=scratch[0];
    barrier(CLK_LOCAL_MEM_FENCE);
    return result;
}

__kernel void norm768(__global const half* x, __global const half* gamma,
                      __global const half* beta, __global half* y, float eps) {
    __local float scratch[64];
    int lane=get_local_id(0), base=get_group_id(0)*768+lane;
    float values[12], sum=0;
    for (int i=0;i<12;++i) {
        values[i]=vload_half(base+i*64,x);
        sum+=values[i];
    }
    float mean=sum_row(sum,scratch)/768.f;
    float var=0;
    for (int i=0;i<12;++i) {
        values[i]-=mean;
        var+=values[i]*values[i];
    }
    float inv=rsqrt(sum_row(var,scratch)/768.f+eps);
    for (int i=0;i<12;++i) {
        int col=lane+i*64;
        vstore_half(values[i]*inv*vload_half(col,gamma)+vload_half(col,beta),base+i*64,y);
    }
}

)CLC";

// Each worker thread owns one OpenCL context. Remember driver rejections
// for the lifetime of the worker instead of retrying on every BERT layer.
class NormKernel {
    cl_kernel kernel=nullptr;
    bool attempted=false;
public:
    NormKernel()=default;
    NormKernel(const NormKernel&)=delete;
    NormKernel& operator=(const NormKernel&)=delete;
    ~NormKernel() { if (kernel) clReleaseKernel(kernel); }

    bool run(cl_context ctx, cl_device_id device, cl_command_queue queue, bool subgroups,
             int rows, cl_mem x, cl_mem gamma, cl_mem beta, cl_mem y, float eps) {
        if (!attempted) {
            attempted=true;
            cl_int rc=0;
            auto program=nnopt_build_program_cached(ctx,device,normSource,
                subgroups ? "-cl-std=CL2.0 -DUSE_SUBGROUPS=1" : "", "bert_norm768",&rc);
            if (program) {
                kernel=clCreateKernel(program,"norm768",&rc);
                clReleaseProgram(program);
            }
        }
        if (!kernel) return false;

        // Optional dispatch must check the raw statuses. The mandatory
        // profiler wrappers throw before the caller can run serial LayerNorm.
        const size_t local=64, global=size_t(rows)*local;
        if ((clSetKernelArg)(kernel,0,sizeof(x),&x) ||
            (clSetKernelArg)(kernel,1,sizeof(gamma),&gamma) ||
            (clSetKernelArg)(kernel,2,sizeof(beta),&beta) ||
            (clSetKernelArg)(kernel,3,sizeof(y),&y) ||
            (clSetKernelArg)(kernel,4,sizeof(eps),&eps) ||
            clEnqueueNDRangeKernel(queue,kernel,1,nullptr,&global,&local,0,nullptr,nullptr)) {
            clReleaseKernel(kernel);
            kernel=nullptr;
            return false;
        }
        return true;
    }
};

inline bool parallelNorm(cl_context ctx, cl_device_id device, cl_command_queue queue,
                         int rows, int width, cl_mem x, cl_mem gamma, cl_mem beta, cl_mem y, float eps) {
    if (!graph.bert || width!=768 || rows<=0 || graph.norm==NormMode::Serial) return false;
    static thread_local NormKernel subgroup, portable;
    if (graph.norm==NormMode::Subgroup && subgroup.run(ctx,device,queue,true,rows,x,gamma,beta,y,eps)) {
        if (graph.trace) ++graph.normSubgroup;
        return true;
    }
    if (!portable.run(ctx,device,queue,false,rows,x,gamma,beta,y,eps)) return false;
    if (graph.trace) ++graph.normLocal;
    return true;
}
}
