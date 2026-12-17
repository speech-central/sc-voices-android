// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_pitch.h"
#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdio>

static size_t lane;
static float smoothstep(float lo,float hi,float x) {
    const float t=std::clamp((x-lo)/(hi-lo),0.f,1.f);
    return t*t*(3-2*t);
}
#define __kernel
#define __global
#define get_global_id(x) lane
#include "pitch16_body.h"

static bool failLaunch,failArgs;
static float scale;
static size_t entries;
static int called;
cl_int clSetKernelArg(cl_kernel,cl_uint k,size_t,const void *p) {
    if (k==1) scale=*static_cast<const float*>(p);
    return failArgs?-1:0;
}
cl_int clEnqueueNDRangeKernel(cl_command_queue,cl_kernel,cl_uint,const size_t*,const size_t* n,const size_t*,cl_uint,const cl_event*,cl_event*) {
    ++called; entries=*n; return failLaunch?-1:0;
}

int main(){
    for(int pct=76;pct<=124;pct++){
        float prev=-1;
        for(int j=0;j<=5000;j++) {
            float hz=j/10.f;
            float data[]={-100,hz,500};
            lane=1;
            pitch16(data,pct/100.f);
            assert(data[0]==-100 && data[2]==500);
            if(hz<=10 || pct==100) assert(data[1]==hz);
            if(hz>10) assert(data[1]>10);
            if(hz>=50) assert(std::abs(data[1]-hz*pct/100.f)<.0002f);
            assert(data[1]>=prev);
            prev=data[1];
        }
    }
    cl_kernel k=reinterpret_cast<cl_kernel>(1);
    cl_mem m=reinterpret_cast<cl_mem>(1);
    for (float f:{.75f,1.f,1.25f}) assert(!native_pitch::apply(nullptr,k,m,717,f));
    assert(!called);
    assert(!native_pitch::apply(nullptr,nullptr,m,717,.8f));
    assert(native_pitch::apply(nullptr,k,m,718,.8f) && entries==718 && scale==.8f);
    failArgs=true;
    assert(!native_pitch::apply(nullptr,k,m,718,1.2f) && called==1);
    failArgs=false;failLaunch=true;
    assert(!native_pitch::apply(nullptr,k,m,718,1.2f) && called==2);
    puts("F0 curve, neutral and range bypass, launch and fallback passed");
}
