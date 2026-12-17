// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
namespace dilated_conv {
inline constexpr const char* source=R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
// R output channels, B vectors of four adjacent outputs per work item.
// D1 reads the original tensor. D3 and D5 use packed phase rows.
__kernel void tile14(__global const half *in,__global const half4 *packed,
                     __read_only image2d_t weights,__global half *out,
#ifdef USE_BIAS
                     __global const half *bias,int hasBias,
#endif
                     int C,int L,int d,int tiles) {
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=R*get_global_id(0), j=get_global_id(1);
    int blocks=(tiles+B-1)/B;
    if(j>=d*blocks || oc>=C) return;
    int phase=j/blocks, col=(j-phase*blocks)*B;
    half4 a[R*B];
    #pragma unroll
    for(int i=0;i<R*B;i++) a[i]=(half4)(0);
    for(int ic=0;ic<C;ic++) {
        half4 x[G+B];
        #pragma unroll
        for(int h=0;h<G+B;h++) {
#if DIRECT
            int p=4*(col+h)-(2*G-1);
            __global const half* row=in+ic*L;
            if(p>=0 && p+3<L) x[h]=vload4(0,row+p);
            else {
                half4 z;
                z.x=(uint)p<(uint)L?row[p]:(half)0;
                z.y=(uint)(p+1)<(uint)L?row[p+1]:(half)0;
                z.z=(uint)(p+2)<(uint)L?row[p+2]:(half)0;
                z.w=(uint)(p+3)<(uint)L?row[p+3]:(half)0;
                x[h]=z;
            }
#else
            int pitch=tiles+G;
            x[h]=col+h<pitch?packed[(ic*d+phase)*pitch+col+h]:(half4)(0);
#endif
        }
        #pragma unroll
        for(int g=0;g<G;g++) {
            #pragma unroll
            for(int i=0;i<R;i++) {
                half4 w=read_imageh(weights,smp,(int2)(ic*G+g,oc+i));
                #pragma unroll
                for(int b=0;b<B;b++) {
                    half4 v=x[g+b], n=x[g+b+1];
                    half4 u=(half4)(v.yzw,n.x);
                    half4 z=(half4)(v.zw,n.xy);
                    half4 q=(half4)(v.w,n.xyz);
                    if(TRIM && g==G-1) a[i*B+b]+=w.x*v+w.y*u+w.z*z;
                    else a[i*B+b]+=w.x*v+w.y*u+w.z*z+w.w*q;
                }
            }
        }
    }
    #pragma unroll
    for(int b=0;b<B;b++) {
        int t=phase+4*(col+b)*d;
        if(t<L) {
            #pragma unroll
            for(int i=0;i<R;i++) {
                __global half* dst=out+(oc+i)*L+t;
                half4 y=a[i*B+b];
#ifdef USE_BIAS
                if(hasBias) y+=bias[oc+i];
#endif
                if(d==1 && t+3<L) vstore4(y,0,dst);
                else {
                    dst[0]=y.x;
                    if(t+d<L) dst[d]=y.y;
                    if(t+2*d<L) dst[2*d]=y.z;
                    if(t+3*d<L) dst[3*d]=y.w;
                }
            }
        }
    }
}
)CLC";
}
