// SPDX-License-Identifier: GPL-3.0-or-later
// Actual production dispatchers linked to a small in-order OpenCL test double.
#include "matrix_dispatch.h"
#include "ops/parallel_norm.h"
#include "ops/texture_conv.h"
#include "ops/precise_conv.h"
#include "ops/inverse_table.h"
#include "ops/dot8_window.h"
#include <cassert>
#include <cstring>
#include <iostream>
#include <random>

struct _cl_kernel { std::string name; };
struct _cl_program { std::string options; };
struct _cl_mem {};
static bool rejectNextNorm=false;
static int builds=0,interleaves=0;
static bool rejectBuild=false,rejectArgs=false,rejectLaunch=false;
static size_t lastX=0,lastY=0;
cl_int clReleaseKernel(cl_kernel k) { delete k; return 0; }
cl_int clReleaseProgram(cl_program p) { delete p; return 0; }
cl_int clReleaseMemObject(cl_mem m) { delete m; return 0; }
cl_int clGetCommandQueueInfo(cl_command_queue,int,size_t size,void* out,size_t*) {
    std::memset(out,1,size);
    return 0;
}
cl_mem clCreateBuffer(cl_context,int,size_t bytes,void*,cl_int* rc) {
    assert(bytes>0 && bytes<=24u*1024*1024);
    *rc=0;
    return new _cl_mem;
}
cl_program nnopt_build_program_cached(cl_context,cl_device_id,const char* source,
                                      const char* opts,const char*,cl_int* rc) {
    ++builds;
    if (rejectBuild) { *rc=-11; return nullptr; }
    assert(std::strstr(source,"__kernel"));
    if (std::strstr(opts,"TILE_DOT")) {
        assert(std::strstr(opts,"-cl-std=CL3.0"));
        assert(std::strstr(source,"dot_4x8packed_su_int"));
        assert(!std::strstr(source,"cl_qcom_dot_product8"));
    }
    *rc=0;
    return new _cl_program{opts};
}
cl_kernel clCreateKernel(cl_program,const char* name,cl_int* rc) {
    *rc=0;
    return new _cl_kernel{name};
}
cl_int clSetKernelArg(cl_kernel,cl_uint,size_t,const void*) { return rejectArgs ? -1 : 0; }
cl_int clEnqueueNDRangeKernel(cl_command_queue,cl_kernel k,cl_uint dim,const size_t*,
        const size_t* g,const size_t* l,cl_uint,const cl_event*,cl_event* event) {
    if (k->name=="norm768") {
        if (rejectNextNorm) { rejectNextNorm=false; return -1; }
        assert(!event && dim==1 && g[0]==64*13 && l && l[0]==64);
        return rejectLaunch ? -1 : 0;
    }
    assert(!event && dim==2 && g[0]>0 && g[1]>0);
    if (l) {
        lastX=l[0]; lastY=l[1];
        assert(!(g[0]%l[0]) && !(g[1]%l[1]));
    }
    if (k->name=="interleave") ++interleaves;
    return rejectLaunch ? -1 : 0;
}
int main() {
    using namespace synthesis;
    const auto standard=select("QUALCOMM Adreno(TM) 619","cl_khr_fp16",false,true);
    const auto precise=select("Samsung Xclipse 540","cl_khr_fp16",true,true);
    const std::string extensions="cl_qcom_dot_product8 cl_khr_integer_dot_product cl_khr_fp16";
    const auto advanced=select("Adreno(TM) 840",extensions,false,true);
    assert(standard.texture() && advanced.dot() && advanced.khr && precise.precise());
    assert(!select("Adreno 840",extensions,false,false).optimized());
    assert(!select("Xclipse 540",extensions,true,false).optimized());
    assert(!select("Adreno 619",extensions,true,true).optimized());
    assert(!select("Mali",extensions,false,true).optimized());
    assert(!select("Xclipse 540",extensions,false,true).optimized());
    assert(select("Adreno 840","cl_khr_integer_dot_product",false,true).dot());
    assert(select("Adreno 619","cl_qcom_dot_product8_more",false,true).texture());
    auto vendor=select("Adreno 700","cl_qcom_dot_product8",false,true);
    assert(vendor.dot() && !vendor.khr && matrixId(vendor,0,false)==10);
    assert(packedKhr(kDot8Window).find("dot_4x8packed_su_int")!=std::string::npos);
    assert(packedKhr("no extension").empty());
    std::string a,b,c;
    for (int i=0;i<15;i++) {
        a+="0123456789abcdef"[matrixId(advanced,i,true)];
        b+="0123456789abcdef"[matrixId(precise,i,false)];
        assert(matrixId(standard,i,false)==10);
        assert(matrixId(standard,i,true)==0);
    }
    for (int i=0;i<18;i++) c+="0123456789abcdef"[preciseId(i)];
    assert(a=="483889888888a88" && b=="eeeeeeeeefeeeee" && c=="0aaccccca010cccccc");
    assert(shape(127,7,1)<0 && shape(128,9,1)<0 && shape(128,11,2)<0);
    assert(!matrixId(advanced,15,true) && !preciseId(-1));
    _cl_mem x,w,y,bias;
    plan=advanced;
    auto gemm=[&](int m=73, int n=768, int k=768) {
        return tile(nullptr,plan.dot()?Dot:Texture,m,n,k,&x,&w,&y,&x,&w,&bias);
    };
    assert(!gemm());
    graph.bert=true;
    assert(!gemm(7) && !gemm(513) && !gemm(73,512,768));
    assert(gemm() && lastX==16 && lastY==4 && interleaves==1);
    assert(gemm() && interleaves==1);
    rejectArgs=true; assert(!gemm()); rejectArgs=false;
    rejectLaunch=true; assert(!gemm()); rejectLaunch=false;
    plan=standard;
    assert(gemm() && lastX==8 && lastY==8);
    plan=precise;
    graph={}; graph.decoder=true;
    assert(decoderLayer(12,169,1024,1544,169)<0);
    assert(decoderLayer(0,169,1024,1544,170)<0);
    int widths[]={1544,3072,516,3272,3072,1092,3272,3072,1092,3272,3072,1092};
    for (int i=0;i<12;i++) {
        graph.layer=decoderLayer(i,169,1024,widths[i],169);
        assert(graph.layer==i+3 && gemm(169,1024,widths[i]));
        assert(lastX==(i==6?8:16) && lastY==(i==6?8:4));
    }
    texture_conv::session.build(nullptr,nullptr,"-cl-fast-relaxed-math");
    int tuned=0,packed=0,strict=0,dilated=0,packs=0;
    for (int channels:{256,128}) for(int k:{3,7,11}) for(int d:{1,3,5}) {
        const int i=shape(channels,k,d);
        // The noise residuals repeat K7 at C256 and K11 at C128.
        const int calls=(d==1 ? 4 : 1) * (k==(channels==256 ? 7 : 11) ? 2 : 1);
        if (textureTile(i)) tuned+=calls;
        bool expect=texturePack(i) || textureTile(i);
        assert(texture_conv::residual(nullptr,&x,&w,&y,&bias,1,channels,1025,k,d)==expect);
        if (expect) packed+=calls;
        int id=preciseId(i);
        if (!id) continue;
        precise_conv::Conv op{nullptr,nullptr,nullptr,&x,&w,&y,&bias,1,channels,1025,k,d};
        assert(!op.launch(id));
        strict+=calls;
        if (d>1) dilated+=calls;
        if (precise_conv::layout(id).pack) packs+=calls;
    }
    assert(tuned==9 && packed==24 && strict==39 && dilated==15 && packs==3);
    rejectBuild=true;
    Session unavailable;
    const int before=builds;
    assert(!unavailable.build(nullptr,Dot,4) && !unavailable.build(nullptr,Dot,4));
    assert(builds==before+1);
    rejectBuild=false;
    rejectLaunch=true;
    assert(!texture_conv::residual(nullptr,&x,&w,&y,&bias,1,256,1025,7,3));
    rejectLaunch=false;
    assert(standard.overlapHarmonics() && precise.overlapHarmonics() && advanced.overlapHarmonics());
    for (const std::string gpu : {"Samsung Xclipse 550", "Samsung Xclipse 960"}) {
        assert(!select(gpu,extensions,false,false).optimized());
        assert(select(gpu,extensions,true,true).precise());
        plan=select(gpu,extensions,false,true);
        assert(plan.standardXclipse() && !plan.precise() && !plan.texture() && !plan.dot());
        assert(plan.overlapHarmonics()==(gpu=="Samsung Xclipse 550"));
        for(int i=0;i<15;++i) {
            assert(matrixId(plan,i,false)==matrixId(precise,i,false));
            assert(matrixId(plan,i,true)==0);
        }
        graph={};
        graph.trace=true;
        graph.bert=true;
        assert(gemm() && graph.bertTiles==1);
        graph.bert=false;
        graph.decoder=true;
        graph.layer=9;
        assert(gemm(169,1024,3272) && graph.decoderTiles==1);
        rejectLaunch=true;
        assert(!gemm(169,1024,3272) && graph.decoderTiles==1);
        rejectLaunch=false;
    }
    for (const char* gpu : {"Samsung Xclipse 540","Samsung Xclipse 5500","Mali-G78"})
        assert(!select(gpu,extensions,false,true).optimized());
    std::mt19937 gen(50);
    for(int frames:{1,19,455,1201}) {
        std::vector<float> spectrum(22*frames);
        for (auto& v:spectrum) v=std::uniform_real_distribution<float>(-4,2)(gen);
        std::vector<double> reference((frames-1)*5+20),result(reference.size());
        kokoro_dsp::inverse(spectrum,reference);
        precise_conv::inverse(spectrum,result);
        for (size_t i=0;i<result.size();i++) assert(std::abs(reference[i]-result[i])<1e-10);
    }
    const std::string sg="cl_khr_fp16 cl_khr_subgroups";
    assert(selectNorm(false,sg)==NormMode::Serial);
    assert(selectNorm(true,"")==NormMode::Local);
    assert(selectNorm(true,sg+"_extra")==NormMode::Local);
    assert(selectNorm(true,sg)==NormMode::Subgroup);
    graph={};
    graph.trace=true;
    auto norm=[](int width=768) {
        return parallelNorm(nullptr,nullptr,nullptr,13,width,nullptr,nullptr,nullptr,nullptr,1e-12f);
    };
    const int normBuilds=builds;
    graph.bert=true;
    assert(!norm());
    graph.norm=NormMode::Subgroup;
    assert(!norm(128));
    graph.bert=false;
    assert(!norm() && builds==normBuilds);
    graph.bert=true;
    rejectBuild=true;
    NormKernel rejected;
    assert(!rejected.run(nullptr,nullptr,nullptr,false,13,nullptr,nullptr,nullptr,nullptr,1e-12f));
    rejectBuild=false;
    assert(!rejected.run(nullptr,nullptr,nullptr,false,13,nullptr,nullptr,nullptr,nullptr,1e-12f));
    assert(builds==normBuilds+1);
    assert(norm() && graph.normSubgroup==1);
    graph.norm=NormMode::Local;
    assert(norm() && graph.normLocal==1);
    graph.norm=NormMode::Subgroup;
    rejectNextNorm=true;
    assert(norm() && graph.normLocal==2 && graph.normSubgroup==1);
    assert(norm() && graph.normLocal==3 && graph.normSubgroup==1);
    rejectArgs=true;
    assert(!norm());
    rejectArgs=false;
    assert(!norm() && builds==normBuilds+3);
    std::cout<<"LayerNorm routing, rejection and cache passed\n";
    std::cout<<"Reading plans, matrix and convolution dispatch, cache, rejection and inverse passed\n";
}
