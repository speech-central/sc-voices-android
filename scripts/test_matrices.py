#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Execute the matrix kernel bodies as scalar C++ against independent references.
No GPU or SDK required. This checks indexing, math, and tails, not driver behavior.
"""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = (root / 'native/kokoro-82m/src/matrix_kernels.h').read_text()
src = src.split('R"CLC(')[1].split(')CLC"')[0]
# OpenCL vector constructors have cast syntax. Other operations below use
# plain C++ overloads. Test values and scales are exactly representable.
src = src.replace('(float4)(dot(', 'float4(dot(').replace('(int2)(k/4,', 'int2(k/4,')
shim = (Path(__file__).resolve().parents[1] / "native/kokoro-82m/tests/host_vectors.h").read_text()
main = r"""
int main(){
    std::mt19937 rng(619);
    for(auto dims: {std::pair<int,int>{768,768},{2048,768},{768,2048}
#if (defined(TILE_TEXTURE) && ROWS==4) || defined(TILE_DOT)
        // Lab12 texture and Lab17 DOT8 decoder widths, including odd packed widths.
        ,{1024,516},{1024,1092},{1024,1544},{1024,3072},{1024,3272}
#endif
    }){
        int N=dims.first,K=dims.second;
        stride=K;
        std::vector<half> w(N*K);
        std::vector<int> sums(N);
        std::vector<uint> packed(N*K/4),transposed(N*K/4);
        std::vector<float> sw(N);
        for(int n=0;n<N;++n){
            sw[n]=(1+(n%3))/4096.f;
            for(int k=0;k<K;++k){
                int a=int(rng()%255)-127;
                w.at(n*K+k)=a;
                packed.at((n*K+k)/4)|=uint(uint8_t(a))<<(8*(k%4));
                sums[n]+=a;
            }
        }
#ifdef TILE_DOT
        for(ids[0]=0;ids[0]<N;ids[0]++) for(ids[1]=0;ids[1]<K/4;ids[1]++)
            interleave(packed.data(),transposed.data(),N,K/4);
#endif
        for(int M:{8,9,10,11,12,13,14,15}){
            std::vector<half> x(M*K),out(M*N+64*N,sentinel);
            std::vector<uint> xq(M*K/4);
            std::vector<float> sx(M);
            for(int i=0;i<M*K;++i){
                uint a=rng()%256;
                xq[i/4]|=a<<(8*(i%4));
                x[i]=int(a)-128;
                sx[i/K]=(1+(i/K)%3)/256.f;
            }
            for(ids[0]=0;ids[0]<N/4;++ids[0]) for(ids[1]=0;ids[1]<((M+ROWS-1)/ROWS+7)/8*8;++ids[1]){
#ifdef TILE_DOT
                tile(xq.data(),transposed.data(),out.data(),M,N,K,sx.data(),sw.data(),sums.data());
#else
                tile(x.data(),w.data(),out.data(),M,N,K);
#endif
            }
            for(int m=0;m<M;++m) for(int n=0;n<N;++n){
                int sum=0;
                for(int k=0;k<K;++k) sum+=int(x[m*K+k])*int(w[n*K+k]);
                float ref=float(sum);
#ifdef TILE_DOT
                ref*=sx[m]*sw[n];
#endif
                assert(out.at(m*N+n)==ref);
            }
            for(int i=M*N;i<int(out.size());++i) assert(out[i]==sentinel);
        }
    }
}
"""
with tempfile.TemporaryDirectory() as work:
    cpp = Path(work) / 'tiles.cpp'
    cpp.write_text(shim + src + main)
    exe = Path(work) / 'tiles'
    for mode in ['TILE_DOT', 'TILE_TEXTURE', 'TILE_BUFFER']:
        for rows in (2, 4, 8):
            subprocess.run([os.environ.get('CXX','c++'), '-std=c++17', '-O2',
                            '-D'+mode, '-DROWS='+str(rows), str(cpp), '-o', str(exe)],check=True)
            subprocess.run([str(exe)],check=True)
            print(mode, rows, 'x 4 passed')
