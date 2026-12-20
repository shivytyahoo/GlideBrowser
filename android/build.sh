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

mkdir -p libs jniLibs/arm64-v8a jniLibs/armeabi-v7a

# WireGuard tunnel library (official, Apache-2.0): fetched once from
# Maven Central so no binary blobs live in the repo.
WG_VERSION="1.0.20230706"
if [ ! -f libs/wireguard-tunnel.jar ] || [ ! -f jniLibs/arm64-v8a/libwg-go.so ]; then
  echo "==> Fetching WireGuard tunnel library $WG_VERSION"
  curl -fsSL -o build-wg.aar \
    "https://repo1.maven.org/maven2/com/wireguard/android/tunnel/$WG_VERSION/tunnel-$WG_VERSION.aar"
  unzip -o -q build-wg.aar classes.jar 'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d build-wg
  cp build-wg/classes.jar libs/wireguard-tunnel.jar
  cp -r build-wg/jni/arm64-v8a build-wg/jni/armeabi-v7a jniLibs/
  rm -rf build-wg build-wg.aar
fi

# OpenVPN core (ics-openvpn based, GPL-2.0): the same jitpack AAR IP
# Chakra's openvpn_flutter plugin uses. Only arm64-v8a + armeabi-v7a
# native libraries are kept; its resources are merged with aapt2 and
# its R class generated via --extra-packages (no Gradle).
OVPN_VERSION="b3941ef040"
if [ ! -f libs/openvpn.jar ] || [ ! -f jniLibs/arm64-v8a/libopenvpn.so ] \
    || [ ! -d libs/openvpn-res ]; then
  echo "==> Fetching OpenVPN core $OVPN_VERSION"
  curl -fsSL -o build-ovpn.aar \
    "https://jitpack.io/com/github/nizwar/openvpn_library/$OVPN_VERSION/openvpn_library-$OVPN_VERSION.aar"
  rm -rf build-ovpn libs/openvpn-res
  unzip -o -q build-ovpn.aar classes.jar 'res/*' \
    'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d build-ovpn
  cp build-ovpn/classes.jar libs/openvpn.jar
  cp -r build-ovpn/res libs/openvpn-res
  cp build-ovpn/jni/arm64-v8a/*.so jniLibs/arm64-v8a/
  cp build-ovpn/jni/armeabi-v7a/*.so jniLibs/armeabi-v7a/
  rm -rf build-ovpn build-ovpn.aar
fi

# Xray stealth core (AndroidLibXrayLite, MPL-2.0): libv2ray.aar from
# the flutter_v2ray_client 3.5.0 package on pub.dev, the same core IP
# Chakra uses. The geoip/geosite assets are not bundled (our configs
# never reference geo rules) and tun2socks is not needed (the core's
# built-in TUN inbound consumes the VpnService FD directly).
XRAY_PACKAGE_VERSION="3.5.0"
XRAY_PACKAGE_SHA256="d3f4282294379956705b3a1391f10bde83e8a9c6e6e3a642c236f9db18926085"
if [ ! -f libs/libv2ray.jar ] || [ ! -f jniLibs/arm64-v8a/libv2jni.so ]; then
  echo "==> Fetching Xray core (flutter_v2ray_client $XRAY_PACKAGE_VERSION)"
  curl -fsSL -o build-xray.tar.gz \
    "https://pub.dev/api/archives/flutter_v2ray_client-$XRAY_PACKAGE_VERSION.tar.gz"
  echo "$XRAY_PACKAGE_SHA256  build-xray.tar.gz" | sha256sum -c -
  rm -rf build-xray
  mkdir -p build-xray
  tar xzf build-xray.tar.gz -C build-xray android/libs/libv2ray.aar
  unzip -o -q build-xray/android/libs/libv2ray.aar classes.jar \
    'jni/arm64-v8a/libv2jni.so' 'jni/armeabi-v7a/libv2jni.so' -d build-xray/aar
  cp build-xray/aar/classes.jar libs/libv2ray.jar
  cp build-xray/aar/jni/arm64-v8a/libv2jni.so jniLibs/arm64-v8a/
  cp build-xray/aar/jni/armeabi-v7a/libv2jni.so jniLibs/armeabi-v7a/
  rm -rf build-xray build-xray.tar.gz
fi

OUT="build"
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "==> Compiling resources"
"$AAPT2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$AAPT2" compile --dir libs/openvpn-res -o "$OUT/ovpn-res.zip"
"$AAPT2" link -o "$OUT/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$OUT/gen" \
  --extra-packages de.blinkt.openvpn \
  "$OUT/res.zip" "$OUT/ovpn-res.zip"

echo "==> Compiling Java"
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -cp libs/wireguard-tunnel.jar:libs/openvpn.jar:libs/libv2ray.jar \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> Dexing"
"$D8" --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') \
  libs/wireguard-tunnel.jar libs/openvpn.jar libs/libv2ray.jar

echo "==> Packaging"
cd "$OUT/dex"
zip -q ../unsigned.apk classes*.dex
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
echo "Native libraries per ABI:"
du -sh jniLibs/arm64-v8a jniLibs/armeabi-v7a
