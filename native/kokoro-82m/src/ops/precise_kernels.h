// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <string>
namespace precise_conv {
// Strict float operations. Only one input-channel row is live at a time.
// For d>1, handle a residue class together. A separate measured version
// transposes residue classes to contiguous rows before applying the window.
inline const char* packSource=R"CLC(
__kernel void phasepack(__global const float *x,__global float *p,int L,int D,int H) {
    int i=get_global_id(0), c=get_global_id(1), phase=i/H, j=i-phase*H, t=j*D+phase;
    p[c*(D*H)+i]=t<L?x[c*L+t]:0.0f;
}
)CLC";
inline const char* core=R"CLC(
// Named components also work on drivers which reject vector subscripting.
inline float read20(__global const float* row,int i,int len) {
    return (i>=0 && i<len)?row[i]:0.0f;
}
inline VEC gather20(__global const float* row,int pos,int step,int len) {
    VEC v;
    v.s0=read20(row,pos,len);
    v.s1=read20(row,pos+step,len);
    v.s2=read20(row,pos+2*step,len);
    v.s3=read20(row,pos+3*step,len);
#if V == 8
    v.s4=read20(row,pos+4*step,len);
    v.s5=read20(row,pos+5*step,len);
    v.s6=read20(row,pos+6*step,len);
    v.s7=read20(row,pos+7*step,len);
#endif
    return v;
}
__kernel void NAME(__global const float *x, __global const float *w, __global float *y,
                   __global const float *b,int bias,int C,int L,int D) {
    const int o=get_global_id(0)*R, group=get_global_id(1);
    const int H=(L+D-1)/D, r=PHASE?group%D:0;
    const int u=PHASE?(group/D)*V:group*V;
    const int t=PHASE?u*D+r:u;
    if(t>=L || o>=C)return;
    const int pad=(TAPS-1)/2;
    VEC a[R];
    #pragma unroll
    for(int j=0;j<R;j++)a[j]=(VEC)0.0f;
#if DIRECT
    // Keep stock k,channel accumulation order.
    #pragma unroll
    for(int k=0;k<TAPS;k++){
        const int q=t+(k-pad)*D;
        for(int c=0;c<C;c++){
            __global const float* row=x+c*L;
            VEC v;
            if(q>=0 && q+V<=L) v=LOAD(0,row+q);
            else v=gather20(row,q,1,L);
            #pragma unroll
            for(int j=0;j<R;j++)a[j]+=w[((o+j)*C+c)*TAPS+k]*v;
        }
    }
#else
    const int step=PACKED?1:D;
    const int origin=(PACKED?u:t)-pad*step;
    const int len=PACKED?H:L;
    const int inside=origin>=0 && origin+(TAPS+V-2)*step<len;
    for(int c=0;c<C;c++){
        __global const float* row=x+(PACKED?(c*D+r)*H:c*L);
        VEC v;
        if(inside && step==1) v=LOAD(0,row+origin);
        else v=gather20(row,origin,step,len);
        #pragma unroll
        for(int k=0;k<TAPS;k++){
            if(k){
                int pos=origin+(k+V-1)*step;
                float next=(inside || (pos>=0 && pos<len))?row[pos]:0.0f;
                v=(VEC)(SHIFT,next);
            }
            #pragma unroll
            for(int j=0;j<R;j++)a[j]+=w[((o+j)*C+c)*TAPS+k]*v;
        }
    }
#endif
    #pragma unroll
    for(int j=0;j<R;j++){
        VEC sum=a[j];
        if(bias)sum+=b[o+j];
        if(D==1 && t+V<=L) STORE(sum,0,y+(o+j)*L+t);
        else {
            const int stride=PHASE?D:1;
            __global float* dst=y+(o+j)*L+t;
            dst[0]=sum.s0;
            if(t+stride<L) dst[stride]=sum.s1;
            if(t+2*stride<L) dst[2*stride]=sum.s2;
            if(t+3*stride<L) dst[3*stride]=sum.s3;
#if V == 8
            if(t+4*stride<L) dst[4*stride]=sum.s4;
            if(t+5*stride<L) dst[5*stride]=sum.s5;
            if(t+6*stride<L) dst[6*stride]=sum.s6;
            if(t+7*stride<L) dst[7*stride]=sum.s7;
#endif
        }
    }
}
)CLC";
struct Layout {int rows,width,x,y; bool direct,pack;};
inline Layout layout(int id) {
    constexpr Layout table[]={
        {8,4,1,64,false,false}, // id 0 is the already bound reference
        {8,4,1,64,false,false},{8,4,4,16,false,false},{8,4,2,32,false,false},
        {4,4,1,64,false,false},{4,4,4,16,false,false},{4,8,2,32,false,false},
        {8,4,2,32,true,false},{4,4,4,16,true,false},
        {4,4,4,16,false,true},{8,4,2,32,false,true},
        {8,4,1,32,false,false},{8,4,1,128,false,false},{8,8,2,32,false,false}
    };
    return table[id];
}
inline std::string source(int taps,Layout l){
    std::string v=std::to_string(l.width);
    return "#define NAME conv20\n#define TAPS "+std::to_string(taps)+
        "\n#define R "+std::to_string(l.rows)+"\n#define V "+v+"\n#define VEC float"+v+
        "\n#define LOAD vload"+v+"\n#define STORE vstore"+v+
        "\n#define SHIFT "+(l.width==8?"v.s1234,v.s567":"v.yzw")+
        "\n#define DIRECT "+(l.direct?"1":"0")+"\n#define PHASE "+(l.direct?"0":"1")+
        "\n#define PACKED "+(l.pack?"1":"0")+"\n"+core;
}
}
