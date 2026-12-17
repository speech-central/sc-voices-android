// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
namespace texture_conv {
inline constexpr const char* packed=R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
// For a tap k at time t = phase + d*u, the input is
// x[phase + d*(u + k - left)]. Pack this layout once for all output
// channels. The padded row includes the full final vector lookahead.
__kernel void pack_phases(__global const half *in, __global half4 *packed,
                          int L, int d, int left, int pitch) {
    int col=get_global_id(0), row=get_global_id(1);
    if (col>=pitch) return;
    int c=row/d, phase=row-c*d;
    int t=phase+(4*col-left)*d;
    __global const half *src=in+c*L;
    half4 v;
    if (d==1 && t>=0 && t+3<L) v=vload4(0,src+t);
    else {
        v.x=(uint)t<(uint)L ? src[t] : (half)0;
        v.y=(uint)(t+d)<(uint)L ? src[t+d] : (half)0;
        v.z=(uint)(t+2*d)<(uint)L ? src[t+2*d] : (half)0;
        v.w=(uint)(t+3*d)<(uint)L ? src[t+3*d] : (half)0;
    }
    packed[row*pitch+col]=v;
}

__kernel void pack_scalar(__global const half *in, __global half4 *packed,
                          int L, int d, int left, int pitch) {
    int col=get_global_id(0), row=get_global_id(1);
    if (col>=pitch) return;
    int c=row/d, phase=row-c*d;
    int t=phase+(4*col-left)*d;
    __global const half *src=in+c*L;
    for(int k=0;k<4;++k) {
        int p=t+k*d;
        ((__global half*)packed)[4*(row*pitch+col)+k]=(p>=0 && p<L)?src[p]:(half)0;
    }
}
__kernel void phase3(__global const half4 *packed, __read_only image2d_t weights,
                     __global half *out, __global const half *bias, int hasBias,
                     int C, int L, int d, int tiles) {
    const int groups=1;
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=8*get_global_id(0), j=get_global_id(1);
    if (j>=d*tiles || oc>=C) return;
    int phase=j/tiles, col=j-phase*tiles;
    int pitch=tiles+groups;
    int offset=phase*pitch+col;
    half4 a[8];
    #pragma unroll
    for (int i=0;i<8;++i) a[i]=(half4)(0);
    for (int ic=0;ic<C;++ic,offset+=pitch*d) {
        half4 next=packed[offset];
        #pragma unroll
        for (int g=0;g<groups;++g) {
            half4 v0=next;
            next=packed[offset+g+1];
            half4 v1=(half4)(v0.yzw,next.x);
            half4 v2=(half4)(v0.zw,next.xy);
            half4 v3=(half4)(v0.w,next.xyz);
            int tx=ic*groups+g;
            #pragma unroll
            for (int i=0;i<8;++i) {
                half4 w=read_imageh(weights,smp,(int2)(tx,oc+i));
                if (0)
                    a[i]+=w.x*v0+w.y*v1+w.z*v2;
                else
                    a[i]+=w.x*v0+w.y*v1+w.z*v2+w.w*v3;
            }
        }
    }
    int t=phase+4*col*d;
    if (t>=L) return;
    #pragma unroll
    for (int i=0;i<8;++i) {
        half4 y=a[i];
        if (hasBias) y+=bias[oc+i];
        __global half *dst=out+(oc+i)*L+t;
        if (d==1 && t+3<L) vstore4(y,0,dst);
        else {
            dst[0]=y.x;
            if (t+d<L) dst[d]=y.y;
            if (t+2*d<L) dst[2*d]=y.z;
            if (t+3*d<L) dst[3*d]=y.w;
        }
    }
}
__kernel void phase7(__global const half4 *packed, __read_only image2d_t weights,
                     __global half *out, __global const half *bias, int hasBias,
                     int C, int L, int d, int tiles) {
    const int groups=2;
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=8*get_global_id(0), j=get_global_id(1);
    if (j>=d*tiles || oc>=C) return;
    int phase=j/tiles, col=j-phase*tiles;
    int pitch=tiles+groups;
    int offset=phase*pitch+col;
    half4 a[8];
    #pragma unroll
    for (int i=0;i<8;++i) a[i]=(half4)(0);
    for (int ic=0;ic<C;++ic,offset+=pitch*d) {
        half4 next=packed[offset];
        #pragma unroll
        for (int g=0;g<groups;++g) {
            half4 v0=next;
            next=packed[offset+g+1];
            half4 v1=(half4)(v0.yzw,next.x);
            half4 v2=(half4)(v0.zw,next.xy);
            half4 v3=(half4)(v0.w,next.xyz);
            int tx=ic*groups+g;
            #pragma unroll
            for (int i=0;i<8;++i) {
                half4 w=read_imageh(weights,smp,(int2)(tx,oc+i));
                if (0)
                    a[i]+=w.x*v0+w.y*v1+w.z*v2;
                else
                    a[i]+=w.x*v0+w.y*v1+w.z*v2+w.w*v3;
            }
        }
    }
    int t=phase+4*col*d;
    if (t>=L) return;
    #pragma unroll
    for (int i=0;i<8;++i) {
        half4 y=a[i];
        if (hasBias) y+=bias[oc+i];
        __global half *dst=out+(oc+i)*L+t;
        if (d==1 && t+3<L) vstore4(y,0,dst);
        else {
            dst[0]=y.x;
            if (t+d<L) dst[d]=y.y;
            if (t+2*d<L) dst[2*d]=y.z;
            if (t+3*d<L) dst[3*d]=y.w;
        }
    }
}
__kernel void phase11(__global const half4 *packed, __read_only image2d_t weights,
                     __global half *out, __global const half *bias, int hasBias,
                     int C, int L, int d, int tiles) {
    const int groups=3;
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=8*get_global_id(0), j=get_global_id(1);
    if (j>=d*tiles || oc>=C) return;
    int phase=j/tiles, col=j-phase*tiles;
    int pitch=tiles+groups;
    int offset=phase*pitch+col;
    half4 a[8];
    #pragma unroll
    for (int i=0;i<8;++i) a[i]=(half4)(0);
    for (int ic=0;ic<C;++ic,offset+=pitch*d) {
        half4 next=packed[offset];
        #pragma unroll
        for (int g=0;g<groups;++g) {
            half4 v0=next;
            next=packed[offset+g+1];
            half4 v1=(half4)(v0.yzw,next.x);
            half4 v2=(half4)(v0.zw,next.xy);
            half4 v3=(half4)(v0.w,next.xyz);
            int tx=ic*groups+g;
            #pragma unroll
            for (int i=0;i<8;++i) {
                half4 w=read_imageh(weights,smp,(int2)(tx,oc+i));
                if (0)
                    a[i]+=w.x*v0+w.y*v1+w.z*v2;
                else
                    a[i]+=w.x*v0+w.y*v1+w.z*v2+w.w*v3;
            }
        }
    }
    int t=phase+4*col*d;
    if (t>=L) return;
    #pragma unroll
    for (int i=0;i<8;++i) {
        half4 y=a[i];
        if (hasBias) y+=bias[oc+i];
        __global half *dst=out+(oc+i)*L+t;
        if (d==1 && t+3<L) vstore4(y,0,dst);
        else {
            dst[0]=y.x;
            if (t+d<L) dst[d]=y.y;
            if (t+2*d<L) dst[2*d]=y.z;
            if (t+3*d<L) dst[3*d]=y.w;
        }
    }
}
__kernel void trim3(__global const half4 *packed, __read_only image2d_t weights,
                     __global half *out, __global const half *bias, int hasBias,
                     int C, int L, int d, int tiles) {
    const int groups=1;
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=8*get_global_id(0), j=get_global_id(1);
    if (j>=d*tiles || oc>=C) return;
    int phase=j/tiles, col=j-phase*tiles;
    int pitch=tiles+groups;
    int offset=phase*pitch+col;
    half4 a[8];
    #pragma unroll
    for (int i=0;i<8;++i) a[i]=(half4)(0);
    for (int ic=0;ic<C;++ic,offset+=pitch*d) {
        half4 next=packed[offset];
        #pragma unroll
        for (int g=0;g<groups;++g) {
            half4 v0=next;
            next=packed[offset+g+1];
            half4 v1=(half4)(v0.yzw,next.x);
            half4 v2=(half4)(v0.zw,next.xy);
            half4 v3=(half4)(v0.w,next.xyz);
            int tx=ic*groups+g;
            #pragma unroll
            for (int i=0;i<8;++i) {
                half4 w=read_imageh(weights,smp,(int2)(tx,oc+i));
                if (g==groups-1)
                    a[i]+=w.x*v0+w.y*v1+w.z*v2;
                else
                    a[i]+=w.x*v0+w.y*v1+w.z*v2+w.w*v3;
            }
        }
    }
    int t=phase+4*col*d;
    if (t>=L) return;
    #pragma unroll
    for (int i=0;i<8;++i) {
        half4 y=a[i];
        if (hasBias) y+=bias[oc+i];
        __global half *dst=out+(oc+i)*L+t;
        if (d==1 && t+3<L) vstore4(y,0,dst);
        else {
            dst[0]=y.x;
            if (t+d<L) dst[d]=y.y;
            if (t+2*d<L) dst[2*d]=y.z;
            if (t+3*d<L) dst[3*d]=y.w;
        }
    }
}
__kernel void trim7(__global const half4 *packed, __read_only image2d_t weights,
                     __global half *out, __global const half *bias, int hasBias,
                     int C, int L, int d, int tiles) {
    const int groups=2;
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=8*get_global_id(0), j=get_global_id(1);
    if (j>=d*tiles || oc>=C) return;
    int phase=j/tiles, col=j-phase*tiles;
    int pitch=tiles+groups;
    int offset=phase*pitch+col;
    half4 a[8];
    #pragma unroll
    for (int i=0;i<8;++i) a[i]=(half4)(0);
    for (int ic=0;ic<C;++ic,offset+=pitch*d) {
        half4 next=packed[offset];
        #pragma unroll
        for (int g=0;g<groups;++g) {
            half4 v0=next;
            next=packed[offset+g+1];
            half4 v1=(half4)(v0.yzw,next.x);
            half4 v2=(half4)(v0.zw,next.xy);
            half4 v3=(half4)(v0.w,next.xyz);
            int tx=ic*groups+g;
            #pragma unroll
            for (int i=0;i<8;++i) {
                half4 w=read_imageh(weights,smp,(int2)(tx,oc+i));
                if (g==groups-1)
                    a[i]+=w.x*v0+w.y*v1+w.z*v2;
                else
                    a[i]+=w.x*v0+w.y*v1+w.z*v2+w.w*v3;
            }
        }
    }
    int t=phase+4*col*d;
    if (t>=L) return;
    #pragma unroll
    for (int i=0;i<8;++i) {
        half4 y=a[i];
        if (hasBias) y+=bias[oc+i];
        __global half *dst=out+(oc+i)*L+t;
        if (d==1 && t+3<L) vstore4(y,0,dst);
        else {
            dst[0]=y.x;
            if (t+d<L) dst[d]=y.y;
            if (t+2*d<L) dst[2*d]=y.z;
            if (t+3*d<L) dst[3*d]=y.w;
        }
    }
}
__kernel void trim11(__global const half4 *packed, __read_only image2d_t weights,
                     __global half *out, __global const half *bias, int hasBias,
                     int C, int L, int d, int tiles) {
    const int groups=3;
    const sampler_t smp=CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int oc=8*get_global_id(0), j=get_global_id(1);
    if (j>=d*tiles || oc>=C) return;
    int phase=j/tiles, col=j-phase*tiles;
    int pitch=tiles+groups;
    int offset=phase*pitch+col;
    half4 a[8];
    #pragma unroll
    for (int i=0;i<8;++i) a[i]=(half4)(0);
    for (int ic=0;ic<C;++ic,offset+=pitch*d) {
        half4 next=packed[offset];
        #pragma unroll
        for (int g=0;g<groups;++g) {
            half4 v0=next;
            next=packed[offset+g+1];
            half4 v1=(half4)(v0.yzw,next.x);
            half4 v2=(half4)(v0.zw,next.xy);
            half4 v3=(half4)(v0.w,next.xyz);
            int tx=ic*groups+g;
            #pragma unroll
            for (int i=0;i<8;++i) {
                half4 w=read_imageh(weights,smp,(int2)(tx,oc+i));
                if (g==groups-1)
                    a[i]+=w.x*v0+w.y*v1+w.z*v2;
                else
                    a[i]+=w.x*v0+w.y*v1+w.z*v2+w.w*v3;
            }
        }
    }
    int t=phase+4*col*d;
    if (t>=L) return;
    #pragma unroll
    for (int i=0;i<8;++i) {
        half4 y=a[i];
        if (hasBias) y+=bias[oc+i];
        __global half *dst=out+(oc+i)*L+t;
        if (d==1 && t+3<L) vstore4(y,0,dst);
        else {
            dst[0]=y.x;
            if (t+d<L) dst[d]=y.y;
            if (t+2*d<L) dst[2*d]=y.z;
            if (t+3*d<L) dst[3*d]=y.w;
        }
    }
}
)CLC";
}
