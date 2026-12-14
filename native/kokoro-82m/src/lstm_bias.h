// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#pragma once
#include <CL/cl.h>
#include <array>

struct LstmBuffer {
    cl_mem mem = nullptr;
    LstmBuffer() = default;
    explicit LstmBuffer(cl_mem handle) : mem(handle) {}
    LstmBuffer(const LstmBuffer&) = delete;
    LstmBuffer& operator=(const LstmBuffer&) = delete;
    ~LstmBuffer() { if (mem) clReleaseMemObject(mem); }
};

// Owned by one model's Weights, used only by its serial inference thread.
// The two input handles are immutable for that model's lifetime.
class LstmBiasCache {
public:
    // Returns a borrowed handle. An extra layer uses the caller's
    // temporary storage, which survives through the recurrent kernel enqueue.
    cl_mem get(cl_context context, cl_command_queue queue, cl_mem ih, cl_mem hh,
               int elements, LstmBuffer& temporary);

    size_t size() const { return used_; }

private:
    struct Entry {
        cl_mem ih = nullptr, hh = nullptr;
        int elements = 0;
        LstmBuffer combined;
    };
    std::array<Entry, 12> entries_{}; // Six bidirectional layers in Kokoro-82M.
    size_t used_ = 0;
};
