package io.github.shivytyahoo.glidebrowser.vpn;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * VPNGate country servers for GlideBrowser, following the IP Chakra
 * method: a community mirror publishes a ~1 KB change index
 * (pool/latest.json, carrying the SHA-256 of the ~7 MB pool index)
 * and the pool index itself (pool/servers.json). The small file is
 * polled and the big one downloaded only when its hash moved.
 * Individual OpenVPN configs are fetched on demand per server and
 * verified against the published byte count and SHA-256 before use.
 * When the mirror is unreachable, the official VPNGate API CSV is
 * the fallback source. The compact pool is cached on disk so the
 * country list opens instantly and works offline from cache.
 */
public final class PoolClient {

    public interface Logger {
        void log(String line);
    }

    public static final class Server {
        public String ip = "";
        public String hostname = "";
        public int port;              // 0 when the index does not carry it (UDP)
        public boolean udp;
        public String country = "";
        public String countryCode = "";
        public int pingMs = -1;
        public int mbps;
        public int sessions;
        public boolean present;       // in the latest VPNGate source list
        public String configPath = "";
        public String configSha = "";
        public int configBytes;
        public String inlineConfig;   // CSV fallback carries the config itself

        public String id() {
            return "pool-" + ip + "-" + (port > 0 ? port : "x")
                    + "-" + (udp ? "udp" : "tcp");
        }

        public String label() {
            return country + " " + (hostname.length() > 0 ? hostname : ip);
        }
    }

    public static final class Country {
        public String name = "";
        public String code = "";
        public final List<Server> servers = new ArrayList<Server>();

        public Server best() {
            return servers.isEmpty() ? null : servers.get(0);
        }
    }

    private static final String CDN_BASE =
            "https://cdn.jsdelivr.net/gh/GeorgeXie2333/vpngate-list-mirror@latest";
    private static final String LATEST_URL = CDN_BASE + "/pool/latest.json";
    private static final String SERVERS_URL = CDN_BASE + "/pool/servers.json";
    private static final String CSV_URL = "http://www.vpngate.net/api/iphone/";
    private static final long STALE_MS = 6L * 3600L * 1000L;

    private final File cacheFile;
    private final File metaFile;
    private final Logger logger;
    private final Map<String, String> configCache =
            new LinkedHashMap<String, String>();

    public volatile List<Server> servers = new ArrayList<Server>();
    public volatile String source = "none"; // remote | cache | csv | none
    public volatile String error = "";

    public PoolClient(File dir, Logger logger) {
        if (!dir.exists()) dir.mkdirs();
        this.cacheFile = new File(dir, "vpn-pool.json");
        this.metaFile = new File(dir, "vpn-pool.meta");
        this.logger = logger;
    }

    private void log(String line) {
        if (logger != null) logger.log(line);
    }

    /** Load cached pool instantly, then refresh when stale/forced. */
    public synchronized void load(boolean forceRefresh) {
        if (servers.isEmpty()) {
            List<Server> cached = readCache();
            if (!cached.isEmpty()) {
                servers = cached;
                source = "cache";
                log("pool cache loaded servers=" + cached.size());
            }
        }
        long lastPoll = metaLong("poll");
        boolean stale = System.currentTimeMillis() - lastPoll > STALE_MS;
        if (!forceRefresh && !stale && !servers.isEmpty()) return;
        String marker = pollMarker();
        if (marker != null) {
            writeMeta("poll", String.valueOf(System.currentTimeMillis()));
            String stored = metaString("marker");
            if (!marker.equals(stored) || servers.isEmpty()) {
                if (downloadPool(marker)) return;
            } else {
                log("pool unchanged (marker match), keeping cache");
                return;
            }
        }
        if (servers.isEmpty()) {
            // Mirror unreachable and nothing cached: official CSV.
            if (downloadCsv()) return;
            error = "The server list could not be loaded. "
                    + "Check the internet and tap Refresh.";
        }
    }

    private String pollMarker() {
        try {
            String body = fetchText(LATEST_URL, 20000);
            JSONObject json = new JSONObject(body);
            JSONObject files = json.optJSONObject("files");
            if (files == null) return null;
            JSONObject entry = files.optJSONObject("pool/servers.json");
            if (entry == null) return null;
            String sha = entry.optString("sha256", "");
            return sha.length() > 0 ? sha : null;
        } catch (Exception e) {
            log("pool latest.json poll failed: " + e.getMessage());
            return null;
        }
    }

    private boolean downloadPool(String marker) {
        try {
            log("downloading pool index…");
            String body = fetchText(SERVERS_URL, 120000);
            List<Server> parsed = parsePoolIndex(body);
            if (parsed.isEmpty()) {
                log("pool index parsed empty, keeping cache");
                return false;
            }
            servers = parsed;
            source = "remote";
            error = "";
            writeCache(parsed);
            writeMeta("marker", marker);
            log("pool downloaded servers=" + parsed.size());
            return true;
        } catch (Exception e) {
            log("pool download failed: " + e.getMessage());
            return false;
        }
    }

    private boolean downloadCsv() {
        try {
            log("downloading VPNGate CSV fallback…");
            String body = fetchText(CSV_URL, 60000);
            List<Server> parsed = parseCsv(body);
            if (parsed.isEmpty()) return false;
            servers = parsed;
            source = "csv";
            error = "";
            writeCache(parsed);
            log("VPNGate CSV servers=" + parsed.size());
            return true;
        } catch (Exception e) {
            log("VPNGate CSV failed: " + e.getMessage());
            return false;
        }
    }

    /** Compact pool entries from the mirror index document. */
    public static List<Server> parsePoolIndex(String body) throws Exception {
        JSONObject json = new JSONObject(body);
        JSONArray raw = json.optJSONArray("servers");
        List<Server> out = new ArrayList<Server>();
        if (raw == null) return out;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject entry = raw.optJSONObject(i);
            if (entry == null) continue;
            String ip = entry.optString("ip", "");
            JSONObject config = entry.optJSONObject("config");
            String cfgPath = config == null ? "" : config.optString("path", "");
            String country = entry.optString("country_name", "");
            if (ip.length() == 0 || cfgPath.length() == 0
                    || country.length() == 0) continue;
            Server server = new Server();
            server.ip = ip;
            server.hostname = entry.optString("hostname", "");
            JSONArray targets = entry.optJSONArray("probe_targets");
            if (targets != null && targets.length() > 0) {
                JSONObject first = targets.optJSONObject(0);
                if (first != null) server.port = first.optInt("port", 0);
            }
            server.udp = "udp".equals(entry.optString("probe_reason", ""));
            server.country = country;
            server.countryCode = entry.optString("country_code", "").toUpperCase();
            server.pingMs = entry.has("ping_ms") && !entry.isNull("ping_ms")
                    ? entry.optInt("ping_ms", -1) : -1;
            server.mbps = (int) (entry.optLong("speed_bps", 0) / 1000000L);
            server.sessions = entry.optInt("num_vpn_sessions", 0);
            server.present = entry.optBoolean("present_in_latest_source", false);
            server.configPath = cfgPath;
            server.configSha = entry.optString("openvpn_config_sha256", "");
            server.configBytes = entry.optInt("openvpn_config_bytes", 0);
            out.add(server);
        }
        return out;
    }

    /** Official VPNGate API CSV (base64 config in the last column). */
    public static List<Server> parseCsv(String body) {
        List<Server> out = new ArrayList<Server>();
        for (String line : body.split("\n")) {
            if (line.length() == 0 || line.startsWith("*")
                    || line.startsWith("#")) continue;
            String[] cols = line.split(",", -1);
            if (cols.length < 15) continue;
            try {
                String config = new String(
                        StealthLink.base64Decode(cols[14].trim()), "UTF-8");
                if (!config.contains("<ca>")) continue;
                Server server = new Server();
                server.hostname = cols[0].trim();
                server.ip = cols[1].trim();
                server.pingMs = parseInt(cols[3], -1);
                server.mbps = (int) (parseLong(cols[4], 0) / 1000000L);
                server.country = cols[5].trim();
                server.countryCode = cols[6].trim().toUpperCase();
                server.sessions = parseInt(cols[7], 0);
                server.present = true;
                server.inlineConfig = config;
                server.port = remotePort(config);
                server.udp = config.contains("proto udp");
                out.add(server);
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static int remotePort(String config) {
        for (String line : config.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("remote ")) {
                String[] parts = trimmed.split("\\s+");
                if (parts.length >= 3) return parseInt(parts[2], 0);
            }
        }
        return 0;
    }

    /**
     * One server's OpenVPN config, fetched on demand and verified
     * against the published byte count and SHA-256 before trusting it.
     */
    public String fetchConfig(Server server) throws Exception {
        if (server.inlineConfig != null) return server.inlineConfig;
        if (server.configPath.length() == 0) {
            throw new Exception("This server has no config.");
        }
        String cached = configCache.get(server.configPath);
        if (cached != null) return cached;
        String body = fetchText(CDN_BASE + "/" + server.configPath, 12000);
        JSONObject wrapper = new JSONObject(body);
        String b64 = wrapper.optString("openvpn_config_base64", "");
        if (b64.length() == 0) throw new Exception("The server config is empty.");
        byte[] bytes = StealthLink.base64Decode(b64);
        int expectedBytes = wrapper.optInt("openvpn_config_bytes",
                server.configBytes);
        if (expectedBytes > 0 && bytes.length != expectedBytes) {
            throw new Exception("The server config failed verification.");
        }
        String expectedSha = server.configSha.length() > 0
                ? server.configSha
                : wrapper.optString("openvpn_config_sha256", "");
        if (expectedSha.length() > 0
                && !sha256Hex(bytes).equalsIgnoreCase(expectedSha)) {
            throw new Exception("The server config failed verification.");
        }
        String config = new String(bytes, "UTF-8");
        if (!config.contains("<ca>")) {
            throw new Exception("The server config is invalid.");
        }
        if (configCache.size() >= 64) configCache.clear();
        configCache.put(server.configPath, config);
        return config;
    }

    /** Servers grouped by country, best server first in each group. */
    public List<Country> countries() {
        Map<String, Country> byCode = new LinkedHashMap<String, Country>();
        for (Server server : servers) {
            String key = server.countryCode.length() > 0
                    ? server.countryCode : server.country;
            Country country = byCode.get(key);
            if (country == null) {
                country = new Country();
                country.name = server.country;
                country.code = server.countryCode;
                byCode.put(key, country);
            }
            country.servers.add(server);
        }
        List<Country> out = new ArrayList<Country>(byCode.values());
        for (Country country : out) {
            Collections.sort(country.servers, SERVER_ORDER);
        }
        Collections.sort(out, new Comparator<Country>() {
            @Override public int compare(Country a, Country b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    /**
     * Speed score, lower is faster. Measured ping (from this device)
     * dominates when present; listed ping is only a hint. UDP beats
     * TCP (TCP-over-TCP stalls badly on lossy links), advertised
     * throughput and fewest competing sessions break ties. This is
     * what stops "Fastest"/country picks landing on a maha-slow
     * relay just because its listed ping looked small.
     */
    public static double scoreServer(Server s, long measuredMs) {
        double ping = measuredMs >= 0 ? measuredMs
                : (s.pingMs > 2 ? s.pingMs : 300);
        double score = ping;
        if (!s.udp) score += 70;                 // TCP-over-TCP penalty
        score -= Math.min(s.mbps, 200) * 0.6;    // throughput bonus
        score += Math.min(s.sessions, 200) * 0.5;
        if (!s.present) score += 500;            // stale listing
        if (s.mbps > 0 && s.mbps < 5) score += 150; // known-slow relay
        return score;
    }

    /** Best-first ordering by speed score (listed data only). */
    public static final Comparator<Server> SERVER_ORDER =
            new Comparator<Server>() {
                @Override public int compare(Server a, Server b) {
                    return Double.compare(scoreServer(a, -1),
                            scoreServer(b, -1));
                }
            };

    /**
     * Make a VPNGate config fast and quick to fail: drop compression
     * (comp-lzo stalls + VORACLE), clamp MTU/MSS so big packets do
     * not fragment inside the tunnel, ignore the relay's pushed DNS
     * (often slow/dead — a top cause of "connected but websites
     * crawl") and pin fast resolvers, and fail over in seconds
     * instead of OpenVPN's long default retries.
     */
    public static String sanitizeOpenVpnConfig(String config) {
        if (config == null) return "";
        StringBuilder out = new StringBuilder();
        for (String line : config.split("\n")) {
            String trimmed = line.trim();
            String lower = trimmed.toLowerCase();
            if (lower.startsWith("comp-lzo")
                    || lower.startsWith("compress")
                    || lower.startsWith("fragment")
                    || lower.startsWith("mssfix")
                    || lower.startsWith("tun-mtu")
                    || lower.startsWith("link-mtu")
                    || lower.startsWith("sndbuf")
                    || lower.startsWith("rcvbuf")
                    || lower.startsWith("dhcp-option dns")
                    || lower.startsWith("dhcp-option domain")
                    || lower.startsWith("connect-retry")
                    || lower.startsWith("resolv-retry")
                    || lower.startsWith("pull-filter")) {
                continue;
            }
            out.append(line).append('\n');
        }
        out.append("tun-mtu 1400\n");
        out.append("mssfix 1360\n");
        out.append("sndbuf 0\n");
        out.append("rcvbuf 0\n");
        out.append("pull-filter ignore \"dhcp-option DNS\"\n");
        out.append("pull-filter ignore \"dhcp-option DOMAIN\"\n");
        out.append("dhcp-option DNS 1.1.1.1\n");
        out.append("dhcp-option DNS 8.8.8.8\n");
        out.append("connect-retry 1 2\n");
        out.append("resolv-retry 0\n");
        return out.toString();
    }

    /** Flag emoji from an ISO country code (regional indicators). */
    public static String flagFor(String countryCode) {
        if (countryCode == null || countryCode.length() != 2) return "🌐";
        String code = countryCode.toUpperCase();
        char first = code.charAt(0);
        char second = code.charAt(1);
        if (first < 'A' || first > 'Z' || second < 'A' || second > 'Z') {
            return "🌐";
        }
        return new String(Character.toChars(0x1F1E6 + (first - 'A')))
                + new String(Character.toChars(0x1F1E6 + (second - 'A')));
    }

    // ------------------------------------------------------------ cache

    private void writeCache(List<Server> list) {
        try {
            JSONArray array = new JSONArray();
            for (Server s : list) {
                JSONObject o = new JSONObject();
                o.put("ip", s.ip);
                o.put("h", s.hostname);
                o.put("p", s.port);
                o.put("u", s.udp ? 1 : 0);
                o.put("c", s.country);
                o.put("cc", s.countryCode);
                o.put("ping", s.pingMs);
                o.put("mbps", s.mbps);
                o.put("sess", s.sessions);
                o.put("present", s.present ? 1 : 0);
                o.put("cfg", s.configPath);
                o.put("sha", s.configSha);
                o.put("bytes", s.configBytes);
                if (s.inlineConfig != null) o.put("inline", s.inlineConfig);
                array.put(o);
            }
            writeFile(cacheFile, array.toString());
        } catch (Exception e) {
            log("pool cache write failed: " + e.getMessage());
        }
    }

    private List<Server> readCache() {
        List<Server> out = new ArrayList<Server>();
        try {
            if (!cacheFile.exists()) return out;
            JSONArray array = new JSONArray(readFile(cacheFile));
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                Server s = new Server();
                s.ip = o.optString("ip", "");
                s.hostname = o.optString("h", "");
                s.port = o.optInt("p", 0);
                s.udp = o.optInt("u", 0) == 1;
                s.country = o.optString("c", "");
                s.countryCode = o.optString("cc", "");
                s.pingMs = o.optInt("ping", -1);
                s.mbps = o.optInt("mbps", 0);
                s.sessions = o.optInt("sess", 0);
                s.present = o.optInt("present", 0) == 1;
                s.configPath = o.optString("cfg", "");
                s.configSha = o.optString("sha", "");
                s.configBytes = o.optInt("bytes", 0);
                if (o.has("inline")) s.inlineConfig = o.optString("inline", null);
                if (s.ip.length() > 0 && s.country.length() > 0) out.add(s);
            }
        } catch (Exception e) {
            log("pool cache read failed: " + e.getMessage());
        }
        return out;
    }

    private String metaString(String key) {
        try {
            if (!metaFile.exists()) return "";
            for (String line : readFile(metaFile).split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0 && line.substring(0, eq).equals(key)) {
                    return line.substring(eq + 1).trim();
                }
            }
        } catch (Exception ignored) { }
        return "";
    }

    private long metaLong(String key) {
        return parseLong(metaString(key), 0);
    }

    private void writeMeta(String key, String value) {
        try {
            Map<String, String> all = new LinkedHashMap<String, String>();
            if (metaFile.exists()) {
                for (String line : readFile(metaFile).split("\n")) {
                    int eq = line.indexOf('=');
                    if (eq > 0) all.put(line.substring(0, eq),
                            line.substring(eq + 1).trim());
                }
            }
            all.put(key, value);
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : all.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue())
                        .append('\n');
            }
            writeFile(metaFile, sb.toString());
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------ http

    static String fetchText(String url, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(Math.min(timeoutMs, 20000));
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", "GlideBrowser");
        try {
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            String body = readStream(in);
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " for " + url);
            }
            return body;
        } finally {
            conn.disconnect();
        }
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), "UTF-8");
    }

    private static String readFile(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static void writeFile(File file, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : hash) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
