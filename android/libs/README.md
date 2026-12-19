# WireGuard tunnel library

`wireguard-tunnel.jar` and the `jniLibs/**/*.so` files come from the
official WireGuard Android tunnel library
(`com.wireguard.android:tunnel:1.0.20230706`, Apache-2.0), the same
library IP Chakra uses. Only arm64-v8a and armeabi-v7a native libraries
are bundled to keep the APK light. `build.sh` fetches it from Maven Central on first build (no binary
blobs in the repo), dexes the jar and packs the native libraries
directly (no Gradle).
