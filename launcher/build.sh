#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
TC_DEFAULT="/home/beright1976/Downloads/LOKMAT_5_MAX_C17S_RESEARCH_DRIVE/C17S_LOKMAT5MAX_FACTORY_STATE/LOKMAT_C17S_MT6765_aosp10/.ksun_toolchain"
TC="${TC_DIR:-$TC_DEFAULT}"

SDK="$TC/android-sdk"
BT="$SDK/build-tools/35.0.0"
PLATFORM_JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="$TC/jdk21"
export PATH="$JAVA_HOME/bin:$PATH"

BUILD="$SCRIPT_DIR/build"
OUT_APK="$ROOT_DIR/prebuilt/apk/DailyDrivrR-Launcher.apk"
KEYSTORE="$BUILD/daily_drivrr_dev.jks"

rm -rf "$BUILD/obj" "$BUILD/res_flat" "$BUILD/dex" "$BUILD/gen"
mkdir -p "$BUILD"/{obj,res_flat,dex,gen} "$ROOT_DIR/prebuilt/apk"

echo "[1/5] Compiling resources with aapt2..."
"$BT/aapt2" compile --dir "$SCRIPT_DIR/res" -o "$BUILD/res_flat/res.zip"
"$BT/aapt2" link \
    -o "$BUILD/unsigned.apk" \
    -I "$PLATFORM_JAR" \
    --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
    --java "$BUILD/gen" \
    --min-sdk-version 29 \
    --target-sdk-version 35 \
    "$BUILD/res_flat/res.zip"

echo "[2/5] Compiling Java sources (API 29..35)..."
mapfile -t JAVA_SRCS < <(find "$SCRIPT_DIR/src" "$BUILD/gen" -name "*.java" | sort)
"$JAVA_HOME/bin/javac" \
    --release 11 \
    -classpath "$PLATFORM_JAR" \
    -d "$BUILD/obj" \
    "${JAVA_SRCS[@]}"

echo "[3/5] Dexing with d8..."
mapfile -t CLASS_FILES < <(find "$BUILD/obj" -name "*.class" | sort)
"$BT/d8" \
    --min-api 29 \
    --lib "$PLATFORM_JAR" \
    --output "$BUILD/dex" \
    "${CLASS_FILES[@]}"

echo "[4/5] Packaging & aligning APK..."
(cd "$BUILD/dex" && zip -q -u "$BUILD/unsigned.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[5/5] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
    "$JAVA_HOME/bin/keytool" -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass dailydrivrr \
        -keypass dailydrivrr \
        -alias dailydrivrr \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Project Daily DrivrR, OU=LOKMAT C17S, O=OpenSource, C=US" >/dev/null 2>&1
fi

"$BT/apksigner" sign \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --ks "$KEYSTORE" \
    --ks-pass pass:dailydrivrr \
    --key-pass pass:dailydrivrr \
    --ks-key-alias dailydrivrr \
    --out "$OUT_APK" \
    "$BUILD/aligned.apk"

"$BT/apksigner" verify --verbose "$OUT_APK" | head -n 6
ls -lh "$OUT_APK"
