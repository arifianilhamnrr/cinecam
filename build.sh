#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$PROJECT_DIR/build"
ANDROID_JAR="$HOME/.local/share/android-sdk/android-34.jar"
KEYSTORE="$HOME/.android/debug.keystore"
APK_OUT="$BUILD_DIR/CineZoom.apk"

if [ ! -f "$ANDROID_JAR" ]; then
    echo "ERROR: $ANDROID_JAR not found!"
    exit 1
fi

# Create debug keystore once if missing
if [ ! -f "$KEYSTORE" ]; then
    mkdir -p "$HOME/.android"
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass android \
        -alias androiddebugkey \
        -keypass android \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CineZoom Debug,O=Ginkgo,C=ID"
fi

"$PROJECT_DIR/scripts/fetch-deps.sh"
LIB_JARS=("$PROJECT_DIR"/libs/*.jar)
CLASSPATH_LIBS="$(IFS=:; echo "${LIB_JARS[*]}")"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res_compiled" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

echo "[1/5] Compiling resources (aapt2)..."
aapt2 compile --dir "$PROJECT_DIR/res" -o "$BUILD_DIR/res_compiled/resources.zip"

echo "[2/5] Linking resources & generating R.java..."
aapt2 link \
    -o "$BUILD_DIR/unaligned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$PROJECT_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/gen" \
    --min-sdk-version 30 \
    --target-sdk-version 34 \
    --auto-add-overlay \
    -A "$PROJECT_DIR/assets" \
    "$BUILD_DIR/res_compiled/resources.zip"

echo "[3/5] Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "$PROJECT_DIR/src" "$BUILD_DIR/gen" -name "*.java" | sort)
javac \
    -source 11 -target 11 \
    -encoding UTF-8 \
    -Xlint:deprecation \
    -Xlint:-options \
    -cp "$ANDROID_JAR:$CLASSPATH_LIBS" \
    -d "$BUILD_DIR/classes" \
    "${JAVA_FILES[@]}"

echo "[4/5] Converting bytecode to DEX (d8)..."
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -name "*.class" | sort)
d8 --min-api 30 --lib "$ANDROID_JAR" --output "$BUILD_DIR/dex" "${CLASS_FILES[@]}" "${LIB_JARS[@]}"

echo "[5/5] Packaging & signing APK..."
cp "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/unsigned.apk"
(cd "$BUILD_DIR/dex" && zip -q -j "$BUILD_DIR/unsigned.apk" classes*.dex)
mkdir -p "$BUILD_DIR/native/lib" && cp -r "$PROJECT_DIR"/libs/jni/. "$BUILD_DIR/native/lib/"
(cd "$BUILD_DIR/native" && zip -q -r "$BUILD_DIR/unsigned.apk" lib)

# Align APK on 4-byte boundaries using Python (standard zipalign equivalent)
python3 - "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk" <<'PY'
import sys, zipfile, struct

src, dst = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(src, 'r') as zin, zipfile.ZipFile(dst, 'w') as zout:
    for info in zin.infolist():
        data = zin.read(info.filename)
        compress = info.compress_type
        # Native libraries stay compressed: Android extracts them on install (smaller download)
        if info.filename.endswith('.arsc'):
            compress = zipfile.ZIP_STORED
        new_info = zipfile.ZipInfo(info.filename, info.date_time)
        new_info.compress_type = compress
        new_info.external_attr = info.external_attr
        if compress == zipfile.ZIP_STORED:
            align = 4
            # Compute header length: 30 + len(name) + len(extra)
            base_offset = zout.fp.tell() + 30 + len(info.filename.encode('utf-8'))
            pad = (align - (base_offset % align)) % align
            if pad > 0:
                new_info.extra = b'\x00' * pad
        zout.writestr(new_info, data)
PY

apksigner sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$APK_OUT" \
    "$BUILD_DIR/aligned.apk"

apksigner verify --verbose "$APK_OUT" | grep -E "Verifies|Verified using"
ls -lh "$APK_OUT"

# Keep the app under 20 MB
APK_BYTES=$(wc -c < "$APK_OUT")
if [ "$APK_BYTES" -ge 20000000 ]; then
    echo "ERROR: APK is $APK_BYTES bytes, over the 20 MB limit" >&2
    exit 1
fi

if [ "${1:-}" = "--install" ]; then
    echo "[INSTALL] Installing to connected device via termux-adb..."
    termux-adb install -r "$APK_OUT"
    echo "[INSTALL] Launching CineZoom..."
    termux-adb shell am start -n id.ginkgo.cinezoom/.MainActivity
fi
