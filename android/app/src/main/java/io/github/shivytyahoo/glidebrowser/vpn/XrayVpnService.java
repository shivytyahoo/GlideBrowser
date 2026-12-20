package io.github.shivytyahoo.glidebrowser.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import io.github.shivytyahoo.glidebrowser.MainActivity;
import io.github.shivytyahoo.glidebrowser.Store;
import io.github.shivytyahoo.glidebrowser.VpnController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

import libv2ray.CoreCallbackHandler;
import libv2ray.CoreController;
import libv2ray.Libv2ray;
import libv2ray.V2RayProtector;

/**
 * Stealth VPN service: establishes the system TUN interface and hands
 * its file descriptor to the Xray core (AndroidLibXrayLite), whose
 * built-in TUN inbound consumes it directly — the same method IP
 * Chakra's plugin uses. Outbound core sockets are protected through
 * VpnService.protect so they never loop back into the tunnel, while
 * GlideBrowser's own traffic stays inside the VPN like every app.
 */
public final class XrayVpnService extends VpnService {
    public static final String ACTION_START =
            "io.github.shivytyahoo.glidebrowser.XRAY_START";
    public static final String ACTION_STOP =
            "io.github.shivytyahoo.glidebrowser.XRAY_STOP";
    public static final String EXTRA_CONFIG = "config";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_SERVER = "server";

    // 1400, not 1500: TUN packets ride inside TLS/WS, so a
    // 1500 MTU fragments and websites crawl.
    private static final int VPN_MTU = 1400;
    private static final int NOTIFICATION_ID = 44;

    public static volatile boolean running;
    public static volatile String lastError = "";

    private ParcelFileDescriptor tunInterface;
    private CoreController coreController;
    private boolean coreInitialized;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopCore();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) return START_NOT_STICKY;

        String config = intent.getStringExtra(EXTRA_CONFIG);
        String name = intent.getStringExtra(EXTRA_NAME);
        String server = intent.getStringExtra(EXTRA_SERVER);
        if (config == null) {
            lastError = "No stealth config was provided.";
            VpnController.log("xray start failed: no config");
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            stopCore();
            startForeground(NOTIFICATION_ID,
                    buildNotification(name == null ? "Stealth VPN" : name));
            if (!establishTun(name)) {
                lastError = "VPN permission was not granted.";
                VpnController.log("xray TUN establish failed (no consent)");
                stopSelf();
                return START_NOT_STICKY;
            }
            initCore();
            if (server != null && server.length() > 0) {
                try {
                    Libv2ray.setProtectorServer(server, false);
                } catch (Throwable ignored) { }
            }
            String fullConfig = ensureTunInbound(config);
            VpnController.log("xray starting core tunFd="
                    + tunInterface.getFd() + " server=" + server);
            coreController.startLoop(fullConfig, tunInterface.getFd());
            running = coreController.getIsRunning();
            VpnController.log("xray core running=" + running
                    + " version=" + safeVersion());
            if (!running) {
                lastError = "The stealth core did not start.";
                stopCore();
                stopSelf();
            }
        } catch (Throwable e) {
            lastError = "Stealth core failed: " + e.getMessage();
            VpnController.log("xray start failed: " + e);
            running = false;
            stopCore();
            stopSelf();
        }
        return START_STICKY;
    }

    private String safeVersion() {
        try {
            return Libv2ray.checkVersionX();
        } catch (Throwable e) {
            return "?";
        }
    }

    private void initCore() {
        if (coreInitialized && coreController != null) return;
        File assets = new File(getFilesDir(), "xray-assets");
        if (!assets.exists()) assets.mkdirs();
        Libv2ray.initCoreEnv(assets.getAbsolutePath(), "");
        Libv2ray.useProtector(new V2RayProtector() {
            @Override public boolean protect(long fd) {
                return XrayVpnService.this.protect((int) fd);
            }
        });
        coreController = Libv2ray.newCoreController(new CoreCallbackHandler() {
            @Override public long onEmitStatus(long code, String message) {
                VpnController.log("xray status " + code + ": " + message);
                return 0;
            }

            @Override public long shutdown() {
                VpnController.log("xray core asked to shut down");
                running = false;
                stopCore();
                stopSelf();
                return 0;
            }

            @Override public long startup() {
                return 0;
            }
        });
        coreInitialized = true;
    }

    private boolean establishTun(String name) {
        if (prepare(this) != null) return false;
        Builder builder = new Builder();
        builder.setSession(name == null || name.length() == 0
                ? "IP Chakra Stealth" : name);
        builder.setMtu(VPN_MTU);
        builder.addAddress("26.26.26.1", 30);
        builder.addRoute("0.0.0.0", 0);
        try {
            // Sinkhole IPv6 so apps cannot bypass over a broken
            // dual-stack route; the core path is IPv4.
            builder.addAddress("fd00:1:fd00:1:fd00:1:fd00:1", 126);
            builder.addRoute("::", 0);
        } catch (Exception e) {
            VpnController.log("xray IPv6 sinkhole unsupported: " + e);
        }
        boolean adBlockDns = new Store(this).adBlock();
        if (adBlockDns) {
            // Fast resolver first; ad-blocking DNS second (in-app
            // AdShield does the real blocking, DNS must not crawl).
            builder.addDnsServer("1.1.1.1");
            builder.addDnsServer("94.140.14.14");
        } else {
            builder.addDnsServer("1.1.1.1");
            builder.addDnsServer("8.8.8.8");
        }
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
        try {
            if (tunInterface != null) tunInterface.close();
        } catch (Exception ignored) { }
        tunInterface = builder.establish();
        return tunInterface != null;
    }

    /** Inject the Xray TUN inbound the core needs for the VpnService FD. */
    static String ensureTunInbound(String config) {
        try {
            JSONObject json = new JSONObject(config);
            JSONArray inbounds = json.optJSONArray("inbounds");
            if (inbounds == null) {
                inbounds = new JSONArray();
                json.put("inbounds", inbounds);
            }
            boolean hasTun = false;
            for (int i = 0; i < inbounds.length(); i++) {
                JSONObject inbound = inbounds.optJSONObject(i);
                if (inbound != null && "tun".equalsIgnoreCase(
                        inbound.optString("protocol", ""))) {
                    hasTun = true;
                    break;
                }
            }
            if (!hasTun) {
                JSONObject tun = new JSONObject();
                tun.put("tag", "tun");
                tun.put("protocol", "tun");
                tun.put("settings", new JSONObject()
                        .put("name", "xray0")
                        .put("MTU", VPN_MTU)
                        .put("userLevel", 8));
                tun.put("sniffing", new JSONObject()
                        .put("enabled", true)
                        .put("destOverride", new JSONArray()
                                .put("http").put("tls")));
                inbounds.put(tun);
            }
            JSONObject dns = json.optJSONObject("dns");
            if (dns == null) {
                dns = new JSONObject();
                json.put("dns", dns);
            }
            if (!dns.has("queryStrategy")) dns.put("queryStrategy", "UseIPv4");
            if (!dns.has("servers")) {
                dns.put("servers", new JSONArray().put("1.1.1.1").put("8.8.8.8"));
            }
            return json.toString();
        } catch (Exception e) {
            VpnController.log("xray TUN inbound inject failed: " + e);
            return config;
        }
    }

    private void stopCore() {
        running = false;
        try {
            if (coreController != null && coreController.getIsRunning()) {
                coreController.stopLoop();
            }
        } catch (Throwable e) {
            VpnController.log("xray stopLoop failed: " + e);
        }
        try {
            stopForeground(true);
        } catch (Exception ignored) { }
        try {
            if (tunInterface != null) {
                tunInterface.close();
                tunInterface = null;
            }
        } catch (Exception ignored) { }
    }

    @Override
    public void onRevoke() {
        VpnController.log("xray VPN revoked by system");
        VpnController.onExternalDisconnect("xray");
        stopCore();
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopCore();
        super.onDestroy();
    }

    private Notification buildNotification(String name) {
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(
                    "vpn", "VPN", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openIntent = PendingIntent.getActivity(this, 20, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Intent off = new Intent(this, MainActivity.class);
        off.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        off.putExtra("glide_action", "vpn_disconnect");
        PendingIntent offIntent = PendingIntent.getActivity(this, 21, off,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "vpn")
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("IP Chakra VPN connected")
                .setContentText("Stealth • " + name)
                .setOngoing(true)
                .setContentIntent(openIntent)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        "Disconnect", offIntent)
                .build();
    }
}
