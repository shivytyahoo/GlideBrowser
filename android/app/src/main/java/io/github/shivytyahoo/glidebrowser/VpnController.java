package io.github.shivytyahoo.glidebrowser;

import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * IP Chakra VPN inside GlideBrowser: system-wide WARP (WireGuard).
 * Registration follows the same free Cloudflare client API method as
 * IP Chakra; keys and config are generated hand-written here. The
 * tunnel itself runs on the official WireGuard Android library, so
 * every app's traffic goes through it, not just the browser.
 */
public final class VpnController {
    public interface Callback {
        void onResult(boolean ok, String message);
    }

    private static volatile boolean connected;
    private static volatile boolean connecting;
    private static volatile String exitIp = "";
    private static volatile String lastError = "";
    private static GoBackend backend;
    private static Tunnel tunnel;
    private static Callback pendingCallback;

    private VpnController() { }

    public static boolean isConnected() { return connected; }
    public static boolean isConnecting() { return connecting; }

    public static String statusText(Context ctx) {
        if (connected) return "● Connected — WARP (WireGuard)";
        if (connecting) return "Connecting…";
        return "○ Disconnected";
    }

    public static String detailText(Context ctx) {
        if (connected && exitIp.length() > 0) {
            return "Exit IP: " + exitIp + " • system-wide, all apps covered";
        }
        if (lastError.length() > 0) return lastError;
        return "Free WARP identity, no signup. One tap connects.";
    }

    public static void connect(final Activity activity, final Callback callback) {
        if (connected) {
            callback.onResult(true, "VPN already connected");
            return;
        }
        if (connecting) return;
        Intent consent = GoBackend.VpnService.prepare(activity);
        if (consent != null) {
            pendingCallback = callback;
            activity.startActivityForResult(consent, 42);
            return;
        }
        startTunnel(activity, callback);
    }

    /** Called from MainActivity.onActivityResult for request code 42. */
    public static void onConsentResult(Activity activity, boolean granted) {
        Callback callback = pendingCallback;
        pendingCallback = null;
        if (callback == null) return;
        if (!granted) {
            lastError = "VPN permission was denied, so nothing connected.";
            callback.onResult(false, "VPN permission denied");
            return;
        }
        startTunnel(activity, callback);
    }

    private static void startTunnel(final Activity activity,
                                    final Callback callback) {
        connecting = true;
        lastError = "";
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String configText = ensureWarpConfig(activity);
                    Config config = Config.parse(new ByteArrayInputStream(
                            configText.getBytes("UTF-8")));
                    if (backend == null) {
                        backend = new GoBackend(activity.getApplicationContext());
                    }
                    if (tunnel == null) {
                        tunnel = new Tunnel() {
                            @Override public String getName() { return "ipchakra"; }
                            @Override public void onStateChange(State newState) {
                                if (newState == State.DOWN) {
                                    connected = false;
                                }
                            }
                        };
                    }
                    backend.setState(tunnel, Tunnel.State.UP, config);
                    // Verify before claiming connected: exit IP + warp=on.
                    String verifiedIp = null;
                    for (int attempt = 0; attempt < 6 && verifiedIp == null;
                         attempt++) {
                        Thread.sleep(1500);
                        verifiedIp = probeWarp();
                    }
                    if (verifiedIp == null) {
                        try {
                            backend.setState(tunnel, Tunnel.State.DOWN, config);
                        } catch (Exception ignored) { }
                        connecting = false;
                        connected = false;
                        lastError = "Tunnel started but traffic did not verify "
                                + "through WARP, so it was disconnected. "
                                + "Try again on a different network.";
                        callback.onResult(false, "VPN could not verify — disconnected");
                        return;
                    }
                    exitIp = verifiedIp;
                    connected = true;
                    connecting = false;
                    notifyVpn(activity, true);
                    callback.onResult(true, "VPN connected — exit IP " + exitIp);
                } catch (final Exception e) {
                    connecting = false;
                    connected = false;
                    lastError = "Connect failed: " + e.getMessage();
                    callback.onResult(false, "VPN failed: " + e.getMessage());
                }
            }
        }, "glide-vpn").start();
    }

    public static void disconnect(final Context ctx) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (backend != null && tunnel != null) {
                        String configText = ensureWarpConfig(ctx);
                        Config config = Config.parse(new ByteArrayInputStream(
                                configText.getBytes("UTF-8")));
                        backend.setState(tunnel, Tunnel.State.DOWN, config);
                    }
                } catch (Exception ignored) {
                } finally {
                    connected = false;
                    connecting = false;
                    exitIp = "";
                    notifyVpn(ctx, false);
                }
            }
        }, "glide-vpn-off").start();
    }

    private static String probeWarp() {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "https://www.cloudflare.com/cdn-cgi/trace").openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            String body = readAll(conn.getInputStream());
            conn.disconnect();
            String ip = "";
            boolean warp = false;
            for (String line : body.split("\n")) {
                if (line.startsWith("ip=")) ip = line.substring(3).trim();
                if (line.startsWith("warp=on") || line.startsWith("warp=plus")) {
                    warp = true;
                }
            }
            return warp && ip.length() > 0 ? ip : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void notifyVpn(Context ctx, boolean on) {
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (!on) {
            nm.cancel(43);
            return;
        }
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openIntent = PendingIntent.getActivity(ctx, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent off = new Intent(ctx, MainActivity.class);
        off.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        off.putExtra("glide_action", "vpn_disconnect");
        PendingIntent offIntent = PendingIntent.getActivity(ctx, 11, off,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        android.app.Notification.Builder builder =
                Build.VERSION.SDK_INT >= 26
                        ? new android.app.Notification.Builder(ctx, "vpn")
                        : new android.app.Notification.Builder(ctx);
        builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("IP Chakra VPN connected")
                .setContentText("WARP • exit IP " + exitIp)
                .setOngoing(true)
                .setContentIntent(openIntent)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        "Disconnect", offIntent);
        nm.notify(43, builder.build());
    }

    // ------------------------------------------------------------ WARP

    private static String ensureWarpConfig(Context ctx) throws Exception {
        SharedPreferences prefs = ctx.getSharedPreferences(
                "ipchakra", Context.MODE_PRIVATE);
        String priv = prefs.getString("warp_priv", null);
        String addr = prefs.getString("warp_addr", null);
        String peer = prefs.getString("warp_peer", null);
        String endpoint = prefs.getString("warp_endpoint", "162.159.192.1:2408");
        String addr6 = prefs.getString("warp_addr6", null);
        if (priv == null || addr == null || peer == null) {
            byte[] privateKey = new byte[32];
            new SecureRandom().nextBytes(privateKey);
            privateKey[0] &= (byte) 248;
            privateKey[31] &= (byte) 127;
            privateKey[31] |= (byte) 64;
            byte[] publicKey = Curve25519.publicKey(privateKey);
            priv = Base64.encodeToString(privateKey, Base64.NO_WRAP);
            String pub = Base64.encodeToString(publicKey, Base64.NO_WRAP);

            SimpleDateFormat fmt = new SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            JSONObject body = new JSONObject();
            body.put("install_id", UUID.randomUUID().toString());
            body.put("tos", fmt.format(new Date()));
            body.put("key", pub);
            body.put("fcm_token", "");
            body.put("type", "Android");
            body.put("locale", "en_US");

            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "https://api.cloudflareclient.com/v0a2223/reg")
                    .openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", "okhttp/3.12.1");
            conn.setDoOutput(true);
            OutputStream out = conn.getOutputStream();
            out.write(body.toString().getBytes("UTF-8"));
            out.close();
            int code = conn.getResponseCode();
            String response = readAll(code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream());
            conn.disconnect();
            if (code != 200) {
                throw new Exception("WARP registration failed (HTTP " + code + ")");
            }
            JSONObject json = new JSONObject(response);
            JSONObject config = json.getJSONObject("config");
            JSONObject peerObj = config.getJSONArray("peers").getJSONObject(0);
            peer = peerObj.getString("public_key");
            JSONObject ep = peerObj.optJSONObject("endpoint");
            if (ep != null && ep.optString("v4", "").length() > 0) {
                endpoint = ep.getString("v4");
            }
            JSONObject addresses = config.getJSONObject("interface")
                    .getJSONObject("addresses");
            addr = addresses.optString("v4", "172.16.0.2/32");
            addr6 = addresses.optString("v6", "");
            if (addr6.length() == 0) addr6 = null;
            SharedPreferences.Editor editor = prefs.edit();
            editor.putString("warp_priv", priv);
            editor.putString("warp_addr", addr);
            editor.putString("warp_peer", peer);
            editor.putString("warp_endpoint", endpoint);
            if (addr6 != null) editor.putString("warp_addr6", addr6);
            editor.apply();
        }
        boolean adBlockDns = new Store(ctx).adBlock();
        String dns = adBlockDns ? "94.140.14.14, 94.140.15.15"
                : "1.1.1.1, 1.0.0.1";
        String addresses = addr6 == null ? addr : addr + ", " + addr6;
        return "[Interface]\n"
                + "PrivateKey = " + priv + "\n"
                + "Address = " + addresses + "\n"
                + "DNS = " + dns + "\n\n"
                + "[Peer]\n"
                + "PublicKey = " + peer + "\n"
                + "AllowedIPs = 0.0.0.0/0, ::/0\n"
                + "Endpoint = " + endpoint + "\n"
                + "PersistentKeepalive = 25\n";
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), "UTF-8");
    }

    /** Minimal X25519 (RFC 7748) for WARP key generation, hand-written. */
    static final class Curve25519 {
        private static final BigInteger P = BigInteger.valueOf(2).pow(255)
                .subtract(BigInteger.valueOf(19));
        private static final BigInteger A24 = BigInteger.valueOf(121665);

        static byte[] publicKey(byte[] privateKey) {
            byte[] base = new byte[32];
            base[0] = 9;
            return scalarmult(privateKey, base);
        }

        private static byte[] scalarmult(byte[] scalar, byte[] uBytes) {
            byte[] k = scalar.clone();
            k[0] &= (byte) 248;
            k[31] &= (byte) 127;
            k[31] |= (byte) 64;
            BigInteger x1 = decode(uBytes);
            BigInteger x2 = BigInteger.ONE;
            BigInteger z2 = BigInteger.ZERO;
            BigInteger x3 = x1;
            BigInteger z3 = BigInteger.ONE;
            int swap = 0;
            for (int t = 254; t >= 0; t--) {
                int bit = (k[t / 8] >> (t % 8)) & 1;
                swap ^= bit;
                if (swap == 1) {
                    BigInteger tmp = x2; x2 = x3; x3 = tmp;
                    tmp = z2; z2 = z3; z3 = tmp;
                }
                swap = bit;
                BigInteger a = mod(x2.add(z2));
                BigInteger aa = mod(a.multiply(a));
                BigInteger b = mod(x2.subtract(z2));
                BigInteger bb = mod(b.multiply(b));
                BigInteger e = mod(aa.subtract(bb));
                BigInteger c = mod(x3.add(z3));
                BigInteger d = mod(x3.subtract(z3));
                BigInteger da = mod(d.multiply(a));
                BigInteger cb = mod(c.multiply(b));
                x3 = mod(da.add(cb).pow(2));
                z3 = mod(x1.multiply(mod(da.subtract(cb).pow(2))));
                x2 = mod(aa.multiply(bb));
                z2 = mod(e.multiply(aa.add(A24.multiply(e))));
            }
            if (swap == 1) {
                BigInteger tmp = x2; x2 = x3; x3 = tmp;
                tmp = z2; z2 = z3; z3 = tmp;
            }
            BigInteger result = mod(x2.multiply(z2.modPow(
                    P.subtract(BigInteger.valueOf(2)), P)));
            return encode(result);
        }

        private static BigInteger mod(BigInteger v) {
            BigInteger r = v.mod(P);
            return r;
        }

        private static BigInteger decode(byte[] bytes) {
            byte[] copy = bytes.clone();
            copy[31] &= (byte) 127;
            byte[] big = new byte[33];
            for (int i = 0; i < 32; i++) big[32 - i] = copy[i];
            return new BigInteger(big).mod(P);
        }

        private static byte[] encode(BigInteger value) {
            byte[] out = new byte[32];
            BigInteger v = value;
            for (int i = 0; i < 32; i++) {
                out[i] = (byte) v.intValue();
                v = v.shiftRight(8);
            }
            return out;
        }
    }
}
