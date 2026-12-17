#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Exercise packed OpenCL indexing on a CPU using small exact integer data.
The scalar shim cannot validate GPU compiler behavior or half rounding.
"""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
text = (root / "native/kokoro-82m/src/ops/packed_kernels.h").read_text()
src = text.split('R"CLC(')[1].split(')CLC"')[0]
src = src.replace('(half4)(0.0h)', 'half4(0)').replace('(int2)(tx,oc+i)', 'int2(tx,oc+i)')
for i, lanes in enumerate(['v0.y,v0.z,v0.w,next.x', 'v0.z,v0.w,next.x,next.y', 'v0.w,next.x,next.y,next.z']):
    pattern = ['v0.yzw,next.x', 'v0.zw,next.xy', 'v0.w,next.xyz'][i]
    assert pattern in src
    src = src.replace('(half4)('+pattern+')', 'half4('+lanes+')')

shim = r"""
#include <algorithm>
#include <cassert>
#include <cstdio>
#include <random>
#include <vector>
#define __kernel
#define __global
#define __read_only
#define CLK_NORMALIZED_COORDS_FALSE 0
#define CLK_ADDRESS_CLAMP_TO_EDGE 4
#define CLK_FILTER_NEAREST 16
using uint=unsigned;
using half=float;
using sampler_t=int;
int ids[2];
int get_global_id(int i){return ids[i];}
struct int2 {int x,y; int2(int a,int b):x(a),y(b){}};
struct half4 {
    half x,y,z,w;
    half4()=default;
    half4(half v):x(v),y(v),z(v),w(v){}
    half4(half a,half b,half c,half d):x(a),y(b),z(c),w(d){}
    half4& operator+=(half4 a){x+=a.x; y+=a.y; z+=a.z; w+=a.w; return *this;}
    half4 operator+(half4 a) const {return {x+a.x,y+a.y,z+a.z,w+a.w};}
    friend half4 operator*(half t,half4 a){return {t*a.x,t*a.y,t*a.z,t*a.w};}
};
half4 vload4(int offset,const half* row) {
    auto p=row+4*offset;
    return {p[0],p[1],p[2],p[3]};
}
void vstore4(half4 v,int offset,half* row) {
    auto p=row+4*offset;
    p[0]=v.x; p[1]=v.y; p[2]=v.z; p[3]=v.w;
}
using image2d_t=const half*;
int stride;
half4 read_imageh(image2d_t img,int,int2 xy) {return vload4(xy.x,img+xy.y*stride);}
"""
main = r"""
int main() {
    std::mt19937 rng(619);
    auto sample=[&](){ return half(int(rng()%5)-2); };
    int cases=0;
    for (int c:{8,16,128,256}) for (int L:{1,2,3,4,5,6,7,9,13,16,17,20,23,24,25,31,32,33,127,128,129,3380,20281}) {
        if (c>=128 && L!=17) continue;
        if (L>129 && c!=8) continue;
        std::vector<half> x(c*L),bias(c);
        std::generate(x.begin(),x.end(),sample);
        std::generate(bias.begin(),bias.end(),sample);
        for(auto pack:{pack_scalar,pack_phases}) for (int K:{3,7,11}) for (int d:{1,3,5}) {
            int groups=(K+1)/4,tiles=(L+4*d-1)/(4*d),pitch=tiles+groups;
            int left=(K-1)/2;
            stride=c*(K+1);
            std::vector<half> w(c*stride);
            for (int i=0;i<c*stride;i++) w[i]=(i%(K+1)==K) ? 0 : sample();
            std::vector<half4> packed(c*d*pitch,half4(-999));
            for (ids[1]=0;ids[1]<c*d;ids[1]++)
                for (ids[0]=0;ids[0]<(pitch+63)/64*64;ids[0]++)
                    pack(x.data(),packed.data(),L,d,left,pitch);
            std::vector<half> ref(c*L);
            for (int oc=0;oc<c;++oc) for (int t=0;t<L;++t) {
                for (int ic=0;ic<c;ic++) for (int k=0;k<K;k++) {
                    int u=t+d*(k-left);
                    if (u>=0 && u<L) ref[oc*L+t]+=x[ic*L+u]*w[oc*stride+ic*(K+1)+k];
                }
            }
            for (auto kernel:{phase3,phase7,phase11,trim3,trim7,trim11}) {
                if ((kernel==phase3||kernel==trim3) && K!=3) continue;
                if ((kernel==phase7||kernel==trim7) && K!=7) continue;
                if ((kernel==phase11||kernel==trim11) && K!=11) continue;
                for (int use:{0,1}) {
                    std::vector<half> y(c*L+32,-99999);
                    for (ids[1]=0;ids[1]<(tiles*d+31)/32*32;ids[1]++)
                        for (ids[0]=0;ids[0]<c/8;ids[0]++)
                            kernel(packed.data(),w.data(),y.data(),bias.data(),use,c,L,d,tiles);
                    for (int i=0;i<c*L;i++) assert(y[i]==ref[i]+use*bias[i/L]);
                    for (int i=0;i<32;i++) assert(y[c*L+i]==-99999);
                    ++cases;
                }
            }
        }
    }
    std::printf("%d packed convolution cases passed\n",cases);
}
"""
with tempfile.TemporaryDirectory() as work:
    cpp = Path(work) / 'phases.cpp'
    cpp.write_text(shim + src + main)
    exe = Path(work) / 'phases'
    subprocess.run([os.environ.get('CXX','c++'), '-std=c++17','-O2',str(cpp),'-o',str(exe)],check=True)
    subprocess.run([str(exe)],check=True)
