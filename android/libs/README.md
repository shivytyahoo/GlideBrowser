# Bundled native cores

No binary blobs live in the repo: `build.sh` fetches each core once
on first build, keeps only the arm64-v8a and armeabi-v7a native
libraries, and dexes the jars directly (no Gradle).

## WireGuard (WARP)

`wireguard-tunnel.jar` and the `libwg*.so` files come from the
official WireGuard Android tunnel library
(`com.wireguard.android:tunnel:1.0.20230706`, Apache-2.0) from Maven
Central, the same library IP Chakra uses.

## OpenVPN (country servers)

`openvpn.jar`, `openvpn-res/` and the `libopenvpn.so` family come
from `com.github.nizwar:openvpn_library:b3941ef040` on jitpack — the
ics-openvpn based core (GPL-2.0, Arne Schwabe and contributors) that
IP Chakra's `openvpn_flutter` plugin uses. Its resources are merged
with aapt2 and its `R` class is generated via `--extra-packages`.
Two tiny hand-written API-compatible shims
(`androidx.localbroadcastmanager.content.LocalBroadcastManager` and
`androidx.core.util.Pair`, in `app/src/main/java/androidx/`) stand in
for the AndroidX classes the core references, so the whole AndroidX
library is not bundled.

Country servers are free VPNGate relays (University of Tsukuba):
the list comes from the community pool mirror
(GeorgeXie2333/vpngate-list-mirror via jsDelivr) with the official
VPNGate API as fallback, configs are fetched per server and verified
against the published SHA-256, and the public VPNGate credentials
(`vpn` / `vpn`) are used, as published on vpngate.net.

## Xray (stealth links)

`libv2ray.jar` and `libv2jni.so` come from AndroidLibXrayLite
(2dust/AndroidLibXrayLite, MPL-2.0) as packaged in
`flutter_v2ray_client` 3.5.0 on pub.dev — the same core IP Chakra
uses. The package archive's SHA-256 is verified in `build.sh`. The
geoip/geosite assets are not bundled (GlideBrowser's generated
configs never reference geo rules) and tun2socks is not needed (the
core's built-in TUN inbound consumes the VpnService file descriptor
directly).
