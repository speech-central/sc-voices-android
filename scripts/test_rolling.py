#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare the DOT8 sliding kernel with independent scalar convolution."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1] / "native/kokoro-82m"
shim = (root / 'tests/host_vectors.h').read_text() + r"""
#define mul24(a,b) ((a)*(b))
#define mad24(a,b,c) (mul24(a,b)+(c))
void vstore_half(float v,int offset,half* output) {
    assert(output[offset] == sentinel);
    output[offset] = v;
}
"""
source = (root / 'src/ops/dot8_window.h').read_text().split('R"CLC(')[1].split(')CLC"')[0]
for i, component in enumerate('xyzw'):
    source = source.replace('.s'+str(i), '.'+component)
# Convert vector spelling and scalar broadcast to C++. Avoid C++17 negative shifts.
source = source.replace('(float4)((float)(A.x', 'float4((float)(A.x')
source = source.replace('r4 += (float)bias[ocb + J];', 'r4 += float4(bias[ocb + J]);')
source = source.replace('wsum[ocb + J] << 7', 'wsum[ocb + J] * 128')
main = r"""
int main() {
    std::mt19937 rng(840);
    int count=0;
    constexpr int N=16;
    for (int C : {16,128,256}) for(int K : {3,7,11})
    for(int L : {1,2,3,4,5,31,32,33,257}) for(int bias : {0,1}) {
        const int Q=C/4, P=K/2;
        std::vector<uint> x((L+2*P+4)*Q,0x80808080u), w(N*K*Q);
        std::vector<int> sums(N);
        std::vector<float> sw(N),b(N),output(N*L+8,sentinel);
        float sa=1.f/32;
        for(int i=P*Q;i<(P+L)*Q;i++) x.at(i)=rng();
        for(int n=0;n<N;n++){
            b[n]=n-7;
            sw[n]=(n%3+1)/1024.f;
            for(int k=0;k<K*Q;k++){
                uint word=rng();
                w.at(n*K*Q+k)=word;
                for(int r=0;r<4;r++) sums[n]+=int8_t(word>>(r*8));
            }
        }
        for(ids[0]=0;ids[0]<=N/I8_OCT;++ids[0])
        for(ids[1]=0;ids[1]<=(L+3)/4;++ids[1])
            conv1d_i8_rolling(x.data(),w.data(),sw.data(),sums.data(),&sa,output.data()+4,
                              b.data(),bias,C,N,L,K,1);
        for(int n=0;n<N;n++) for(int t=0;t<L;t++){
            int dot=0;
            for(int k=0;k<K;k++) for(int ch=0;ch<C;ch++){
                const int shift=8*(ch%4);
                int weight=int8_t(w.at((n*K+k)*Q+ch/4)>>shift);
                int activation=int((x.at((t+k)*Q+ch/4)>>shift)&255u)-128;
                dot+=weight*activation;
            }
            assert(output.at(4+n*L+t)==dot*(sw[n]*sa)+(bias?b[n]:0));
        }
        for(int i=0;i<4;i++) assert(output[i]==sentinel && output[N*L+4+i]==sentinel);
        ++count;
    }
    printf("DOT8 rolling %d-channel tiles passed %d cases\n",I8_OCT,count);
}
"""
with tempfile.TemporaryDirectory() as d:
    path = Path(d) / 'rolling.cpp'
    path.write_text(shim + source + main)
    for rows in (4, 8):
        binary = Path(d) / 'check'
        subprocess.run([os.environ.get('CXX', 'c++'), '-std=c++17', '-O2',
                        f'-DI8_OCT={rows}', str(path), '-o', str(binary)], check=True)
        subprocess.run([str(binary)], check=True)
