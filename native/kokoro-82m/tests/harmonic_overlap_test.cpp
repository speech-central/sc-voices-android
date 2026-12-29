// SPDX-License-Identifier: Apache-2.0
#include "ops/harmonic_job.h"
#include <cassert>
#include <cstring>
#include "half_codec.h"

// Emulate the OpenCL transfers. In the nonblocking case the input arrives
// only when the real helper waits on its events.
struct _cl_command_queue { unsigned flushes=0, releases=0; };
struct _cl_mem { std::vector<uint16_t> values; };
struct _cl_event { cl_command_queue q; cl_mem from; void* to; size_t size; };
extern "C" {
cl_int clEnqueueReadBuffer(cl_command_queue q,cl_mem src,cl_bool blocking,size_t offset,
                           size_t bytes,void* dst,cl_uint,const cl_event*,cl_event* event) {
    assert(offset==0 && bytes==2*src->values.size());
    if(blocking) {
        assert(!event);
        std::memcpy(dst,src->values.data(),bytes);
    } else *event=new _cl_event{q,src,dst,bytes};
    return CL_SUCCESS;
}
cl_int clWaitForEvents(cl_uint count,const cl_event* events) {
    for(cl_uint i=0;i<count;++i) {
        const auto e=events[i];
        std::memcpy(e->to,e->from->values.data(),e->size);
    }
    return CL_SUCCESS;
}
cl_int clReleaseEvent(cl_event event) {
    ++event->q->releases;
    delete event;
    return CL_SUCCESS;
}
cl_int clFlush(cl_command_queue q) { ++q->flushes; return CL_SUCCESS; }
cl_int clFinish(cl_command_queue) { return CL_SUCCESS; }
}

int main() {
    _cl_mem weights,bias,f0;
    for(int i=1;i<=9;++i) weights.values.push_back(nnopt_f32_to_f16(0.8f/i));
    bias.values={nnopt_f32_to_f16(-0.002f)};
    for(int length:{258,672}) {
        f0.values.resize(length);
        for(int i=0;i<length;++i)
            f0.values[i]=nnopt_f32_to_f16((i%35<4)?0.f:150.f+40.f*std::sin(i*.09f));
        _cl_command_queue q;
        HarmonicJob serial,parallel;
        assert(!serial.begin(&q,&f0,&weights,&bias,length,false));
        assert(!serial.finish(length));
        assert(!parallel.begin(&q,&f0,&weights,&bias,length,true));
        assert(!parallel.finish(length));
        assert(q.flushes==1 && q.releases==3);
        const auto& ref=serial.spectrum();
        assert(ref.size()==size_t(22*(length*60+1)) && ref.size()==parallel.spectrum().size());
        assert(std::memcmp(ref.data(),parallel.spectrum().data(),ref.size()*sizeof(float))==0);
    }
    _cl_command_queue q;
    {
        HarmonicJob partial;
        assert(partial.begin(&q,&f0,&weights,nullptr,672,true)!=0);
    }
    assert(q.releases==2);
    nnopt_tts_begin(1);
    nnopt_tts_cancel(1);
    HarmonicJob cancelled;
    assert(!cancelled.begin(&q,&f0,&weights,&bias,672,true));
    assert(cancelled.finish(672)==-2 && q.releases==5);
}
