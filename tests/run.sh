#!/usr/bin/env bash
# Desktop tests for the model and segmentation code. Needs a JDK; downloads Android
# classes (Robolectric's android-all, ~130 MB) once into build-cache/.
set -euo pipefail
cd "$(dirname "$0")/.."

JAR="${ANDROID_ALL_JAR:-build-cache/android-all.jar}"
if [ ! -f "$JAR" ]; then
    mkdir -p "$(dirname "$JAR")"
    curl -sSfLo "$JAR" \
        https://repo1.maven.org/maven2/org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar
fi

scripts/fetch-deps.sh
JAR="$JAR:libs/zxing.jar"

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
SRC=src/id/ginkgo/cinezoom
SEG=$SRC/segmentation
javac -encoding UTF-8 -nowarn -cp "$JAR" -d "$OUT" \
    $SRC/model/*.java $SRC/lut/LutManager.java \
    $SEG/MaskOps.java $SEG/ColorSegmenter.java $SEG/Region.java $SEG/FaceBox.java $SEG/BlazeFace.java \
    $SEG/ProbabilityModel.java $SEG/FaceModel.java $SEG/ObjectModel.java $SEG/SceneSegmenter.java \
    $SRC/media/pano/PanoramaStitcher.java $SRC/scan/*.java $SRC/media/burst/*.java $SRC/gl/VideoStabilizer.java $SRC/gl/GyroCalibrator.java \
    tests/LogicTests.java
java -cp "$OUT:$JAR" LogicTests
