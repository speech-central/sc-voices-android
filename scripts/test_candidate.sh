#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
export OPENCL_INCLUDE_DIR="${OPENCL_INCLUDE_DIR:-$PWD/native/kokoro-82m/tests/stub}"
temp_dir=$(mktemp -d)
trap 'rm -rf -- "$temp_dir"' EXIT
bash scripts/test_native_control.sh
n=native/kokoro-82m
"${CXX:-c++}" -std=c++17 -O2 -I"$n/tests/stub" -I"$n/src" "$n/tests/generator_memory_test.cpp" -o "$temp_dir/memory"
"$temp_dir/memory"
bash scripts/test_native_diagnostics.sh
bash scripts/test_dispatch.sh
bash scripts/test_harmonic_overlap.sh
bash scripts/test_native_f0.sh
bash scripts/test_speech_rate.sh
"${CXX:-c++}" -std=c++17 -O2 native/kokoro-82m/tests/generator_dsp_test.cpp -o "$temp_dir/dsp"
"$temp_dir/dsp"
if [[ -n "${JNI_INCLUDE_DIR:-}" ]]; then
    bash scripts/test_service_bridge.sh
else
    echo 'JNI bridge check skipped. Set JNI_INCLUDE_DIR to the NDK sysroot include directory to enable it.'
fi
python3 scripts/test_rolling.py
python3 scripts/test_matrices.py
python3 scripts/test_packed.py
python3 scripts/test_dilated.py
python3 native/kokoro-82m/tests/precise_kernel_test.py
bash scripts/test_native_pitch.sh
python3 scripts/check_candidate.py
