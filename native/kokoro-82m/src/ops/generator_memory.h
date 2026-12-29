// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#pragma once
#include <CL/cl.h>
#include <cstddef>

extern "C" size_t nnopt_gen_scratch_retained_bytes();
extern "C" void nnopt_gen_reclaim_scratch_after_drain();

// Cancellation must always drain, including when we keep a small warm arena.
// No second drain for oversized cancellations, no extra sync for small successes.
inline int nnopt_gen_trim_scratch_between_utterances(cl_command_queue queue, bool cancelled = false) {
    constexpr size_t kRetainedLimit = 512ULL * 1024 * 1024;
    const bool trim = nnopt_gen_scratch_retained_bytes() > kRetainedLimit;
    if (!cancelled && !trim) return 0;
    if (clFinish(queue) != CL_SUCCESS) return -1;
    if (trim) nnopt_gen_reclaim_scratch_after_drain();
    return 0;
}
