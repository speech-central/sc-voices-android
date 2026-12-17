#!/usr/bin/env python3
"""Check the exact dilated kernels with packed's host vector shim and scalar reference."""
import os, subprocess, tempfile
from pathlib import Path
here=Path(__file__).resolve().parent
base=(here/'test_packed.py').read_text()
env={'__file__':str(here/'test_packed.py')}
exec(base[:base.index('with tempfile.TemporaryDirectory()')],env)
kernel=(env['root']/'native/kokoro-82m/src/ops/dilated_kernel.h').read_text().split('R"CLC(')[1].split(')CLC"')[0]
kernel=kernel.replace('(int2)(ic*G+g,oc+i)','int2(ic*G+g,oc+i)')
for pattern,lanes in [('v.yzw,n.x','v.y,v.z,v.w,n.x'),('v.zw,n.xy','v.z,v.w,n.x,n.y'),('v.w,n.xyz','v.w,n.x,n.y,n.z')]:
    kernel=kernel.replace('(half4)('+pattern+')','half4('+lanes+')')
functions=[]
checks=[]
# Production uses the same 4x4 kernel with optional channel bias on real activations.
for g in [2,3]:
    name='bias'+str(g)
    params=dict(R=4,B=1,G=g,DIRECT=0,TRIM=1,USE_BIAS=1)
    functions.append(''.join(f'#define {k} {v}\n' for k,v in params.items())+kernel.replace('tile14',name)+''.join(f'#undef {k}\n' for k in params))
    checks.append(f"""
        if(groups=={g} && d!=1) for(int use:{{0,1}}) for(int ly:{{32,64}}) {{
            std::vector<half> y(c*L+32,-99999);
            for(ids[1]=0;ids[1]<(d*tiles+ly-1)/ly*ly;++ids[1])
                for(ids[0]=0;ids[0]<c/4;++ids[0])
                    {name}(x.data(),packed.data(),w.data(),y.data(),bias.data(),use,c,L,d,tiles);
            for(int i=0;i<c*L;++i) assert(y[i]==ref[i]+use*bias[i/L]);
            for(int i=c*L;i<c*L+32;++i) assert(y[i]==-99999);
            ++cases;
        }}
    """)
main=env['main']
main=main[:main.index('            for (auto kernel:')]+''.join(checks)+main[main.index('        }\n    }\n    std::printf'):]
main=main.replace('{8,16,128,256}','{16,128,256}').replace('{3,7,11}','{7,11}').replace('3380,20281','1025,4097').replace('L>129 && c!=8','L>129 && c!=16').replace('packed convolution','dilated tile')
with tempfile.TemporaryDirectory() as work:
    cpp=Path(work)/'test.cpp'
    cpp.write_text(env['shim']+env['src']+''.join(functions)+main)
    exe=Path(work)/'test'
    subprocess.run([os.environ.get('CXX','c++'),'-std=c++17','-O2',str(cpp),'-o',str(exe)],check=True)
    subprocess.run([str(exe)],check=True)
