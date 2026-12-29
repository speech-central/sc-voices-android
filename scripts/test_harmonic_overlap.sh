#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/../native/kokoro-82m"
headers="${OPENCL_INCLUDE_DIR:-$PWD/tests/stub}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
sed -n '/^float nnopt_f16_to_f32(/,/^}/p; /^uint16_t nnopt_f32_to_f16(/,/^}/p' src/utils.cpp > "$tmp/half_codec.h"
"${CXX:-c++}" -std=c++17 -pthread -O2 -DCL_TARGET_OPENCL_VERSION=120 -DNNOPT_USE_FP16=1 \
    -Isrc -I"$tmp" -I"$headers" tests/harmonic_overlap_test.cpp -o "$tmp/harmonics"
"$tmp/harmonics"
echo "Serial and helper spectra match exactly at both test lengths. Cancellation and partial reads passed."
