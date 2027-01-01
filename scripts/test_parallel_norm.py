#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Check the 64-lane BERT LayerNorm kernel against a double-precision reference. Requires g++ 13+."""
import subprocess
import tempfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
source = (root / "native/kokoro-82m/src/ops/parallel_norm.h").read_text()
source = source.split('R"CLC(')[1].split(')CLC"')[0]
source = source.replace('__local float scratch[64]', 'static float scratch[64]')
shim = r"""
#include <barrier>
#include <cmath>
#include <thread>
#include <vector>
#include <cassert>
#include <iostream>
using half=_Float16;

#define __global
#define __local
#define __kernel
thread_local int id;
std::barrier syncPoint(64);
#define barrier(x) syncPoint.arrive_and_wait()
int get_local_id(int) { return id; }
int get_group_id(int) { return 1; }
// Model one or more subgroups. Synchronize the workgroup for this host test.
int width;
int get_num_sub_groups() { return 64/width; }
int get_sub_group_local_id() { return id%width; }
int get_sub_group_id() { return id/width; }
float sub_group_reduce_add(float v) {
    static float lanes[64];
    lanes[id]=v;
    syncPoint.arrive_and_wait();
    float result=0;
    for (int i=0;i<width;++i) result+=lanes[get_sub_group_id()*width+i];
    syncPoint.arrive_and_wait();
    return result;
}
float vload_half(int i,const half* p) { return p[i]; }
void vstore_half(float v,int i,half* p) { p[i]=half(v); }
float rsqrt(float a) { return 1.f/std::sqrt(a); }
template<class F> void run(F f) {
    std::vector<std::jthread> threads;
    for(int i=0;i<64;++i) threads.emplace_back([&,i] { id=i; f(); });
}
"""
test = r"""
int main() {
    half x[1536]={}, y[1536]={}, g[768], b[768];
    for (int size:{8,32,64}) {
        width=size;
        for(int flat: {0,1}) {
            double mean=0, var=0;
            for(int i=0;i<768;++i) {
                x[768+i]=half(flat ? 2.0 : std::sin(i*.13)*7);
                g[i]=half(i/768.f); b[i]=half(.25f); mean+=x[768+i];
            }
            mean/=768;
            for(int i=768;i<1536;++i) var+=(x[i]-mean)*(x[i]-mean);
            run([&]{ norm768(x,g,b,y,1.e-12f); });
            for(int i=0;i<768;++i)
                assert(y[i]==0 && std::abs(y[768+i]-((x[768+i]-mean)/std::sqrt(var/768+1.e-12)*g[i]+b[i]))<.002);
        }
    }
    std::cout<<"LayerNorm matched the CPU reference.\n";
}
"""
with tempfile.TemporaryDirectory() as tmp:
    exe = Path(tmp) / "norm"
    for options in ([], ["-DUSE_SUBGROUPS=1"]):
        subprocess.run(["g++", "-x", "c++", "-std=c++20", "-pthread", "-O2", *options, "-", "-o", exe],
                       input=shim+source+test, text=True, check=True)
        subprocess.run([exe], check=True, timeout=60)
