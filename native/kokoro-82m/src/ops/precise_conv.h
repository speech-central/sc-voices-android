// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "precise_kernels.h"
#include "opencl_context.h"
namespace precise_conv {
struct Cache {
    struct Entry { bool tried=false; cl_kernel handle=nullptr; };
    Entry variants[3][14]{},pack;
    size_t capacity=0;
    cl_mem temp=nullptr;
    ~Cache(){
        if(temp)clReleaseMemObject(temp);
        for(auto& group:variants)for(auto& e:group)if(e.handle)clReleaseKernel(e.handle);
        if(pack.handle)clReleaseKernel(pack.handle);
    }
    cl_kernel get(cl_context ctx,cl_device_id dev,int k,int id) {
        // Workgroup sizes do not require separate compiled programs.
        int family=(id<=3 || id==11 || id==12)?1:(id==5?4:id);
        auto& e=id?variants[(k-3)/4][family]:pack;
        if(e.tried)return e.handle;
        e.tried=true;
        std::string code=id?source(k,layout(id)):std::string(packSource);
        cl_int rc=0;
        cl_program p=nnopt_build_program_cached(ctx,dev,code.c_str(),"",
            id ? "precise_residual" : "precise_phase_pack",&rc);
        if (!p) return nullptr;
        e.handle=clCreateKernel(p,id?"conv20":"phasepack",&rc);
        clReleaseProgram(p);
        return e.handle;
    }
    cl_mem scratch(cl_context ctx,size_t size) {
        if(size>24u*1024*1024)return nullptr;
        if(capacity<size){
            cl_int rc=0;
            cl_mem m=clCreateBuffer(ctx,CL_MEM_READ_WRITE,size,nullptr,&rc);
            if(!m)return nullptr;
            if(temp)clReleaseMemObject(temp);
            temp=m;capacity=size;
        }
        return temp;
    }
};
struct Conv {
    cl_context ctx;cl_device_id dev;cl_command_queue q;
    cl_mem x,w,y,b;
    int bias,c,len,k,d;
    int launch(int id)const {
        static thread_local Cache cache;
        Layout a=layout(id);
        auto kernel=cache.get(ctx,dev,k,id);
        if(!kernel)return CL_INVALID_KERNEL;
        int h=(len+d-1)/d;
        cl_mem input=x;
        if(a.pack){
            auto pack=cache.get(ctx,dev,k,0);
            input=cache.scratch(ctx,size_t(c)*h*d*sizeof(float));
            size_t gs[]={size_t(h*d),size_t(c)};
            if(!input || !pack || clSetKernelArg(pack,0,sizeof(x),&x) ||
               clSetKernelArg(pack,1,sizeof(input),&input) || clSetKernelArg(pack,2,sizeof(len),&len) ||
               clSetKernelArg(pack,3,sizeof(d),&d) || clSetKernelArg(pack,4,sizeof(h),&h) ||
               clEnqueueNDRangeKernel(q,pack,2,nullptr,gs,nullptr,0,nullptr,nullptr)) return -1;
        }
        cl_int rc=0;
        auto arg=[&](int i,auto v){if(!rc)rc=clSetKernelArg(kernel,i,sizeof(v),&v);};
        arg(0,input);arg(1,w);arg(2,y);arg(3,b);arg(4,bias);arg(5,c);arg(6,len);arg(7,d);
        if(rc)return rc;
        int n=a.direct?(len+a.width-1)/a.width:((h+a.width-1)/a.width)*d;
        size_t gs[]={size_t(c/a.rows),size_t((n+a.y-1)/a.y*a.y)};
        size_t ls[]={size_t(a.x),size_t(a.y)};
        return clEnqueueNDRangeKernel(q,kernel,2,nullptr,gs,ls,0,nullptr,nullptr);
    }
};
}
