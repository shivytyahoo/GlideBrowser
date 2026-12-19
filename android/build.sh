#!/usr/bin/env bash
# Builds GlideBrowser.apk with the Android SDK build-tools directly (no Gradle needed).
set -euo pipefail
cd "$(dirname "$0")"

ANDROID_SDK="${ANDROID_SDK:-$HOME/workspace/.cache/android-sdk}"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/.cache/jdk}"
if [ ! -x "$JAVA_HOME/bin/javac" ] && [ -x "$HOME/workspace/7zip-apk/env/jdk17/bin/javac" ]; then
  JAVA_HOME="$HOME/workspace/7zip-apk/env/jdk17"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BUILD_TOOLS="$(ls -d "$ANDROID_SDK"/build-tools/* | sort -V | tail -1)"
PLATFORM="$(ls -d "$ANDROID_SDK"/platforms/android-* | sort -V | tail -1)"
AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"
ANDROID_JAR="$PLATFORM/android.jar"

# WireGuard tunnel library (official, Apache-2.0): fetched once from
# Maven Central so no binary blobs live in the repo.
WG_VERSION="1.0.20230706"
if [ ! -f libs/wireguard-tunnel.jar ] || [ ! -f jniLibs/arm64-v8a/libwg-go.so ]; then
  echo "==> Fetching WireGuard tunnel library $WG_VERSION"
  mkdir -p libs jniLibs
  curl -fsSL -o build-wg.aar \
    "https://repo1.maven.org/maven2/com/wireguard/android/tunnel/$WG_VERSION/tunnel-$WG_VERSION.aar"
  unzip -o -q build-wg.aar classes.jar 'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d build-wg
  cp build-wg/classes.jar libs/wireguard-tunnel.jar
  cp -r build-wg/jni/arm64-v8a build-wg/jni/armeabi-v7a jniLibs/
  rm -rf build-wg build-wg.aar
fi

OUT="build"
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "==> Compiling resources"
"$AAPT2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$AAPT2" link -o "$OUT/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$OUT/gen" \
  "$OUT/res.zip"

echo "==> Compiling Java"
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -cp libs/wireguard-tunnel.jar \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> Dexing"
"$D8" --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') libs/wireguard-tunnel.jar

echo "==> Packaging"
cd "$OUT/dex"
zip -q ../unsigned.apk classes.dex
cd ../..
mkdir -p "$OUT/lib"
cp -r jniLibs/arm64-v8a jniLibs/armeabi-v7a "$OUT/lib/"
cd "$OUT"
zip -q -r unsigned.apk lib
cd ..
"$ZIPALIGN" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KEYSTORE="keystore/debug.keystore"
mkdir -p keystore
if [ ! -f "$KEYSTORE" ]; then
  echo "==> Generating signing keystore (keep this file; updates need the same key)"
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=GlideBrowser,O=Shivyt,C=IN" >/dev/null 2>&1
fi

echo "==> Signing"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out GlideBrowser.apk "$OUT/aligned.apk"
"$APKSIGNER" verify GlideBrowser.apk
ls -lh GlideBrowser.apk
sha256sum GlideBrowser.apk
