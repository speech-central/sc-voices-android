// SPDX-License-Identifier: GPL-3.0-or-later
// Host restricts this to equal
// 128/256 channel counts, odd kernels, unit dilation and same padding.
static const char* kCWindows = R"CLC(
// Use named vector components even on edge tiles. Some Adreno compilers
// reject indexing a vector with a loop variable before unrolling.
inline float c_read(__global const float* row, int i, int length) {
    return (i>=0 && i<length) ? row[i] : 0.f;
}
__kernel void c_window(__global const float* x, __global const float* w,
    __global float* y, __global const float* b, int bias, int C, int O,
    int L, int T, int K, int pad, int dilation) {
#ifdef WIDE
    typedef float8 vec;
    enum { width = 8, rows = 4 };
#else
    typedef float4 vec;
    enum { width = 4, rows = 8 };
#endif
    int t = get_global_id(1)*width, o = get_global_id(0)*rows;
    if (t >= T || o >= O) return;
    #ifdef WIDE
    vec a[4];
#else
    vec a[8];
#endif
    #pragma unroll
    for(int j=0;j<rows;++j) a[j]=(vec)(0.f);
    int stride=C*K;
    w += o*stride;
#ifdef WIDE
    // Same accumulation order as t8x4. Each weight spans eight time positions.
    for(int k=0;k<K;++k) {
        int pos=t-pad+k;
        if(pos+7<0 || pos>=L) continue;
        for(int c=0;c<C;++c) {
            __global const float* row=x+c*L;
            vec v;
            if(pos>=0 && pos+7<L) v=vload8(0,row+pos);
            else {
                v.s0=c_read(row,pos,L);
                v.s1=c_read(row,pos+1,L);
                v.s2=c_read(row,pos+2,L);
                v.s3=c_read(row,pos+3,L);
                v.s4=c_read(row,pos+4,L);
                v.s5=c_read(row,pos+5,L);
                v.s6=c_read(row,pos+6,L);
                v.s7=c_read(row,pos+7,L);
            }
            #pragma unroll
            for(int j=0;j<4;++j) a[j]=w[j*stride+c*K+k]*v+a[j];
        }
    }
#else
    // Shift three lanes forward each tap. Changes reduction order, not precision.
    for(int c=0;c<C;++c) {
        __global const float* row=x+c*L;
        int pos=t-pad;
        vec v=(vec)(0.f);
        v.s1=c_read(row,pos,L);
        v.s2=c_read(row,pos+1,L);
        v.s3=c_read(row,pos+2,L);
        for(int k=0;k<K;++k) {
            int next=pos+k+3;
            v=(float4)(v.yzw,(next>=0 && next<L)?row[next]:0.f);
            #pragma unroll
            for(int j=0;j<8;++j) a[j]=w[j*stride+c*K+k]*v+a[j];
        }
    }
#endif
    #pragma unroll
    for(int j=0;j<rows;++j) {
        vec val=a[j];
        if(bias) val+=b[o+j];
        __global float* dest=y+(o+j)*T+t;
        if(t+width<=T) {
#ifdef WIDE
            vstore8(val,0,dest);
#else
            vstore4(val,0,dest);
#endif
        } else {
            dest[0]=val.s0;
            if(t+1<T) dest[1]=val.s1;
            if(t+2<T) dest[2]=val.s2;
#ifdef WIDE
            if(t+3<T) dest[3]=val.s3;
            if(t+4<T) dest[4]=val.s4;
            if(t+5<T) dest[5]=val.s5;
            if(t+6<T) dest[6]=val.s6;
#endif
        }
    }
}
)CLC";
