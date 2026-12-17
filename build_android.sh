#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
export KOKORO_NDK_VERSION="30.0.16248370"

case "${1:-debug}" in
    debug) variant=debug; task=assembleDebug ;;
    preview) variant=preview; task=assemblePreview ;;
    *) echo "Usage: ./build_android.sh [debug|preview]" >&2; exit 2 ;;
esac

"$PROJECT_DIR/scripts/setup_deps.sh"
"$PROJECT_DIR/native/kokoro-82m/scripts/build.sh" --release
"$PROJECT_DIR/android/scripts/prepare_assets.sh"

cd "$PROJECT_DIR/android"
./gradlew ":app:$task"

echo "APK: $PROJECT_DIR/android/app/build/outputs/apk/$variant/app-$variant.apk"
