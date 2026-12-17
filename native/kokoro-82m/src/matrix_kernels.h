// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
// One work-item owns
// ROWS x 4 outputs. N is 768, 1024 or 2048. K is divisible by 4. M can have a tail.
namespace synthesis {
inline constexpr const char* source = R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#ifdef TILE_DOT
#pragma OPENCL EXTENSION cl_qcom_dot_product8 : enable
// Reorder the EXISTING packed bytes once per shared weight, without
// requantizing. Adjacent work-items now read consecutive output channels.
__kernel void interleave(__global const uint* oldW, __global uint* newW, int N, int Q) {
    int n = get_global_id(0), q = get_global_id(1);
    newW[q*N+n] = oldW[n*Q+q];
}
__kernel void tile(__global const uint* x, __global const uint* w, __global half* out,
                   int M, int N, int K, __global const float* sx,
                   __global const float* sw, __global const int* sums) {
    int n = get_global_id(0)*4, m = get_global_id(1)*ROWS;
    if (m >= M) return; // explicit workgroups may round up Y
    int Q = K/4;
    int4 acc[ROWS];
    #pragma unroll
    for (int r=0; r<ROWS; ++r) acc[r] = (int4)(0);
    for (int q=0; q<Q; ++q) {
        uint4 b = vload4(0, w+q*N+n);
        #pragma unroll
        for (int r=0; r<ROWS; ++r) {
            uint a = x[min(m+r,M-1)*Q+q];
            acc[r].x = qcom_dot8_acc(b.x,a,acc[r].x);
            acc[r].y = qcom_dot8_acc(b.y,a,acc[r].y);
            acc[r].z = qcom_dot8_acc(b.z,a,acc[r].z);
            acc[r].w = qcom_dot8_acc(b.w,a,acc[r].w);
        }
    }
    int4 z = vload4(0,sums+n)*128;
    float4 scale = vload4(0,sw+n);
    #pragma unroll
    for (int r=0; r<ROWS; ++r) {
        if (m+r<M) vstore_half4((sx[m+r]*scale)*convert_float4(acc[r]-z),0,out+(m+r)*N+n);
    }
}
#else
#ifdef TILE_TEXTURE
__constant sampler_t smp = CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
#define WEIGHT __read_only image2d_t
#define GET_W(c) convert_float4(read_imageh(w,smp,(int2)(k/4,n+(c))))
#else
#define WEIGHT __global const half*
#define GET_W(c) vload_half4(0,w+(n+(c))*K+k)
#endif
__kernel void tile(__global const half* x, WEIGHT w, __global half* out, int M, int N, int K) {
    int n = get_global_id(0)*4, m = get_global_id(1)*ROWS;
    if (m >= M) return; // explicit workgroups may round up Y
    float4 acc[ROWS];
    #pragma unroll
    for (int r=0; r<ROWS; ++r) acc[r] = (float4)(0.f);
    for (int k=0; k<K; k+=4) {
        float4 b0=GET_W(0), b1=GET_W(1), b2=GET_W(2), b3=GET_W(3);
        #pragma unroll
        for (int r=0; r<ROWS; ++r) {
            float4 a = vload_half4(0,x+min(m+r,M-1)*K+k);
            acc[r] += (float4)(dot(a,b0),dot(a,b1),dot(a,b2),dot(a,b3));
        }
    }
    #pragma unroll
    for (int r=0; r<ROWS; ++r) {
        if (m+r<M) vstore_half4(acc[r],0,out+(m+r)*N+n);
    }
}
#endif
)CLC";
}
