// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <cstddef>
#include <string>

namespace synthesis {
// Select within the existing setup profile. Never change the requested host,
// generator precision or CPU priority based on the phone's marketing name.
enum class Route { Reference, Texture, Dot8, Precise, Xclipse550, Xclipse960 };
struct Plan {
    Route route = Route::Reference;
    bool khr = false;
    bool optimized() const { return route != Route::Reference; }
    bool standardXclipse() const { return route == Route::Xclipse550 || route == Route::Xclipse960; }
    bool overlapHarmonics() const {
        // The 960 was validated with serial harmonics and optimized matrices.
        return optimized() && route != Route::Xclipse960;
    }
    bool dot() const { return route == Route::Dot8; }
    bool precise() const { return route == Route::Precise; }
    bool texture() const { return route == Route::Texture; }
};
inline Plan select(const std::string& gpu, const std::string& extensions,
                   bool precise, bool enabled) {
    if (!enabled) return {};
    if (precise) {
        if (gpu.find("Xclipse") != std::string::npos) return {Route::Precise};
        return {};
    }
    // Only enable the two measured standard profiles. Setup and worker
    // retries return above, and compatibility keeps its precise generator.
    if (gpu == "Samsung Xclipse 550") return {Route::Xclipse550};
    if (gpu == "Samsung Xclipse 960") return {Route::Xclipse960};
    if (gpu.find("Adreno") == std::string::npos) return {};
    const auto tokens = std::string(" ") + extensions.c_str() + " ";
    const bool khr = tokens.find(" cl_khr_integer_dot_product ") != std::string::npos;
    if (khr || tokens.find(" cl_qcom_dot_product8 ") != std::string::npos)
        return {Route::Dot8, khr};
    return {Route::Texture};
}
inline thread_local Plan plan;
// Independent of vendor-specific matrix routing and generator precision.
enum class NormMode { Serial, Local, Subgroup };
inline NormMode selectNorm(bool reading, const std::string& extensions) {
    if (!reading) return NormMode::Serial;
    const auto tokens=std::string(" ")+extensions.c_str()+" ";
    return tokens.find(" cl_khr_subgroups ")!=std::string::npos
        ? NormMode::Subgroup : NormMode::Local;
}
struct Graph {
    NormMode norm=NormMode::Serial;
    int normLocal=0, normSubgroup=0;
    bool bert = false, decoder = false, shifted = false;
    bool trace = false;
    int bertTiles=0, decoderTiles=0, dotMatrices=0, dotConvs=0;
    int rolling=0, packs=0, tuned=0, workspaces=0;
    int decoderIndex = 0, frames = 0;
    float pitch = 1.f;
    // One index per scoped decoder linear, including reference fallbacks.
    int layer = -1;
};
inline thread_local Graph graph;
inline int decoderLayer(int index, int m, int n, int k, int frames) {
    constexpr int widths[] = {1544,3072,516,3272,3072,1092,3272,3072,1092,3272,3072,1092};
    if (index<0 || index>=12 || m!=frames || n!=1024 || widths[index]!=k) return -1;
    return 3+index;
}
inline int matrixLayer(int m,int n,int k) {
    if (m<8 || m>512) return -1;
    if (graph.decoder) return graph.layer;
    if (!graph.bert) return -1;
    if (n==768 && k==768) return 0;
    if (n==2048 && k==768) return 1;
    if (n==768 && k==2048) return 2;
    return -1;
}
inline int shape(int channels,int width,int dilation) {
    if ((channels!=256 && channels!=128) || (width!=3 && width!=7 && width!=11) ||
        (dilation!=1 && dilation!=3 && dilation!=5)) return -1;
    return (channels==256 ? 0 : 9) + (width-3)/4*3 + (dilation-1)/2;
}
// Per layer: plBERT square, expansion, projection, then the 12 decoder linears.
// FP16 is also the fallback for a driver that cannot build packed integer GEMM.
inline int matrixId(Plan p, int layer, bool integer) {
    if (!p.optimized() || layer<0 || layer>=15) return 0;
    constexpr int dot[] = {4,8,3, 8,8,9, 8,8,8, 8,8,8, 10,8,8};
    if (integer) return p.dot() && p.khr ? dot[layer] : 0;
    if (p.precise() || p.standardXclipse()) return layer==9 ? 15 : 14;
    return 10;
}
// In each channel group the order is K3/7/11, then D1/3/5.
inline int preciseId(int i) {
    constexpr int ids[] = {0,10,10, 12,12,12, 12,12,10, 0,1,0, 12,12,12, 12,12,12};
    return i>=0 && i<18 ? ids[i] : 0;
}
inline int textureTile(int i) {
    // 0 = default, 1 = 4x32, 2 = 2x64
    constexpr int ids[] = {0,0,0, 0,1,1, 0,0,2, 0,0,0, 0,2,1, 0,0,2};
    return i>=0 && i<18 ? ids[i] : 0;
}
inline int texturePack(int i) {
    // 0 = direct/window, 1/2 = vector full/trimmed, 3/4 = scalar full/trimmed.
    constexpr int ids[] = {2,2,2, 0,0,2, 0,1,1, 2,2,2, 0,4,0, 0,3,3};
    return i>=0 && i<18 ? ids[i] : 0;
}
struct Layout {
    int rows;
    size_t x, y;
    size_t height(int m) const {
        const size_t tiles = (m + rows - 1) / rows;
        return y ? (tiles + y - 1) / y * y : tiles;
    }
};
// Only validated output widths are dispatched. Their 192, 256 or 512 column
// tiles are divisible by all explicit workgroup sizes below.
inline constexpr int layouts = 5;
inline constexpr Layout layout(int id) {
    constexpr size_t xs[] = {0,32,64,16,8}, ys[] = {0,1,1,4,8};
    int slot = (id-1) % layouts;
    return {2 << ((id-1)/layouts), xs[slot], ys[slot]};
}
// Signed packed weights and unsigned activations retain their zero point.
inline std::string packedKhr(std::string src) {
    const std::string pragma="#pragma OPENCL EXTENSION cl_qcom_dot_product8 : enable";
    const auto offset=src.find(pragma);
    if (offset==std::string::npos) return {};
    src.replace(offset,pragma.size(),
        "#pragma OPENCL EXTENSION cl_khr_integer_dot_product : enable\n"
        "#define qcom_dot8_acc(w,x,sum) ((sum)+dot_4x8packed_su_int((w),(x)))\n");
    return src;
}
}
