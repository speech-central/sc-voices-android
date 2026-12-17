#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
n=native/kokoro-82m
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
# Run the literal kernel body on host floats and mock argument/dispatch failures.
sed -n '/R"CLC(/,/^)CLC"/p' "$n/src/native_pitch.h" | sed '1d;$d' > "$work/pitch16_body.h"
"${CXX:-c++}" -std=c++17 -O2 -I"$n/tests/stub" -I"$n/src" -I"$work" "$n/tests/native_f0_test.cpp" -o "$work/test"
"$work/test"
