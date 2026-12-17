#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
n=native/kokoro-82m
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
"${CXX:-c++}" -std=c++17 -O2 -I"$n/tests/stub" -I"$n/src" "$n/tests/dispatch_test.cpp" -o "$work/dispatch"
"$work/dispatch"
