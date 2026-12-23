#!/usr/bin/env bash
# Downloads LiteRT (TensorFlow Lite) into libs/: Java classes plus the ARM native libraries.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION=1.4.0
BASE=https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert
LITERT_SHA256=__LITERT_SHA__
API_SHA256=__API_SHA__

STAMP="libs/.litert-$VERSION"
[ -f "$STAMP" ] && exit 0

rm -rf libs
mkdir -p libs build-cache

fetch() {
    local name="$1" sha="$2" file="build-cache/$1-$VERSION.aar"
    [ -f "$file" ] || curl -sSfLo "$file" "$BASE/$name/$VERSION/$name-$VERSION.aar"
    echo "$sha  $file" | sha256sum -c - >/dev/null || { rm -f "$file"; echo "Checksum mismatch: $name" >&2; exit 1; }
    unzip -p "$file" classes.jar > "libs/$name.jar"
}

fetch litert "$LITERT_SHA256"
fetch litert-api "$API_SHA256"
# 32 and 64 bit ARM only: x86 libraries would add size that no phone needs
unzip -q "build-cache/litert-$VERSION.aar" 'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d libs
touch "$STAMP"
