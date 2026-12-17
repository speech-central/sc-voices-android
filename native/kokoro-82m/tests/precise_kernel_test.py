# SPDX-License-Identifier: GPL-3.0-or-later
"""Compile the actual precise generator kernel bodies as scalar C++ with vector shims.
Checks host geometry, padded tails, bias, shifted lanes and phase packing.
Does not test driver code generation or GPU timings.
"""
from pathlib import Path
import os, subprocess, tempfile
native=Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory() as tmp:
    p=Path(tmp)
    flags=[os.environ.get('CXX','c++'),'-std=c++17','-I'+str(native/'src')]
    (p/'dump.cpp').write_text('''
#include "ops/precise_kernels.h"
#include "ops/c_windows.h"
#include <fstream>
int main(){
 std::ofstream("pack")<<precise_conv::packSource;
 std::ofstream("window")<<kCWindows;
 for(int k:{3,7,11})for(int id:{1,4,6,7,8,9,10,13})
   std::ofstream(std::to_string(k)+"_"+std::to_string(id))<<precise_conv::source(k,precise_conv::layout(id));
}''')
    def build(name):
        subprocess.run(flags+['-O1',name+'.cpp','-o',name],cwd=p,check=True)
        subprocess.run([str(p/name)],cwd=p,check=True)
    build("dump")
    shim='''
#include <cmath>
#include <cassert>
#include <cstdio>
#include <vector>
#include <random>
#include "ops/precise_kernels.h"
#define __kernel
#define __global
static int gid[2];
int get_global_id(int i){return gid[i];}
template<int N> struct Vec {
    float a[N];
    Vec(float value=0){for(auto& x:a)x=value;}
    // Model the restriction of the Adreno 619 driver even if the host
    // OpenCL front end happens to accept vector indexing.
    float& operator[](int)=delete;
    Vec& operator+=(Vec b){for(int i=0;i<N;i++)a[i]+=b.a[i];return *this;}
    friend Vec operator+(Vec a,Vec b){return a+=b;}
    friend Vec operator*(float s,Vec b){for(auto& x:b.a)x*=s;return b;}
};
using float4=Vec<4>; using float8=Vec<8>;
template<int N> Vec<N> shift(Vec<N> v,float x){
    for(int i=0;i<N-1;i++) v.a[i]=v.a[i+1];
    v.a[N-1]=x;return v;
}
template<int N> Vec<N> load(int,const float* x){
    Vec<N> v;
    for(int i=0;i<N;i++)v.a[i]=x[i];return v;
}
template<int N> void store(Vec<N> v,int,float* x){
    for(int i=0;i<N;i++)x[i]=v.a[i];
}
#define vload4 load<4>
#define vload8 load<8>
#define vstore4 store
#define vstore8 store
'''
    code=shim+''.join(f'#define s{i} a[{i}]\n' for i in range(8))+(p/'pack').read_text()
    win=(p/'window').read_text()
    assert '(float4)(v.yzw,' in win
    win=win.replace('(float4)(v.yzw,','shift(v,')
    code+='namespace narrow {\n'+win+'\n}\nnamespace wide {\n#define WIDE 1\n'+win+'\n#undef WIDE\n}\n'
    for k in [3,7,11]:
        for i in [1,4,6,7,8,9,10,13]:
            src=(p/f'{k}_{i}').read_text()
            assert '(VEC)(SHIFT,next)' in src
            code+=f'namespace variant{k}_{i} {{\n'+src.replace('(VEC)(SHIFT,next)','shift(v,next)')+'\n}\n'
            code+=''.join('#undef '+line.split()[1]+'\n' for line in src.splitlines() if line.startswith('#define '))
    code+='''
int main(){
 int tests=0,windows=0;std::mt19937 gen(8);
 for(int K:{3,7,11})for(int C:{128,256})for(int L:{1,2,3,4,5,6,7,8,13,26,39})for(int D:{1,3,5}){
    std::vector<float>x(C*L),b(C),w(C*C*K),ref(C*L);
    for(auto ptr:{&x,&b,&w})for(float& v:*ptr)v=(int(gen()%17)-8)*0.0625f;
    int bias=L%2;
    for(int o=0;o<C;o++)for(int t=0;t<L;t++){
      float sum=bias?b[o]:0.f;
      for(int c=0;c<C;c++)for(int k=0;k<K;k++){
        int i=t+(k-K/2)*D;
        if(i>=0&&i<L)sum+=w[(o*C+c)*K+k]*x[c*L+i];
      }
      ref[o*L+t]=sum;
    }
    if(D==1)for(int width:{4,8}){
      auto window=width==4?narrow::c_window:wide::c_window;
      int rows=32/width;
      std::vector<float> actual(C*L+8,NAN);
      for(gid[0]=0;gid[0]<C/rows;gid[0]++)for(gid[1]=0;gid[1]<64;gid[1]++)
        window(x.data(),w.data(),actual.data(),b.data(),bias,C,C,L,L,K,K/2,D);
      assert(std::equal(ref.begin(),ref.end(),actual.begin()));
      for(int i=C*L;i<C*L+8;i++)assert(std::isnan(actual[i]));
      windows++;
    }
    int H=(L+D-1)/D;
    std::vector<float> pack(C*D*H,NAN);
    for(gid[0]=0;gid[0]<D*H;gid[0]++)for(gid[1]=0;gid[1]<C;gid[1]++)phasepack(x.data(),pack.data(),L,D,H);
    for(int id=1;id<=13;id++){
      if(D==1 && (id==9||id==10))continue;
      auto a=precise_conv::layout(id);
      auto kernel=variant3_1::conv20;
      int family=(id<=3||id==11||id==12)?1:id==5?4:id;
'''
    for k in [3,7,11]:
        for i in [1,4,6,7,8,9,10,13]:
            code+=f'if(K=={k}&&family=={i})kernel=variant{k}_{i}::conv20;\n'
    code+='''
      int n=a.direct?(L+a.width-1)/a.width:((H+a.width-1)/a.width)*D;
      std::vector<float> actual(C*L,NAN);
      for(gid[0]=0;gid[0]<C/a.rows;gid[0]++)for(gid[1]=0;gid[1]<((n+a.y-1)/a.y)*a.y;gid[1]++)
        kernel(a.pack?pack.data():x.data(),w.data(),actual.data(),b.data(),bias,C,L,D);
      assert(actual==ref);tests++;
    }
 }
 printf("%d generated kernel comparisons and %d C window comparisons passed",tests,windows);puts("");
}'''
    (p/'check.cpp').write_text(code)
    build("check")
