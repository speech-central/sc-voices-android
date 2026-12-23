// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#pragma once
#include <CL/cl.h>

// Only the synthesis thread touches these fields. Priority, numerical precision,
// generator selection and model residency are independent of this preference.
class EnergyHint {
public:
    using Setter = cl_int (CL_API_CALL *)(cl_context, cl_uint);
    static constexpr cl_uint high = 0x40C3, normal = 0x40C4, low = 0x40C5;

    // Unavailable or rejected settings are optional. If the previous restore
    // failed, we must establish HIGH before accepting work for another caller.
    template<class Resolve>
    bool begin(cl_context context, unsigned preference, Resolve resolve) {
        if (!restore(context)) return false;
        if (preference != 1 && preference != 2) return true;
        if (!resolved_) {
            setter_ = resolve();
            resolved_ = true;
        }
        if (setter_) {
            if (setter_(context, preference == 1 ? normal : low) == CL_SUCCESS)
                changed_ = true;
        }
        return true;
    }

    bool changed() const { return changed_; }

    bool restore(cl_context context) {
        if (!changed_) return true;
        if (setter_(context, high) != CL_SUCCESS) return false;
        changed_ = false;
        return true;
    }
private:
    Setter setter_ = nullptr;
    bool resolved_ = false;
    bool changed_ = false;
};
