package io.github.shivytyahoo.glidebrowser;

import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.util.Base64;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;

import de.blinkt.openvpn.OpenVpnApi;
import de.blinkt.openvpn.core.ConnectionStatus;
import de.blinkt.openvpn.core.OpenVPNThread;
import de.blinkt.openvpn.core.VpnStatus;

import io.github.shivytyahoo.glidebrowser.vpn.PoolClient;
import io.github.shivytyahoo.glidebrowser.vpn.StealthLink;
import io.github.shivytyahoo.glidebrowser.vpn.XrayVpnService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * IP Chakra VPN inside GlideBrowser — every protocol, one controller:
 * WARP (WireGuard), OpenVPN country servers (VPNGate pool) and
 * stealth links (Xray: VLESS/Trojan/Shadowsocks/VMess/Hysteria2).
 * Only one VpnService can be active at a time, so switching protocol
 * or server disconnects the previous tunnel first. "Connected" is
 * shown only after the exit IP verifies through the tunnel.
 */
public final class VpnController {
    public interface Callback {
        void onResult(boolean ok, String message);
    }

    public static final String PROTOCOL_WARP = "warp";
    public static final String PROTOCOL_OPENVPN = "openvpn";
    public static final String PROTOCOL_XRAY = "xray";

    private static volatile boolean connected;
    private static volatile boolean connecting;
    private static volatile String activeProtocol = "";
    private static volatile String serverLabel = "";
    private static volatile String exitIp = "";
    private static volatile String exitCountryCode = "";
    private static volatile String lastError = "";
    private static volatile String stageText = "";
    private static volatile long pingMs = -1;
    private static volatile double speedMbps = -1;
    private static volatile boolean lastProbeWarp;
    private static GoBackend backend;
    private static Tunnel tunnel;
    private static Runnable pendingAction;
    private static Callback pendingCallback;
    private static volatile String selectedServerId = "warp-1";
    private static volatile String selectedEndpoint = "";
    private static PoolClient poolClient;
    private static volatile boolean poolLoading;
    private static volatile int connectGeneration;
    private static final List<String> LOG =
            Collections.synchronizedList(new ArrayList<String>());

    /** WARP endpoints (bundled from IPChakra servers.json). */
    public static final String[][] SERVERS = {
            {"warp-1", "🌐 WARP Free 1", "162.159.192.1:2408", "wireguard"},
            {"warp-2", "🌐 WARP Free 2", "162.159.193.1:2408", "wireguard"},
            {"warp-3", "🌐 WARP Free 3", "188.114.96.1:2408", "wireguard"},
            {"warp-4", "🌐 WARP Free 4", "162.159.195.1:2408", "wireguard"},
            {"warp-5", "🌐 WARP Free 5", "188.114.97.1:2408", "wireguard"},
            {"warp-6", "🌐 WARP Free 6", "188.114.98.1:2408", "wireguard"},
            {"warp-7", "🌐 WARP Free 7", "188.114.99.1:2408", "wireguard"},
    };
    private static final String[] FALLBACK_PORTS =
            {"2408", "500", "1701", "4500", "4443", "8443"};

    private VpnController() { }

    public static void log(String line) {
        LOG.add(new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date()) + " " + line);
        while (LOG.size() > 300) LOG.remove(0);
    }

    public static String diagnostics(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("GlideBrowser VPN diagnostics\n");
        sb.append("connected=").append(connected)
          .append(" connecting=").append(connecting)
          .append(" protocol=").append(activeProtocol)
          .append(" server=").append(serverLabel)
          .append(" exitIp=").append(exitIp)
          .append(" exitCountry=").append(exitCountryCode)
          .append(" selected=").append(selectionKind(ctx))
          .append('/').append(selectionId(ctx))
          .append(" endpoint=").append(selectedEndpoint)
          .append(" stage=").append(stageText)
          .append(" pingMs=").append(pingMs)
          .append(" speedMbps=").append(speedMbps).append('\n');
        sb.append("pool source=").append(pool(ctx).source)
          .append(" servers=").append(pool(ctx).servers.size())
          .append(" poolError=").append(pool(ctx).error).append('\n');
        sb.append("lastError=").append(lastError).append('\n');
        synchronized (LOG) {
            for (String line : LOG) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ state

    public static boolean isConnected() { return connected; }
    public static boolean isConnecting() { return connecting; }
    public static String activeProtocol() { return activeProtocol; }
    public static String serverLabel() { return serverLabel; }
    public static String exitIp() { return exitIp; }
    public static String exitCountryCode() { return exitCountryCode; }
    public static String lastError() { return lastError; }
    public static String stageText() { return stageText; }
    public static long pingMs() { return pingMs; }
    public static double speedMbps() { return speedMbps; }

    /** Visible connect stage (UI + diagnostics), e.g. "Verifying…". */
    private static void setStage(String stage) {
        stageText = stage;
        log("stage: " + stage);
    }

    public static String speedText() {
        StringBuilder sb = new StringBuilder();
        if (pingMs >= 0) sb.append(pingMs).append(" ms");
        if (speedMbps >= 0) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(String.format(Locale.US, "%.1f Mbps", speedMbps));
        }
        return sb.toString();
    }

    public static String protocolLabel(String protocol) {
        if (PROTOCOL_OPENVPN.equals(protocol)) return "OpenVPN";
        if (PROTOCOL_XRAY.equals(protocol)) return "Stealth (Xray)";
        return "WARP (WireGuard)";
    }

    public static String statusText(Context ctx) {
        if (connected) {
            return "● Connected — " + protocolLabel(activeProtocol);
        }
        if (connecting) {
            return stageText.length() > 0 ? stageText : "Connecting…";
        }
        return "○ Disconnected";
    }

    public static String detailText(Context ctx) {
        if (connected && exitIp.length() > 0) {
            String speed = speedText();
            return "Exit IP: " + exitIp
                    + (speed.length() > 0 ? " • " + speed : "")
                    + " • system-wide, all apps covered";
        }
        if (connecting && stageText.length() > 0) return stageText;
        if (lastError.length() > 0) return lastError;
        return "WARP, OpenVPN countries and stealth links. One tap connects.";
    }

    // -------------------------------------------------------- selection

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("ipchakra", Context.MODE_PRIVATE);
    }

    /** warp | openvpn (country code) | xray (link index) */
    public static String selectionKind(Context ctx) {
        return prefs(ctx).getString("selection_kind", PROTOCOL_WARP);
    }

    public static String selectionId(Context ctx) {
        return prefs(ctx).getString("selection_id", "warp-1");
    }

    public static String selectedServerId(Context ctx) {
        return prefs(ctx).getString("selected_server", "warp-1");
    }

    public static void selectWarp(Context ctx, String id, String endpoint) {
        selectedServerId = id;
        selectedEndpoint = endpoint;
        prefs(ctx).edit()
                .putString("selection_kind", PROTOCOL_WARP)
                .putString("selection_id", id)
                .putString("selected_server", id)
                .putString("selected_endpoint", endpoint).apply();
        log("selected WARP " + id + " " + endpoint);
    }

    /** Compatibility: old panel called selectServer for WARP rows. */
    public static void selectServer(Context ctx, String id, String endpoint) {
        selectWarp(ctx, id, endpoint);
    }

    public static void selectCountry(Context ctx, String countryCode,
                                     String countryName) {
        prefs(ctx).edit()
                .putString("selection_kind", PROTOCOL_OPENVPN)
                .putString("selection_id", countryCode)
                .putString("selection_label", countryName).apply();
        log("selected OpenVPN country " + countryCode + " " + countryName);
    }

    public static void selectStealth(Context ctx, int index, String label) {
        prefs(ctx).edit()
                .putString("selection_kind", PROTOCOL_XRAY)
                .putString("selection_id", String.valueOf(index))
                .putString("selection_label", label).apply();
        log("selected stealth #" + index + " " + label);
    }

    public static String selectionLabel(Context ctx) {
        String kind = selectionKind(ctx);
        if (PROTOCOL_OPENVPN.equals(kind)) {
            String label = prefs(ctx).getString("selection_label", "");
            return (label.length() > 0 ? label : selectionId(ctx))
                    + " • OpenVPN";
        }
        if (PROTOCOL_XRAY.equals(kind)) {
            String label = prefs(ctx).getString("selection_label", "");
            return (label.length() > 0 ? label : "Stealth server")
                    + " • Stealth";
        }
        for (String[] server : SERVERS) {
            if (server[0].equals(selectionId(ctx))) {
                return server[1] + " • WireGuard";
            }
        }
        return "WARP • WireGuard";
    }

    // ------------------------------------------------------------- pool

    public static synchronized PoolClient pool(Context ctx) {
        if (poolClient == null) {
            poolClient = new PoolClient(
                    new File(ctx.getFilesDir(), "vpn"),
                    new PoolClient.Logger() {
                        @Override public void log(String line) {
                            VpnController.log(line);
                        }
                    });
        }
        return poolClient;
    }

    public static boolean isPoolLoading() { return poolLoading; }

    /** Load/refresh the country pool off the UI thread. */
    public static void loadPool(final Context ctx, final boolean force,
                                final Runnable onDone) {
        if (poolLoading) {
            if (onDone != null) onDone.run();
            return;
        }
        poolLoading = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    pool(ctx).load(force);
                } catch (Exception e) {
                    log("pool load failed: " + e);
                } finally {
                    poolLoading = false;
                    if (onDone != null) onDone.run();
                }
            }
        }, "glide-vpn-pool").start();
    }

    // ----------------------------------------------------- stealth list

    public static List<String> stealthLinks(Context ctx) {
        List<String> out = new ArrayList<String>();
        try {
            JSONArray array = new JSONArray(
                    prefs(ctx).getString("stealth_links", "[]"));
            for (int i = 0; i < array.length(); i++) {
                out.add(array.optString(i, ""));
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Returns an error message, or null when the link was saved. */
    public static String addStealthLink(Context ctx, String link) {
        String trimmed = link == null ? "" : link.trim();
        StealthLink.Info info = StealthLink.parse(trimmed);
        if (info == null) {
            return "That link is not a supported stealth link "
                    + "(vless://, trojan://, ss://, vmess://, hysteria2://).";
        }
        List<String> links = stealthLinks(ctx);
        if (links.contains(trimmed)) return "That server is already saved.";
        links.add(trimmed);
        saveStealthLinks(ctx, links);
        log("stealth link imported " + info.scheme + " "
                + info.host + ":" + info.port + " " + info.displayName());
        return null;
    }

    public static void removeStealthLink(Context ctx, int index) {
        List<String> links = stealthLinks(ctx);
        if (index < 0 || index >= links.size()) return;
        links.remove(index);
        saveStealthLinks(ctx, links);
        if (PROTOCOL_XRAY.equals(selectionKind(ctx))) {
            prefs(ctx).edit()
                    .putString("selection_kind", PROTOCOL_WARP)
                    .putString("selection_id", "warp-1").apply();
        }
        log("stealth link removed #" + index);
    }

    private static void saveStealthLinks(Context ctx, List<String> links) {
        JSONArray array = new JSONArray();
        for (String link : links) array.put(link);
        prefs(ctx).edit().putString("stealth_links", array.toString()).apply();
    }

    // ---------------------------------------------------------- connect

    /** Connect whatever is currently selected. */
    public static void connect(final Activity activity, final Callback callback) {
        String kind = selectionKind(activity);
        if (PROTOCOL_OPENVPN.equals(kind)) {
            connectCountry(activity, selectionId(activity), callback);
        } else if (PROTOCOL_XRAY.equals(kind)) {
            int index = 0;
            try {
                index = Integer.parseInt(selectionId(activity));
            } catch (Exception ignored) { }
            connectStealth(activity, index, callback);
        } else {
            connectWarp(activity, callback);
        }
    }

    public static void connectWarp(final Activity activity,
                                   final Callback callback) {
        withConsent(activity, callback, new Runnable() {
            @Override public void run() {
                startWarp(activity, callback);
            }
        });
    }

    public static void connectCountry(final Activity activity,
                                      final String countryCode,
                                      final Callback callback) {
        withConsent(activity, callback, new Runnable() {
            @Override public void run() {
                startCountry(activity, countryCode, callback);
            }
        });
    }

    public static void connectStealth(final Activity activity,
                                      final int index,
                                      final Callback callback) {
        withConsent(activity, callback, new Runnable() {
            @Override public void run() {
                startStealth(activity, index, callback);
            }
        });
    }

    /** Fastest = lowest ping measured from this device, then connect. */
    public static void connectFastest(final Activity activity,
                                      final Callback callback) {
        withConsent(activity, callback, new Runnable() {
            @Override public void run() {
                startFastest(activity, callback);
            }
        });
    }

    private static void withConsent(final Activity activity,
                                    final Callback callback,
                                    final Runnable action) {
        if (connecting) {
            callback.onResult(false, "VPN is already connecting…");
            return;
        }
        Intent consent = VpnService.prepare(activity);
        if (consent != null) {
            pendingAction = action;
            pendingCallback = callback;
            activity.startActivityForResult(consent, 42);
            return;
        }
        action.run();
    }

    /** Called from MainActivity.onActivityResult for request code 42. */
    public static void onConsentResult(Activity activity, boolean granted) {
        Runnable action = pendingAction;
        Callback callback = pendingCallback;
        pendingAction = null;
        pendingCallback = null;
        if (action == null) return;
        if (!granted) {
            lastError = "VPN permission was denied, so nothing connected.";
            log("VPN consent denied");
            if (callback != null) {
                callback.onResult(false, "VPN permission denied");
            }
            return;
        }
        action.run();
    }

    /** A tunnel died outside our control (revoked / core shutdown). */
    public static void onExternalDisconnect(String protocol) {
        if (protocol != null && protocol.equals(activeProtocol)) {
            connected = false;
            connecting = false;
            exitIp = "";
            exitCountryCode = "";
            activeProtocol = "";
            log("external disconnect " + protocol);
        }
    }

    // ------------------------------------------------------- disconnect

    public static void disconnect(final Context ctx) {
        new Thread(new Runnable() {
            @Override public void run() {
                disconnectNow(ctx);
                notifyVpn(ctx, false);
                log("disconnected");
            }
        }, "glide-vpn-off").start();
    }

    /** Stop whichever tunnel is up and wait briefly for it to settle. */
    private static void disconnectNow(Context ctx) {
        connectGeneration++;
        String was = activeProtocol;
        try {
            if (PROTOCOL_OPENVPN.equals(was) || openVpnStateListener != null) {
                stopOpenVpn();
            }
        } catch (Exception e) {
            log("openvpn stop error " + e);
        }
        try {
            Intent stop = new Intent(ctx, XrayVpnService.class);
            stop.setAction(XrayVpnService.ACTION_STOP);
            ctx.startService(stop);
        } catch (Exception e) {
            log("xray stop error " + e);
        }
        try {
            if (backend != null && tunnel != null) {
                String[] parts = ensureWarpIdentity(ctx).split("\n", -1);
                Config config = Config.parse(new ByteArrayInputStream(
                        buildConfig(ctx, parts,
                                selectedEndpoint.length() > 0
                                        ? selectedEndpoint : parts[4])
                                .getBytes("UTF-8")));
                backend.setState(tunnel, Tunnel.State.DOWN, config);
            }
        } catch (Exception e) {
            log("wireguard stop error " + e);
        }
        connected = false;
        connecting = false;
        activeProtocol = "";
        serverLabel = "";
        exitIp = "";
        exitCountryCode = "";
        stageText = "";
        pingMs = -1;
        speedMbps = -1;
        if (was.length() > 0) {
            try {
                Thread.sleep(700);
            } catch (InterruptedException ignored) { }
        }
    }

    // ------------------------------------------------------------- WARP

    private static void startWarp(final Activity activity,
                                  final Callback callback) {
        connecting = true;
        lastError = "";
        setStage("Connecting… WARP");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    disconnectNow(activity);
                    connecting = true;
                    int generation = connectGeneration;
                    String baseline = probeExitIp(false);
                    log("warp baseline exit=" + baseline);
                    if (warpAttempt(activity, generation, baseline)) {
                        connecting = false;
                        stageText = "";
                        callback.onResult(true, "VPN connected — WARP"
                                + " exit IP " + exitIp
                                + (speedText().length() > 0
                                        ? " • " + speedText() : ""));
                    } else if (generation == connectGeneration) {
                        failConnect(callback, "WARP could not connect on "
                                + "this network. Try Fastest or a country "
                                + "server — diagnostics shows each attempt.");
                    }
                } catch (Exception e) {
                    log("warp connect failed " + e);
                    failConnect(callback, "VPN failed: " + e.getMessage());
                }
            }
        }, "glide-vpn-warp").start();
    }

    /**
     * Synchronous WARP attempt (caller owns the thread). Endpoint
     * ladder with handshake detection: a dead endpoint is abandoned
     * in ~5 s (old code probed 8 x up to 12 s per endpoint, so one
     * connect could crawl for minutes and look like "never
     * connects"). If no endpoint handshakes and the identity was
     * pre-existing, re-register once (stale/revoked registration)
     * and retry. A verified-but-crawling endpoint (<1 Mbps
     * measured) is swapped for the next one.
     */
    private static boolean warpAttempt(Activity activity, int generation,
                                       String baseline) throws Exception {
        boolean hadIdentity = prefs(activity).getString("warp_priv", null)
                != null;
        for (int identityRound = 0; identityRound < 2; identityRound++) {
            String identity = ensureWarpIdentity(activity);
            String[] parts = identity.split("\n", -1);
            // parts: priv, addr, addr6, peer, registeredEndpoint
            List<String> endpoints = new ArrayList<String>();
            String chosen = prefs(activity).getString("selected_endpoint", "");
            if (chosen.length() > 0) endpoints.add(chosen);
            if (!endpoints.contains(parts[4])) endpoints.add(parts[4]);
            for (String[] server : SERVERS) {
                if (!endpoints.contains(server[2])) endpoints.add(server[2]);
            }
            String firstHost = endpoints.get(0).split(":")[0];
            for (String port : FALLBACK_PORTS) {
                String ep = firstHost + ":" + port;
                if (!endpoints.contains(ep)) endpoints.add(ep);
            }
            if (backend == null) {
                backend = new GoBackend(activity.getApplicationContext());
            }
            if (tunnel == null) {
                tunnel = new Tunnel() {
                    @Override public String getName() { return "ipchakra"; }
                    @Override public void onStateChange(State newState) {
                        log("wireguard tunnel state " + newState);
                        if (newState == State.DOWN
                                && PROTOCOL_WARP.equals(activeProtocol)) {
                            connected = false;
                        }
                    }
                };
            }
            boolean anyHandshake = false;
            int attempts = Math.min(endpoints.size(), 9);
            for (int i = 0; i < attempts; i++) {
                if (generation != connectGeneration) return false;
                String endpoint = endpoints.get(i);
                Config config = null;
                try {
                    setStage("Connecting… WARP " + endpoint);
                    log("warp trying endpoint " + endpoint);
                    config = Config.parse(new ByteArrayInputStream(
                            buildConfig(activity, parts, endpoint)
                                    .getBytes("UTF-8")));
                    backend.setState(tunnel, Tunnel.State.UP, config);
                    boolean handshake = waitWireGuardHandshake(5000);
                    log("warp endpoint " + endpoint
                            + " handshake=" + handshake);
                    if (!handshake) {
                        backend.setState(tunnel, Tunnel.State.DOWN, config);
                        Thread.sleep(300);
                        continue;
                    }
                    anyHandshake = true;
                    setStage("Verifying… WARP");
                    String verifiedIp = null;
                    for (int probe = 0; probe < 2 && verifiedIp == null;
                            probe++) {
                        verifiedIp = probeExitIp(true);
                        if (verifiedIp == null) {
                            // Handshake is real; a trace hiccup must
                            // not kill a working tunnel. Any exit IP
                            // different from baseline also proves it.
                            String any = probeExitIp(false);
                            if (any != null && (baseline == null
                                    || !any.equals(baseline))) {
                                verifiedIp = any;
                            }
                        }
                        if (verifiedIp == null) Thread.sleep(600);
                    }
                    if (verifiedIp == null) {
                        log("warp handshake but exit unverified via "
                                + endpoint);
                        backend.setState(tunnel, Tunnel.State.DOWN, config);
                        Thread.sleep(300);
                        continue;
                    }
                    setStage("Checking speed… WARP");
                    measureTunnelPing();
                    double mbps = measureThroughputMbps();
                    if (isSlow(mbps) && i + 1 < attempts) {
                        log("warp endpoint " + endpoint + " slow ("
                                + mbps + " Mbps), trying next");
                        backend.setState(tunnel, Tunnel.State.DOWN, config);
                        Thread.sleep(300);
                        continue;
                    }
                    selectedEndpoint = endpoint;
                    exitIp = verifiedIp;
                    activeProtocol = PROTOCOL_WARP;
                    serverLabel = "WARP";
                    connected = true;
                    notifyVpn(activity, true);
                    log("warp verified via " + endpoint + " exitIp="
                            + verifiedIp + " ping=" + pingMs
                            + " speed=" + speedMbps);
                    return true;
                } catch (Exception e) {
                    log("warp endpoint " + endpoint + " failed stage="
                            + stageText + ": " + e);
                    try {
                        if (config != null) {
                            backend.setState(tunnel, Tunnel.State.DOWN,
                                    config);
                        }
                    } catch (Exception ignored) { }
                }
            }
            if (!anyHandshake && hadIdentity && identityRound == 0) {
                // Every endpoint silent with an old identity: the
                // registration may be stale/revoked. Re-register
                // once and retry instead of giving up.
                log("warp no handshake anywhere; re-registering identity");
                setStage("Registering WARP…");
                prefs(activity).edit()
                        .remove("warp_priv").remove("warp_addr")
                        .remove("warp_peer").remove("warp_endpoint")
                        .remove("warp_addr6").apply();
                hadIdentity = false;
                continue;
            }
            break;
        }
        log("warp FAILED all endpoints");
        return false;
    }

    /** Poll WireGuard statistics until a fresh handshake lands. */
    private static boolean waitWireGuardHandshake(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long started = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            try {
                com.wireguard.android.backend.Statistics stats =
                        backend.getStatistics(tunnel);
                if (stats != null) {
                    for (com.wireguard.crypto.Key key : stats.peers()) {
                        com.wireguard.android.backend.Statistics.PeerStats
                                peer = stats.peer(key);
                        if (peer != null
                                && peer.latestHandshakeEpochMillis()
                                        >= started - 2000
                                && peer.rxBytes() > 0) {
                            return true;
                        }
                    }
                }
            } catch (Exception e) {
                log("wireguard stats error " + e.getMessage());
                return false;
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    // ---------------------------------------------------------- OpenVPN

    private static volatile String openVpnState = "";
    private static volatile String openVpnDetail = "";
    private static VpnStatus.StateListener openVpnStateListener;

    private static void ensureOpenVpnListener() {
        if (openVpnStateListener != null) return;
        openVpnStateListener = new VpnStatus.StateListener() {
            @Override public void updateState(String state, String logMessage,
                                              int localizedResId,
                                              ConnectionStatus level,
                                              Intent intent) {
                openVpnState = state == null ? "" : state;
                openVpnDetail = logMessage == null ? "" : logMessage;
                log("openvpn state " + openVpnState + " level=" + level
                        + (openVpnDetail.length() > 0
                                ? " " + openVpnDetail : ""));
                if (level == ConnectionStatus.LEVEL_NOTCONNECTED
                        && PROTOCOL_OPENVPN.equals(activeProtocol)
                        && connected) {
                    connected = false;
                    log("openvpn tunnel dropped");
                }
            }

            @Override public void setConnectedVPN(String uuid) { }
        };
        VpnStatus.addStateListener(openVpnStateListener);
    }

    private static void stopOpenVpn() {
        try {
            OpenVPNThread.stop();
        } catch (Throwable e) {
            log("openvpn thread stop failed: " + e);
        }
    }

    private static void startCountry(final Activity activity,
                                     final String countryCode,
                                     final Callback callback) {
        connecting = true;
        lastError = "";
        setStage("Connecting… " + countryCode);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    disconnectNow(activity);
                    connecting = true;
                    PoolClient pool = pool(activity);
                    if (pool.servers.isEmpty()) {
                        setStage("Loading server list…");
                        pool.load(false);
                    }
                    PoolClient.Country country = null;
                    for (PoolClient.Country c : pool.countries()) {
                        if (c.code.equalsIgnoreCase(countryCode)) {
                            country = c;
                            break;
                        }
                    }
                    if (country == null || country.servers.isEmpty()) {
                        failConnect(callback, "No servers found for "
                                + countryCode + ". Refresh the server list.");
                        return;
                    }
                    final int generation = connectGeneration;
                    String baseline = probeExitIp(false);
                    log("openvpn " + country.name + " servers="
                            + country.servers.size() + " baseline=" + baseline);
                    List<PoolClient.Server> ranked =
                            rankMeasured(country.servers, 8);
                    int tries = Math.min(5, ranked.size());
                    for (int i = 0; i < tries; i++) {
                        PoolClient.Server server = ranked.get(i);
                        if (generation != connectGeneration) return;
                        setStage("Connecting… " + country.name + " ("
                                + (i + 1) + "/" + tries + ")");
                        if (tryOpenVpnServer(activity, pool, server,
                                country.name, baseline,
                                i + 1 < tries)) {
                            connecting = false;
                            stageText = "";
                            callback.onResult(true,
                                    "VPN connected — " + country.name
                                            + " exit IP " + exitIp
                                            + (speedText().length() > 0
                                                    ? " • " + speedText()
                                                    : ""));
                            return;
                        }
                    }
                    failConnect(callback, "Could not connect to "
                            + country.name + " after " + tries
                            + " servers. Try WARP/Fastest — "
                            + "diagnostics shows each attempt.");
                } catch (Exception e) {
                    log("openvpn connect failed " + e);
                    failConnect(callback, "VPN failed: " + e.getMessage());
                }
            }
        }, "glide-vpn-openvpn").start();
    }

    /**
     * Rank the top candidates by real measured ping from this
     * device (parallel, 1.5 s cap) folded into the speed score
     * with UDP/throughput/sessions. Listed ping alone used to land
     * users on relays that crawl from India.
     */
    private static List<PoolClient.Server> rankMeasured(
            List<PoolClient.Server> servers, int maxCandidates) {
        List<PoolClient.Server> candidates =
                new ArrayList<PoolClient.Server>(
                        servers.subList(0, Math.min(maxCandidates,
                                servers.size())));
        final long[] measured = new long[candidates.size()];
        List<Thread> threads = new ArrayList<Thread>();
        for (int i = 0; i < candidates.size(); i++) {
            final int index = i;
            final PoolClient.Server server = candidates.get(i);
            measured[i] = -1;
            if (server.port <= 0 || server.udp) continue;
            Thread thread = new Thread(new Runnable() {
                @Override public void run() {
                    measured[index] = measureTcp(server.ip, server.port);
                }
            }, "glide-vpn-ping");
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            try {
                thread.join(2000);
            } catch (InterruptedException ignored) { }
        }
        List<Integer> order = new ArrayList<Integer>();
        for (int i = 0; i < candidates.size(); i++) {
            order.add(i);
            log("rank " + candidates.get(i).label() + " "
                    + candidates.get(i).ip + ":" + candidates.get(i).port
                    + (candidates.get(i).udp ? " UDP" : " TCP")
                    + " measured=" + measured[i] + " ms score="
                    + String.format(Locale.US, "%.0f",
                            PoolClient.scoreServer(candidates.get(i),
                                    measured[i])));
        }
        Collections.sort(order, new java.util.Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) {
                return Double.compare(
                        PoolClient.scoreServer(candidates.get(a),
                                measured[a]),
                        PoolClient.scoreServer(candidates.get(b),
                                measured[b]));
            }
        });
        List<PoolClient.Server> ranked = new ArrayList<PoolClient.Server>();
        for (int index : order) ranked.add(candidates.get(index));
        // Remaining servers keep listed order as later fallbacks.
        for (int i = maxCandidates; i < servers.size(); i++) {
            ranked.add(servers.get(i));
        }
        return ranked;
    }

    /**
     * Fastest means fastest: WARP (Cloudflare anycast) first — it
     * is almost always far quicker than a volunteer VPNGate relay.
     * Only when WARP cannot connect on this network do we measure
     * the pool and take the best-scoring relay. (Old Fastest went
     * straight to VPNGate: that was the maha-slow complaint.)
     */
    private static void startFastest(final Activity activity,
                                     final Callback callback) {
        connecting = true;
        lastError = "";
        setStage("Connecting… Fastest (WARP)");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    disconnectNow(activity);
                    connecting = true;
                    int generation = connectGeneration;
                    String baseline = probeExitIp(false);
                    log("fastest baseline exit=" + baseline);
                    if (warpAttempt(activity, generation, baseline)) {
                        selectWarp(activity, selectedServerId,
                                selectedEndpoint);
                        connecting = false;
                        stageText = "";
                        callback.onResult(true, "VPN connected — "
                                + "Fastest (WARP) exit IP " + exitIp
                                + (speedText().length() > 0
                                        ? " • " + speedText() : ""));
                        return;
                    }
                    if (generation != connectGeneration) return;
                    log("fastest: WARP failed, measuring pool relays");
                    setStage("WARP unreachable — measuring servers…");
                    PoolClient pool = pool(activity);
                    if (pool.servers.isEmpty()) pool.load(false);
                    List<PoolClient.Server> candidates =
                            new ArrayList<PoolClient.Server>();
                    for (PoolClient.Country country : pool.countries()) {
                        PoolClient.Server best = country.best();
                        if (best != null) candidates.add(best);
                    }
                    Collections.sort(candidates, PoolClient.SERVER_ORDER);
                    if (candidates.isEmpty()) {
                        failConnect(callback, "WARP could not connect "
                                + "and no country servers are loaded. "
                                + "Check the internet and retry.");
                        return;
                    }
                    List<PoolClient.Server> ranked =
                            rankMeasured(candidates, 16);
                    int tries = Math.min(4, ranked.size());
                    for (int i = 0; i < tries; i++) {
                        PoolClient.Server server = ranked.get(i);
                        if (generation != connectGeneration) return;
                        setStage("Connecting… " + server.country + " ("
                                + (i + 1) + "/" + tries + ")");
                        if (tryOpenVpnServer(activity, pool, server,
                                server.country, baseline,
                                i + 1 < tries)) {
                            selectCountry(activity, server.countryCode,
                                    server.country);
                            connecting = false;
                            stageText = "";
                            callback.onResult(true, "VPN connected — "
                                    + server.country + " (fastest "
                                    + "available) exit IP " + exitIp
                                    + (speedText().length() > 0
                                            ? " • " + speedText() : ""));
                            return;
                        }
                    }
                    failConnect(callback, "Neither WARP nor the fastest "
                            + "country servers connected. Diagnostics "
                            + "shows each attempt — try another network.");
                } catch (Exception e) {
                    log("fastest connect failed " + e);
                    failConnect(callback, "VPN failed: " + e.getMessage());
                }
            }
        }, "glide-vpn-fastest").start();
    }

    private static long measureTcp(String host, int port) {
        Socket socket = new Socket();
        try {
            long start = System.currentTimeMillis();
            socket.connect(new InetSocketAddress(host, port), 1500);
            return System.currentTimeMillis() - start;
        } catch (Exception e) {
            return -1;
        } finally {
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    /** One OpenVPN attempt; true only after exit IP verifies. */
    private static boolean tryOpenVpnServer(Activity activity, PoolClient pool,
                                            PoolClient.Server server,
                                            String countryName,
                                            String baseline,
                                            boolean moreServers) {
        try {
            log("openvpn trying " + server.label() + " " + server.ip
                    + ":" + server.port + " " + (server.udp ? "UDP" : "TCP")
                    + " ping=" + server.pingMs + " mbps=" + server.mbps);
            String config = PoolClient.sanitizeOpenVpnConfig(
                    pool.fetchConfig(server));
            ensureOpenVpnListener();
            openVpnState = "";
            // VPNGate public credentials (published on vpngate.net).
            OpenVpnApi.startVpn(activity, config,
                    "IP Chakra " + countryName, "vpn", "vpn",
                    new ArrayList<String>());
            long deadline = System.currentTimeMillis() + 20000;
            boolean sawConnected = false;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(1000);
                String state = openVpnState.toUpperCase(Locale.US);
                if (state.contains("AUTH_FAILED")
                        || state.contains("EXITING")
                        || state.contains("NONETWORK")) {
                    log("openvpn attempt ended state=" + state);
                    break;
                }
                if (state.contains("CONNECTED")) {
                    sawConnected = true;
                    setStage("Verifying… " + countryName);
                    String ip = probeExitIp(false);
                    if (ip != null && (baseline == null
                            || !ip.equals(baseline))) {
                        setStage("Checking speed… " + countryName);
                        measureTunnelPing();
                        double mbps = measureThroughputMbps();
                        if (isSlow(mbps) && moreServers) {
                            log("openvpn " + server.label() + " slow ("
                                    + mbps + " Mbps), switching server");
                            break;
                        }
                        exitIp = ip;
                        activeProtocol = PROTOCOL_OPENVPN;
                        serverLabel = countryName;
                        connected = true;
                        notifyVpn(activity, true);
                        log("openvpn verified " + server.label()
                                + " exitIp=" + ip + " country="
                                + exitCountryCode + " ping=" + pingMs
                                + " speed=" + speedMbps);
                        return true;
                    }
                    log("openvpn connected but exit not verified yet ip="
                            + ip + " baseline=" + baseline);
                }
            }
            log("openvpn attempt failed " + server.label()
                    + " sawConnected=" + sawConnected
                    + " lastState=" + openVpnState);
        } catch (Exception e) {
            log("openvpn attempt error " + server.label() + ": " + e);
        }
        stopOpenVpn();
        try {
            Thread.sleep(800);
        } catch (InterruptedException ignored) { }
        return false;
    }

    // ------------------------------------------------------------ Xray

    private static void startStealth(final Activity activity, final int index,
                                     final Callback callback) {
        connecting = true;
        lastError = "";
        setStage("Connecting… Stealth");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    disconnectNow(activity);
                    connecting = true;
                    List<String> links = stealthLinks(activity);
                    if (index < 0 || index >= links.size()) {
                        failConnect(callback,
                                "That stealth server is no longer saved.");
                        return;
                    }
                    String link = links.get(index);
                    StealthLink.Info info = StealthLink.parse(link);
                    if (info == null) {
                        failConnect(callback,
                                "That stealth link is not valid.");
                        return;
                    }
                    List<String> dns = new ArrayList<String>();
                    dns.add("1.1.1.1");
                    if (new Store(activity).adBlock()) {
                        dns.add("94.140.14.14");
                    } else {
                        dns.add("8.8.8.8");
                    }
                    String config = StealthLink.buildConfig(link, dns);
                    if (config == null) {
                        failConnect(callback,
                                "Could not build the stealth config.");
                        return;
                    }
                    final int generation = connectGeneration;
                    String baseline = probeExitIp(false);
                    log("xray trying " + info.scheme + " " + info.host
                            + ":" + info.port + " " + info.displayName()
                            + " baseline=" + baseline);
                    XrayVpnService.lastError = "";
                    Intent start = new Intent(activity, XrayVpnService.class);
                    start.setAction(XrayVpnService.ACTION_START);
                    start.putExtra(XrayVpnService.EXTRA_CONFIG, config);
                    start.putExtra(XrayVpnService.EXTRA_NAME,
                            info.displayName());
                    start.putExtra(XrayVpnService.EXTRA_SERVER,
                            info.host + ":" + info.port);
                    if (Build.VERSION.SDK_INT >= 26) {
                        activity.startForegroundService(start);
                    } else {
                        activity.startService(start);
                    }
                    setStage("Connecting… " + info.displayName());
                    long deadline = System.currentTimeMillis() + 20000;
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(700);
                        if (XrayVpnService.lastError.length() > 0
                                && !XrayVpnService.running) {
                            break;
                        }
                        if (XrayVpnService.running) {
                            String ip = probeExitIp(false);
                            if (generation != connectGeneration) {
                                Intent stopIntent = new Intent(activity,
                                        XrayVpnService.class);
                                stopIntent.setAction(
                                        XrayVpnService.ACTION_STOP);
                                activity.startService(stopIntent);
                                return;
                            }
                            if (ip != null && (baseline == null
                                    || !ip.equals(baseline))) {
                                setStage("Checking speed… "
                                        + info.displayName());
                                measureTunnelPing();
                                measureThroughputMbps();
                                exitIp = ip;
                                activeProtocol = PROTOCOL_XRAY;
                                serverLabel = info.displayName();
                                connected = true;
                                connecting = false;
                                notifyVpn(activity, true);
                                log("xray verified exitIp=" + ip
                                        + " country=" + exitCountryCode);
                                stageText = "";
                                callback.onResult(true, "VPN connected — "
                                        + info.displayName()
                                        + " exit IP " + exitIp
                                        + (speedText().length() > 0
                                                ? " • " + speedText()
                                                : ""));
                                return;
                            }
                            log("xray running but exit not verified yet ip="
                                    + ip + " baseline=" + baseline);
                        }
                    }
                    String reason = XrayVpnService.lastError.length() > 0
                            ? XrayVpnService.lastError
                            : "exit IP did not verify";
                    log("xray attempt failed: " + reason);
                    Intent stop = new Intent(activity, XrayVpnService.class);
                    stop.setAction(XrayVpnService.ACTION_STOP);
                    activity.startService(stop);
                    failConnect(callback, "Stealth server did not connect ("
                            + reason + "). Check the link/server.");
                } catch (Exception e) {
                    log("xray connect failed " + e);
                    failConnect(callback, "VPN failed: " + e.getMessage());
                }
            }
        }, "glide-vpn-xray").start();
    }

    private static void failConnect(Callback callback, String message) {
        stageText = "";
        connecting = false;
        connected = false;
        activeProtocol = "";
        serverLabel = "";
        exitIp = "";
        exitCountryCode = "";
        lastError = message;
        callback.onResult(false, message);
    }

    // --------------------------------------------------------- exit IP

    /**
     * Exit IP through whatever tunnel is up. Fast (3.5 s caps) with
     * a fallback probe, because a single slow/blocked trace endpoint
     * used to make a working tunnel look dead and get disconnected.
     * With requireWarp, only counts when warp=on/plus.
     */
    private static String probeExitIp(boolean requireWarp) {
        String ip = probeTrace();
        if (ip != null) {
            if (requireWarp && !lastProbeWarp) return null;
            return ip;
        }
        if (requireWarp) return null; // fallback cannot prove WARP
        return probeIpify();
    }

    private static String probeTrace() {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "https://www.cloudflare.com/cdn-cgi/trace").openConnection();
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("User-Agent", "GlideBrowser");
            String body = readAll(conn.getInputStream());
            conn.disconnect();
            String ip = "";
            String loc = "";
            boolean warp = false;
            for (String line : body.split("\n")) {
                if (line.startsWith("ip=")) ip = line.substring(3).trim();
                if (line.startsWith("loc=")) loc = line.substring(4).trim();
                if (line.startsWith("warp=on")
                        || line.startsWith("warp=plus")) warp = true;
            }
            lastProbeWarp = warp;
            log("probe ip=" + ip + " loc=" + loc + " warp=" + warp);
            if (ip.length() == 0) return null;
            if (loc.length() == 2) exitCountryCode = loc.toUpperCase();
            return ip;
        } catch (Exception e) {
            log("probe trace error " + e.getMessage());
            return null;
        }
    }

    private static String probeIpify() {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "https://api.ipify.org").openConnection();
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("User-Agent", "GlideBrowser");
            String ip = readAll(conn.getInputStream()).trim();
            conn.disconnect();
            log("probe ipify ip=" + ip);
            return ip.length() > 0 && ip.length() < 64 ? ip : null;
        } catch (Exception e) {
            log("probe ipify error " + e.getMessage());
            return null;
        }
    }

    /** Real ping through the tunnel (TCP to 1.1.1.1:443). */
    private static long measureTunnelPing() {
        long ms = measureTcp("1.1.1.1", 443);
        if (ms >= 0) pingMs = ms;
        log("tunnel ping=" + ms + " ms");
        return ms;
    }

    /**
     * Throughput probe through the tunnel: up to 192 KB from
     * Cloudflare's speed endpoint, 6 s cap, partial reads count.
     * Returns Mbps or -1 when the probe itself could not run
     * (never treated as "slow" — only a measured crawl is).
     */
    private static double measureThroughputMbps() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(
                    "https://speed.cloudflare.com/__down?bytes=196608")
                    .openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "GlideBrowser");
            long start = System.currentTimeMillis();
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (System.currentTimeMillis() - start > 6000) break;
            }
            in.close();
            long elapsed = Math.max(1, System.currentTimeMillis() - start);
            if (total < 8192) {
                log("throughput probe too little data bytes=" + total);
                return -1;
            }
            double mbps = total * 8.0 / elapsed / 1000.0;
            speedMbps = mbps;
            log("throughput " + total + " bytes in " + elapsed
                    + " ms = " + String.format(Locale.US, "%.2f", mbps)
                    + " Mbps");
            return mbps;
        } catch (Exception e) {
            log("throughput probe error " + e.getMessage());
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Measured crawl threshold: below this, auto-switch server. */
    private static boolean isSlow(double mbps) {
        return mbps >= 0 && mbps < 1.0;
    }

    private static String buildConfig(Context ctx, String[] parts, String endpoint) {
        boolean adBlockDns = new Store(ctx).adBlock();
        String dns = adBlockDns ? "1.1.1.1, 94.140.14.14"
                : "1.1.1.1, 1.0.0.1";
        String addresses = parts[2].length() == 0
                ? parts[1] : parts[1] + ", " + parts[2];
        return "[Interface]\n"
                + "PrivateKey = " + parts[0] + "\n"
                + "Address = " + addresses + "\n"
                + "DNS = " + dns + "\n"
                + "MTU = 1280\n\n"
                + "[Peer]\n"
                + "PublicKey = " + parts[3] + "\n"
                + "AllowedIPs = 0.0.0.0/0, ::/0\n"
                + "Endpoint = " + endpoint + "\n"
                + "PersistentKeepalive = 25\n";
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
                .setContentText(protocolLabel(activeProtocol) + " • exit IP " + exitIp)
                .setOngoing(true)
                .setContentIntent(openIntent)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        "Disconnect", offIntent);
        nm.notify(43, builder.build());
    }


    private static String ensureWarpIdentity(Context ctx) throws Exception {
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
            log("registering WARP identity");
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
            log("registration HTTP " + code);
            if (code != 200) {
                throw new Exception("WARP registration failed (HTTP " + code + "): "
                        + response.substring(0, Math.min(200, response.length())));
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
            if (!addr.contains("/")) addr = addr + "/32";
            addr6 = addresses.optString("v6", "");
            if (addr6.length() == 0) addr6 = null;
            else if (!addr6.contains("/")) addr6 = addr6 + "/128";
            SharedPreferences.Editor editor = prefs.edit();
            editor.putString("warp_priv", priv);
            editor.putString("warp_addr", addr);
            editor.putString("warp_peer", peer);
            editor.putString("warp_endpoint", endpoint);
            if (addr6 != null) editor.putString("warp_addr6", addr6);
            editor.apply();
        }
        log("identity ready addr=" + addr + " endpoint=" + endpoint);
        return priv + "\n" + addr + "\n" + (addr6 == null ? "" : addr6)
                + "\n" + peer + "\n" + endpoint;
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
