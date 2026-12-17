// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "opencl_context.h"
#include "runtime_plan.h"
#include "packed_kernels.h"
#include "dilated_kernel.h"
namespace texture_conv {
struct Session {
    cl_kernel tile4[2]{},phase[2][3]{},pack=nullptr,scalar=nullptr;
    cl_mem workspace=nullptr;
    size_t bytes=0;
    ~Session() {
        for (auto k:tile4) if (k) clReleaseKernel(k);
        if (scalar) clReleaseKernel(scalar);
        if (workspace) clReleaseMemObject(workspace);
        if (pack) clReleaseKernel(pack);
        for (auto& group:phase) for (auto k:group) if (k) clReleaseKernel(k);
    }
    void build(cl_context ctx, cl_device_id dev, const std::string& opts) {
        cl_int rc=0;
        for (int i=0;i<2;++i) {
            const std::string flags="-cl-fast-relaxed-math -DR=4 -DB=1 -DG="+
                std::to_string(i+2)+" -DTRIM=1 -DDIRECT=0 -DUSE_BIAS=1";
            auto program=nnopt_build_program_cached(ctx,dev,dilated_conv::source,flags.c_str(),"dilated_tile",&rc);
            if (program) {
                tile4[i]=clCreateKernel(program,"tile14",&rc);
                clReleaseProgram(program);
            }
        }
        auto prog=nnopt_build_program_cached(ctx,dev,packed,opts.c_str(),"packed_phases",&rc);
        if (!prog) return;
        scalar=clCreateKernel(prog,"pack_scalar",&rc);
        pack=clCreateKernel(prog,"pack_phases",&rc);
        phase[0][2]=clCreateKernel(prog,"phase11",&rc);
        phase[1][0]=clCreateKernel(prog,"trim3",&rc);
        phase[1][1]=clCreateKernel(prog,"trim7",&rc);
        clReleaseProgram(prog);
    }
    bool reserve(cl_command_queue q, size_t size) {
        if (size<=bytes) return true;
        cl_context ctx=nullptr;
        if (size>24u*1024*1024 || clGetCommandQueueInfo(q,CL_QUEUE_CONTEXT,sizeof(ctx),&ctx,nullptr)) return false;
        cl_int rc=0;
        auto tmp=clCreateBuffer(ctx,CL_MEM_READ_WRITE,size,nullptr,&rc);
        if (!tmp) return false;
        if (workspace) clReleaseMemObject(workspace);
        bytes=size;
        workspace=tmp;
        return true;
    }
};
inline thread_local Session session;
inline bool residual(cl_command_queue q,cl_mem in,cl_mem weights,cl_mem out,cl_mem bias,
                     int hasBias,int C,int L,int K,int d) {
    const int key=synthesis::shape(C,K,d);
    if (key<0 || L<1 || L>100000 || in==out) return false;
    const int tiles=(L+4*d-1)/(4*d), groups=(K+1)/4, left=(K-1)/2, pitch=tiles+groups;
    auto& s=session;
    auto launch=[&](int option) -> cl_int {
        const bool tile=option!=0;
        const int id=synthesis::texturePack(key);
        if ((!tile && !id) || (tile && groups<2)) return CL_INVALID_KERNEL;
        constexpr size_t local[][2]={{4,32},{4,32},{2,64}};
        const size_t* l=local[option];
        const size_t y=tiles*d;
        const size_t g[]={size_t(C)/(tile?4:8),((y+l[1]-1)/l[1])*l[1]};
        auto core=tile ? s.tile4[groups-2] : s.phase[(id-1)%2][groups-1];
        auto prep=(tile ? C==128 : id>2) ? s.scalar : s.pack;
        if (!prep || !core) return CL_INVALID_KERNEL;
        if (!s.reserve(q,size_t(C)*d*pitch*8)) return CL_MEM_OBJECT_ALLOCATION_FAILURE;
        cl_int rc=0;
        auto arg=[&](cl_kernel kernel,cl_uint i,auto value) {
            if (!rc) rc=clSetKernelArg(kernel,i,sizeof(value),&value);
        };
        arg(prep,0,in); arg(prep,1,s.workspace); arg(prep,2,L);
        arg(prep,3,d); arg(prep,4,left); arg(prep,5,pitch);
        if (tile) arg(core,0,in);
        const cl_uint shift=tile ? 1 : 0;
        arg(core,shift,s.workspace); arg(core,shift+1,weights); arg(core,shift+2,out);
        arg(core,shift+3,bias); arg(core,shift+4,hasBias); arg(core,shift+5,C);
        arg(core,shift+6,L); arg(core,shift+7,d); arg(core,shift+8,tiles);
        if (rc) return rc;
        const size_t pg[]={size_t((pitch+63)/64*64),size_t(C*d)},pl[]={64,1};
        rc=clEnqueueNDRangeKernel(q,prep,2,nullptr,pg,pl,0,nullptr,nullptr);
        if (rc) return rc;
        return clEnqueueNDRangeKernel(q,core,2,nullptr,g,l,0,nullptr,nullptr);
    };
    const int tile=synthesis::textureTile(key);
    const bool tuned=tile && launch(tile)==CL_SUCCESS;
    if (!tuned && launch(0)!=CL_SUCCESS) return false;
    if (synthesis::graph.trace) {
        ++synthesis::graph.packs;
        if (tuned) ++synthesis::graph.tuned;
    }
    return true;
}
}
