#!/usr/bin/env bash
# Downloads the libraries into libs/: LiteRT (TensorFlow Lite; Java classes plus the ARM native
# libraries) and ZXing, which reads QR codes and barcodes.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION=1.4.0
BASE=https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert
LITERT_SHA256=54b567572cb2d1295571c785198f87597809cbf22d6cb8acfeac23869041887d
API_SHA256=6308d3789d7905d36f7aa98111295dde3e57f094f16b76794d5c41f1e1919865

ZXING_VERSION=3.5.3
ZXING_PATH=com/google/zxing/core/$ZXING_VERSION/core-$ZXING_VERSION.jar
MIRRORS="https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2"
ZXING_SHA256=8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82

STAMP="libs/.litert-$VERSION-zxing-$ZXING_VERSION"
[ -f "$STAMP" ] && exit 0

rm -rf libs
mkdir -p libs build-cache

# Servers turn build machines away now and then (HTTP 429), so ask again
download() {
    curl -sSfL --retry 5 --retry-max-time 90 -o "$1" "$2"
}

fetch() {
    local name="$1" sha="$2" file="build-cache/$1-$VERSION.aar"
    [ -f "$file" ] || download "$file" "$BASE/$name/$VERSION/$name-$VERSION.aar"
    echo "$sha  $file" | sha256sum -c - >/dev/null || { rm -f "$file"; echo "Checksum mismatch: $name" >&2; exit 1; }
    unzip -p "$file" classes.jar > "libs/$name.jar"
}

fetch litert "$LITERT_SHA256"
fetch litert-api "$API_SHA256"
ZXING="build-cache/zxing-core-$ZXING_VERSION.jar"
for mirror in $MIRRORS; do
    [ -f "$ZXING" ] || download "$ZXING" "$mirror/$ZXING_PATH" || rm -f "$ZXING"
done
echo "$ZXING_SHA256  $ZXING" | sha256sum -c - >/dev/null || { rm -f "$ZXING"; echo "Checksum mismatch: zxing" >&2; exit 1; }
cp "$ZXING" libs/zxing.jar
# 32 and 64 bit ARM only: x86 libraries would add size that no phone needs
unzip -q "build-cache/litert-$VERSION.aar" 'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d libs
touch "$STAMP"
