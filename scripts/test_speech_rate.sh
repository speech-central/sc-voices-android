#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
n=native/kokoro-82m
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
sed -n '/R"CLC(/,/^)CLC"/p' "$n/src/speech_rate_gpu.h" | sed '1d;$d' > "$work/rate_body.h"
sed -n '/^float nnopt_f16_to_f32(/,/^}/p; /^uint16_t nnopt_f32_to_f16(/,/^}/p' "$n/src/utils.cpp" > "$work/half_codec.h"
"${CXX:-c++}" -std=c++17 -O2 -ffp-contract=off -DNNOPT_USE_FP16=1 \
    -I"$n/tests/stub" -I"$n/src" -I"$work" "$n/tests/speech_rate_test.cpp" -o "$work/test"
"$work/test"
