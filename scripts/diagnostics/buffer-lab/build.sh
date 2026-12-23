#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
out=${1:-"$PWD/SC-Buffer-Lab.apk"}
tools="$ANDROID_HOME/build-tools/${BUILD_TOOLS:-36.0.0}"
jar="$ANDROID_HOME/platforms/${PLATFORM:-android-37.0}/android.jar"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/classes"
"$tools/aapt2" compile --dir res -o "$work/resources.zip"
"$tools/aapt2" link -I "$jar" --manifest AndroidManifest.xml -o "$work/base.apk" "$work/resources.zip"
javac -source 8 -target 8 -bootclasspath "$jar:$tools/core-lambda-stubs.jar" -d "$work/classes" CheckActivity.java SimulationService.java Scenario.java
"$tools/d8" --min-api 30 --lib "$jar" --output "$work" "$work/classes/com/labsii/voices/energycheck/"*.class
(cd "$work" && zip -q base.apk classes.dex)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$out" "$work/aligned.apk"
"$tools/apksigner" verify "$out"
