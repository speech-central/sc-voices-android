#!/usr/bin/env bash
set -euo pipefail
project_dir="$(cd "$(dirname "$0")/.." && pwd)"
: "${JNI_INCLUDE_DIR:?Set JNI_INCLUDE_DIR to the NDK sysroot/usr/include directory}"
test_dir="$(mktemp -d)"
trap 'rm -rf "$test_dir"' EXIT
"${CXX:-c++}" -std=c++17 -idirafter "$JNI_INCLUDE_DIR" \
    "$project_dir/native/kokoro-82m/android/service_bridge.cpp" \
    "$project_dir/native/kokoro-82m/tests/service_bridge_test.cpp" -o "$test_dir/bridge_test"
"$test_dir/bridge_test"
