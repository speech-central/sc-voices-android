// SPDX-License-Identifier: GPL-3.0-or-later
// Scalar OpenCL substitutes used only in generated C++ test sources.

#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <random>
#include <vector>
#define __global
#define __kernel
#define __read_only
#define __constant const
#define CLK_NORMALIZED_COORDS_FALSE 0
#define CLK_ADDRESS_CLAMP_TO_EDGE 4
#define CLK_FILTER_NEAREST 16
using uint = unsigned;
using half = float;
using sampler_t = int;
using std::min;
int ids[2];
int get_global_id(int d) {return ids[d];}
struct int2 {int x,y; int2(int a,int b):x(a),y(b){}};
template<class T> struct Vec {
    T x,y,z,w;
    Vec()=default;
    explicit Vec(T a):x(a),y(a),z(a),w(a){}
    Vec(T a,T b,T c,T d):x(a),y(b),z(c),w(d){}
    Vec& operator+=(Vec v){x+=v.x;y+=v.y;z+=v.z;w+=v.w;return *this;}
    Vec operator-(Vec v) const {return {x-v.x,y-v.y,z-v.z,w-v.w};}
    Vec operator*(Vec v) const {return {x*v.x,y*v.y,z*v.z,w*v.w};}
    Vec operator*(T a) const {return *this*Vec(a);}
    friend Vec operator*(T a,Vec v){return v*a;}
};
using int4=Vec<int>; using uint4=Vec<uint>; using float4=Vec<float>;
float4 convert_float4(int4 a){return {float(a.x),float(a.y),float(a.z),float(a.w)};}
float4 convert_float4(float4 a){return a;}
template<class T> Vec<T> vload4(int off,const T* p) {
    p+=4*off; return {p[0],p[1],p[2],p[3]};
}
float4 vload_half4(int off,const half* p){return vload4(off,p);}
int stride;
using image2d_t=const half*;
float4 read_imageh(image2d_t w, int, int2 pos){ return vload4(pos.x,w+stride*pos.y); }
const float sentinel=-1234567;
void vstore_half4(float4 a,int off,half* p){
    p+=4*off;
    for(int i=0;i<4;++i) assert(p[i]==sentinel);
    p[0]=a.x;p[1]=a.y;p[2]=a.z;p[3]=a.w;
}
float dot(float4 a,float4 b){return a.x*b.x+a.y*b.y+a.z*b.z+a.w*b.w;}
int qcom_dot8_acc(uint w,uint x,int a){
    for(int j=0;j<4;++j) {a+=int(int8_t(w&255))*int(x&255); w>>=8;x>>=8;}
    return a;
}
