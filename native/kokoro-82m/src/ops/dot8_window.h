// Rolling variant of conv1d_i8_t8x4. Same packed data, integer dot
// products, bias, scale and tail handling. Compiled only on a confirmed DOT8 path.
#pragma once
static constexpr const char* kDot8Window = R"CLC(
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#pragma OPENCL EXTENSION cl_qcom_dot_product8 : enable
#ifndef I8_OCT
#define I8_OCT 4
#endif
#if defined(I8_WAVE_HALF)
#pragma OPENCL EXTENSION cl_qcom_reqd_sub_group_size : enable
__attribute__((qcom_reqd_sub_group_size("half")))
#elif defined(I8_WAVE_FULL)
#pragma OPENCL EXTENSION cl_qcom_reqd_sub_group_size : enable
__attribute__((qcom_reqd_sub_group_size("full")))
#endif
__kernel void conv1d_i8_rolling(__global const uint* xq, __global const uint* wq,
                             __global const float* sw, __global const int* wsum,
                             __global const float* sa,
                             __global half* out, __global const half* bias,
                             int has_bias, int C_in, int C_out, int L_out,
                             int K, int dilation) {
    int ocb = (int)get_global_id(0) * I8_OCT;
    int ol0 = (int)get_global_id(1) * 4;
    if (ocb >= C_out || ol0 >= L_out) return;
    int Cq = C_in >> 2;
    int wrow = mul24(K, Cq);
    int wbase = mul24(ocb, wrow);
    int4 a0 = (int4)0, a1 = (int4)0, a2 = (int4)0, a3 = (int4)0;
#if I8_OCT == 8
    int4 a4 = (int4)0, a5 = (int4)0, a6 = (int4)0, a7 = (int4)0;
#endif
    if (dilation != 1) return;
    // Each activation row packs four channels per uint. For each 16-channel
    // group keep three rows and only fetch the new right edge at each tap.
    for (int icq = 0; icq < Cq; icq += 4) {
        int xb = mul24(ol0, Cq) + icq;
        uint4 x0 = vload4(0, xq + xb);
        uint4 x1 = vload4(0, xq + xb + Cq);
        uint4 x2 = vload4(0, xq + xb + 2 * Cq);
        for (int k = 0; k < K; ++k) {
            int wo = wbase + mul24(k, Cq);
            uint4 x3 = vload4(0, xq + xb + 3 * Cq);
            #define I8_ROW(A, J) { uint4 w = vload4(0, wq + wo + mul24(J, wrow) + icq); \
                A.x = qcom_dot8_acc(w.s3, x0.s3, qcom_dot8_acc(w.s2, x0.s2, qcom_dot8_acc(w.s1, x0.s1, qcom_dot8_acc(w.s0, x0.s0, A.x)))); \
                A.y = qcom_dot8_acc(w.s3, x1.s3, qcom_dot8_acc(w.s2, x1.s2, qcom_dot8_acc(w.s1, x1.s1, qcom_dot8_acc(w.s0, x1.s0, A.y)))); \
                A.z = qcom_dot8_acc(w.s3, x2.s3, qcom_dot8_acc(w.s2, x2.s2, qcom_dot8_acc(w.s1, x2.s1, qcom_dot8_acc(w.s0, x2.s0, A.z)))); \
                A.w = qcom_dot8_acc(w.s3, x3.s3, qcom_dot8_acc(w.s2, x3.s2, qcom_dot8_acc(w.s1, x3.s1, qcom_dot8_acc(w.s0, x3.s0, A.w)))); }
            I8_ROW(a0, 0) I8_ROW(a1, 1) I8_ROW(a2, 2) I8_ROW(a3, 3)
#if I8_OCT == 8
            I8_ROW(a4, 4) I8_ROW(a5, 5) I8_ROW(a6, 6) I8_ROW(a7, 7)
#endif
            #undef I8_ROW
            x0 = x1; x1 = x2; x2 = x3;
            xb += Cq;
        }
    }
    float s_a = sa[0];
    int oc_last = C_out - 1 - ocb;
    int rem = L_out - ol0;
    #define I8_ST(J, A) if (J <= oc_last) { \
        float sc = sw[ocb + J] * s_a; \
        int zc = wsum[ocb + J] << 7; \
        float4 r4 = (float4)((float)(A.x - zc), (float)(A.y - zc), \
                             (float)(A.z - zc), (float)(A.w - zc)) * sc; \
        if (has_bias) r4 += (float)bias[ocb + J]; \
        __global half* o = out + mad24(ocb + J, L_out, ol0); \
        if (rem >= 4) { vstore_half4(r4, 0, o); } \
        else { vstore_half(r4.x, 0, o); \
               if (rem > 1) vstore_half(r4.y, 1, o); \
               if (rem > 2) vstore_half(r4.z, 2, o); } }
    I8_ST(0, a0) I8_ST(1, a1) I8_ST(2, a2) I8_ST(3, a3)
#if I8_OCT == 8
    I8_ST(4, a4) I8_ST(5, a5) I8_ST(6, a6) I8_ST(7, a7)
#endif
    #undef I8_ST
}
)CLC";
