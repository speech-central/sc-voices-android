// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "generator_dsp.h"
namespace precise_conv {
// Same FP64 reconstruction and overlap-add. Use the addition identity to
// move the 20 distinct angle evaluations per bin out of the sample loop.
inline void inverse(const std::vector<float>& in,std::vector<double>& audio){
    using namespace kokoro_dsp;
    static const SpectrumTable basis;
    double hann[n_fft];
    for(int t=0;t<n_fft;t++)hann[t]=0.5*(1.0-basis.re[1][t]);
    std::vector<double> norm(audio.size(),0.);
    int frames=int(in.size()/(2*n_freq));
    for(int f=0;f<frames;f++){
        double re[n_freq],im[n_freq];
        for(int k=0;k<n_freq;k++){
            double mag=std::exp(double(in[k*frames+f]));
            double phase=std::sin(double(in[(n_freq+k)*frames+f]));
            if(k>0 && k<n_freq-1)mag*=2.;
            re[k]=mag*std::cos(phase);im[k]=mag*std::sin(phase);
        }
        for(int t=0;t<n_fft;t++){
            double v=re[0];
            for(int k=1;k<n_freq-1;k++) v+=re[k]*basis.re[k][t]+im[k]*basis.im[k][t];
            v+=(t&1)?-re[n_freq-1]:re[n_freq-1];
            int index=f*hop+t;
            audio[index]+=hann[t]*(v/n_fft);
            norm[index]+=hann[t]*hann[t];
        }
    }
    for(size_t i=0;i<norm.size();i++)if(norm[i]>1e-10)audio[i]/=norm[i];
}
}
