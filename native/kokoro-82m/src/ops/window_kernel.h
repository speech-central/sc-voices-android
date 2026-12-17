// Sliding FP16 convolution. Compiled separately for safe fallback.
#pragma once
static constexpr const char* kWindowSource = R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
inline half4 window_load(__global const half* row, int i, int len) {
    if (i >= 0 && i + 3 < len) return vload4(0, row + i);
    return (half4)((uint)i < (uint)len ? row[i] : (half)0,
                   (uint)(i+1) < (uint)len ? row[i+1] : (half)0,
                   (uint)(i+2) < (uint)len ? row[i+2] : (half)0,
                   (uint)(i+3) < (uint)len ? row[i+3] : (half)0);
}
#if defined(HT_WAVE_HALF)
#pragma OPENCL EXTENSION cl_qcom_reqd_sub_group_size : enable
__attribute__((qcom_reqd_sub_group_size("half")))
#elif defined(HT_WAVE_FULL)
#pragma OPENCL EXTENSION cl_qcom_reqd_sub_group_size : enable
__attribute__((qcom_reqd_sub_group_size("full")))
#endif
__kernel void conv1d_ht_window(__global const half* in,
                             __read_only image2d_t Wimg,
                             __global half* out,
                             __global const half* bias, int has_bias,
                             int C_in, int C_out, int L_in, int L_out,
                             int K_pad, int padding, int dilation) {
    const sampler_t smp = CLK_NORMALIZED_COORDS_FALSE | CLK_ADDRESS_CLAMP_TO_EDGE | CLK_FILTER_NEAREST;
    int ocb = (int)get_global_id(0) * 8;
    int ol0 = (int)get_global_id(1) * 4;
    if (ocb >= C_out || ol0 >= L_out) return;
    half4 a0 = (half4)(0.0h), a1 = (half4)(0.0h), a2 = (half4)(0.0h), a3 = (half4)(0.0h);
    half4 a4 = (half4)(0.0h), a5 = (half4)(0.0h), a6 = (half4)(0.0h), a7 = (half4)(0.0h);
    int Kp4 = K_pad >> 2;
    int il_base = ol0 - padding;
    // Dilation one only. A tile spans K_pad + 3 elements, but the last
    // vector fetch touches one extra lane. Guard it even for padded taps.
    const int interior = il_base >= 0 && il_base + K_pad + 3 < L_in;
    for (int ic = 0; ic < C_in; ++ic) {
        __global const half* row = in + mul24(ic, L_in);
        int txb = mul24(ic, Kp4);
        half4 next = interior ? vload4(0, row + il_base) : window_load(row, il_base, L_in);
        for (int k4 = 0; k4 < Kp4; ++k4) {
            int il = il_base + (k4 << 2) + 4;
            half4 v0 = next;
            next = interior ? vload4(0, row + il) : window_load(row, il, L_in);
            half4 v1 = (half4)(v0.yzw, next.x);
            half4 v2 = (half4)(v0.zw, next.xy);
            half4 v3 = (half4)(v0.w, next.xyz);
            int tx = txb + k4;
            half4 w;
            #define HT_ROW(A, J) { w = read_imageh(Wimg, smp, (int2)(tx, ocb + J)); \
                A += w.x * v0 + w.y * v1 + w.z * v2 + w.w * v3; }
            HT_ROW(a0, 0) HT_ROW(a1, 1) HT_ROW(a2, 2) HT_ROW(a3, 3)
            HT_ROW(a4, 4) HT_ROW(a5, 5) HT_ROW(a6, 6) HT_ROW(a7, 7)
            #undef HT_ROW
        }
    }
    int oc_last = C_out - 1 - ocb;
    if (has_bias) {
        a0 += bias[ocb];
        if (1 <= oc_last) a1 += bias[ocb + 1];
        if (2 <= oc_last) a2 += bias[ocb + 2];
        if (3 <= oc_last) a3 += bias[ocb + 3];
        if (4 <= oc_last) a4 += bias[ocb + 4];
        if (5 <= oc_last) a5 += bias[ocb + 5];
        if (6 <= oc_last) a6 += bias[ocb + 6];
        if (7 <= oc_last) a7 += bias[ocb + 7];
    }
    int rem = L_out - ol0;
    if (rem >= 4) {
        #define HT_ST4(J, A) if (J <= oc_last) vstore4(A, 0, out + mul24(ocb + J, L_out) + ol0);
        HT_ST4(0, a0) HT_ST4(1, a1) HT_ST4(2, a2) HT_ST4(3, a3)
        HT_ST4(4, a4) HT_ST4(5, a5) HT_ST4(6, a6) HT_ST4(7, a7)
        #undef HT_ST4
    } else {
        #define HT_TAIL(J, A) if (J <= oc_last) { __global half* o = out + mul24(ocb + J, L_out) + ol0; \
            o[0] = A.x; if (rem > 1) o[1] = A.y; if (rem > 2) o[2] = A.z; }
        HT_TAIL(0, a0) HT_TAIL(1, a1) HT_TAIL(2, a2) HT_TAIL(3, a3)
        HT_TAIL(4, a4) HT_TAIL(5, a5) HT_TAIL(6, a6) HT_TAIL(7, a7)
        #undef HT_TAIL
    }
}

)CLC";
