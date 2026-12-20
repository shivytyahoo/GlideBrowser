package io.github.shivytyahoo.glidebrowser.vpn;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stealth (Xray) share-link parsing and config generation, hand-written
 * for GlideBrowser following the same method IP Chakra uses: parse
 * vless://, trojan://, ss://, vmess:// and hysteria2:// / hy2:// links
 * into a complete Xray JSON configuration (socks inbound for the core,
 * proxy/direct/blackhole outbounds, DNS and routing). The VPN service
 * injects the TUN inbound and hands the config to the Xray core.
 *
 * Pure Java (no Android APIs) so it can be unit-tested on a desktop JVM.
 */
public final class StealthLink {

    public static final class Info {
        public String scheme = "";
        public String host = "";
        public int port = 443;
        public String remark = "";
        /** Reality | Hysteria2 | TLS | Shadowsocks | VMess */
        public String tier = "";
        public String user = "";        // uuid / password / auth
        public String method = "";      // shadowsocks / vmess security
        public final Map<String, String> params = new LinkedHashMap<String, String>();

        public String displayName() {
            if (remark != null && remark.trim().length() > 0) return remark.trim();
            return scheme + " " + host + ":" + port;
        }
    }

    private StealthLink() { }

    public static boolean isSupported(String link) {
        return parse(link) != null;
    }

    public static Info parse(String link) {
        if (link == null) return null;
        String trimmed = link.trim();
        int schemeEnd = trimmed.indexOf("://");
        if (schemeEnd <= 0) return null;
        String scheme = trimmed.substring(0, schemeEnd).toLowerCase();
        try {
            if ("ss".equals(scheme)) return parseShadowsocks(trimmed);
            if ("vless".equals(scheme) || "trojan".equals(scheme)) {
                return parseUriLink(trimmed, scheme);
            }
            if ("vmess".equals(scheme)) return parseVmess(trimmed);
            if ("hysteria2".equals(scheme) || "hy2".equals(scheme)) {
                return parseHysteria2(trimmed);
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    // ------------------------------------------------------------ ss

    private static Info parseShadowsocks(String link) {
        String rest = link.substring(link.indexOf("://") + 3);
        String remark = "";
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            remark = decode(rest.substring(hash + 1));
            rest = rest.substring(0, hash);
        }
        int query = rest.indexOf('?');
        Map<String, String> params = new LinkedHashMap<String, String>();
        if (query >= 0) {
            params = parseQuery(rest.substring(query + 1));
            rest = rest.substring(0, query);
        }
        if (rest.endsWith("/")) rest = rest.substring(0, rest.length() - 1);
        if (rest.length() == 0) return null;

        String userInfo;
        String hostPort;
        int at = rest.lastIndexOf('@');
        if (at < 0) {
            String decoded = decodeBase64Text(rest);
            if (decoded == null) return null;
            int innerAt = decoded.lastIndexOf('@');
            if (innerAt <= 0) return null;
            userInfo = decoded.substring(0, innerAt);
            hostPort = decoded.substring(innerAt + 1);
        } else {
            userInfo = rest.substring(0, at);
            hostPort = rest.substring(at + 1);
        }
        String methodPass = decode(userInfo);
        if (!methodPass.contains(":")) {
            String decoded = decodeBase64Text(userInfo);
            if (decoded == null || !decoded.contains(":")) return null;
            methodPass = decoded;
        }
        int colon = methodPass.indexOf(':');
        String[] hp = parseHostPort(hostPort);
        if (hp == null) return null;
        Info info = new Info();
        info.scheme = "ss";
        info.tier = "Shadowsocks";
        info.method = methodPass.substring(0, colon);
        info.user = methodPass.substring(colon + 1);
        info.host = hp[0];
        info.port = Integer.parseInt(hp[1]);
        info.remark = remark;
        info.params.putAll(params);
        return info;
    }

    // -------------------------------------------------- vless/trojan

    private static Info parseUriLink(String link, String scheme) {
        String rest = link.substring(link.indexOf("://") + 3);
        String remark = "";
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            remark = decode(rest.substring(hash + 1));
            rest = rest.substring(0, hash);
        }
        Map<String, String> params = new LinkedHashMap<String, String>();
        int query = rest.indexOf('?');
        if (query >= 0) {
            params = parseQuery(rest.substring(query + 1));
            rest = rest.substring(0, query);
        }
        int slash = rest.indexOf('/');
        if (slash >= 0) rest = rest.substring(0, slash);
        int at = rest.lastIndexOf('@');
        if (at <= 0) return null;
        String user = decode(rest.substring(0, at));
        if (user.length() == 0) return null;
        String hostPort = rest.substring(at + 1);
        String host;
        int port = 443;
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close < 0) return null;
            host = hostPort.substring(1, close);
            String tail = hostPort.substring(close + 1);
            if (tail.startsWith(":")) port = parsePort(tail.substring(1), 443);
        } else {
            int colon = hostPort.lastIndexOf(':');
            if (colon > 0) {
                host = hostPort.substring(0, colon);
                port = parsePort(hostPort.substring(colon + 1), 443);
            } else {
                host = hostPort;
            }
        }
        if (host.length() == 0 || port < 1 || port > 65535) return null;
        Info info = new Info();
        info.scheme = scheme;
        info.host = host;
        info.port = port;
        info.user = user;
        info.remark = remark;
        info.params.putAll(params);
        String security = lower(params.get("security"));
        if ("trojan".equals(scheme)) info.tier = "TLS";
        else if ("reality".equals(security)) info.tier = "Reality";
        else info.tier = "TLS";
        return info;
    }

    // ------------------------------------------------------------ vmess

    private static Info parseVmess(String link) {
        String payload = link.substring(link.indexOf("://") + 3);
        int hash = payload.indexOf('#');
        if (hash >= 0) payload = payload.substring(0, hash);
        int query = payload.indexOf('?');
        if (query >= 0) payload = payload.substring(0, query);
        String text = decodeBase64Text(payload);
        if (text == null) return null;
        Map<String, String> fields = parseFlatJson(text);
        String host = trim(fields.get("add"));
        if (host.length() == 0) return null;
        int port = parsePort(fields.get("port"), -1);
        if (port < 1 || port > 65535) return null;
        Info info = new Info();
        info.scheme = "vmess";
        info.host = host;
        info.port = port;
        info.user = trim(fields.get("id"));
        info.remark = trim(fields.get("ps"));
        info.method = trim(fields.get("scy"));
        info.params.putAll(fields);
        String tls = lower(fields.get("tls"));
        info.tier = "tls".equals(tls) ? "TLS" : "VMess";
        return info;
    }

    // ------------------------------------------------------- hysteria2

    private static Info parseHysteria2(String link) {
        String rest = link.substring(link.indexOf("://") + 3);
        String remark = "";
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            remark = decode(rest.substring(hash + 1));
            rest = rest.substring(0, hash);
        }
        Map<String, String> params = new LinkedHashMap<String, String>();
        int query = rest.indexOf('?');
        if (query >= 0) {
            params = parseQuery(rest.substring(query + 1));
            rest = rest.substring(0, query);
        }
        int slash = rest.indexOf('/');
        if (slash >= 0) rest = rest.substring(0, slash);
        int at = rest.lastIndexOf('@');
        if (at <= 0) return null;
        String auth = decode(rest.substring(0, at));
        if (auth.length() == 0) return null;
        String hostPort = rest.substring(at + 1);
        String host;
        String portExpr = null;
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close < 0) return null;
            host = hostPort.substring(1, close);
            String tail = hostPort.substring(close + 1);
            if (tail.startsWith(":")) portExpr = tail.substring(1);
        } else {
            int colon = hostPort.lastIndexOf(':');
            if (colon > 0) {
                host = hostPort.substring(0, colon);
                portExpr = hostPort.substring(colon + 1);
            } else {
                host = hostPort;
            }
        }
        if (host.length() == 0) return null;
        String mport = params.get("mport");
        int port = firstPort(portExpr);
        if (port < 0) port = firstPort(mport);
        if (port < 0) port = 443;
        if (port < 1 || port > 65535) return null;
        Info info = new Info();
        info.scheme = "hysteria2";
        info.tier = "Hysteria2";
        info.host = host;
        info.port = port;
        info.user = auth;
        info.remark = remark;
        info.params.putAll(params);
        if (mport != null && mport.length() > 0) {
            info.params.put("_portHop", mport);
        } else if (portExpr != null
                && (portExpr.contains("-") || portExpr.contains(","))) {
            info.params.put("_portHop", portExpr);
        }
        return info;
    }

    // --------------------------------------------------- config builder

    /**
     * Complete Xray configuration for a link, or null when invalid.
     * DNS servers go into the config's dns block; the VPN service adds
     * the TUN inbound before starting the core.
     */
    public static String buildConfig(String link, List<String> dnsServers) {
        Info info = parse(link);
        if (info == null) return null;
        String outbound;
        if ("hysteria2".equals(info.scheme)) {
            outbound = hysteriaOutbound(info);
        } else if ("ss".equals(info.scheme)) {
            outbound = "{\"tag\":\"proxy\",\"protocol\":\"shadowsocks\","
                    + "\"settings\":{\"servers\":[{\"address\":" + q(info.host)
                    + ",\"port\":" + info.port
                    + ",\"method\":" + q(info.method)
                    + ",\"password\":" + q(info.user)
                    + ",\"level\":8}]},\"streamSettings\":"
                    + streamSettings(info) + ",\"mux\":{\"enabled\":false}}";
        } else if ("trojan".equals(info.scheme)) {
            outbound = "{\"tag\":\"proxy\",\"protocol\":\"trojan\","
                    + "\"settings\":{\"servers\":[{\"address\":" + q(info.host)
                    + ",\"port\":" + info.port
                    + ",\"password\":" + q(info.user)
                    + ",\"level\":8"
                    + (param(info, "flow").length() > 0
                            ? ",\"flow\":" + q(param(info, "flow")) : "")
                    + "}]},\"streamSettings\":" + streamSettings(info)
                    + ",\"mux\":{\"enabled\":false}}";
        } else if ("vless".equals(info.scheme)) {
            outbound = "{\"tag\":\"proxy\",\"protocol\":\"vless\","
                    + "\"settings\":{\"vnext\":[{\"address\":" + q(info.host)
                    + ",\"port\":" + info.port
                    + ",\"users\":[{\"id\":" + q(info.user)
                    + ",\"encryption\":"
                    + q(paramOr(info, "encryption", "none"))
                    + ",\"level\":8"
                    + (param(info, "flow").length() > 0
                            ? ",\"flow\":" + q(param(info, "flow")) : "")
                    + "}]}]},\"streamSettings\":" + streamSettings(info)
                    + ",\"mux\":{\"enabled\":false}}";
        } else { // vmess
            int alterId = parsePort(info.params.get("aid"), 0);
            outbound = "{\"tag\":\"proxy\",\"protocol\":\"vmess\","
                    + "\"settings\":{\"vnext\":[{\"address\":" + q(info.host)
                    + ",\"port\":" + info.port
                    + ",\"users\":[{\"id\":" + q(info.user)
                    + ",\"alterId\":" + alterId
                    + ",\"security\":"
                    + q(info.method.length() > 0 ? info.method : "auto")
                    + ",\"level\":8}]}]},\"streamSettings\":"
                    + streamSettings(info) + ",\"mux\":{\"enabled\":false}}";
        }

        StringBuilder dns = new StringBuilder();
        List<String> servers = dnsServers == null || dnsServers.isEmpty()
                ? defaultDns() : dnsServers;
        for (int i = 0; i < servers.size(); i++) {
            if (i > 0) dns.append(',');
            dns.append(q(servers.get(i)));
        }

        return "{\"log\":{\"access\":\"\",\"error\":\"\","
                + "\"loglevel\":\"error\",\"dnsLog\":false},"
                + "\"inbounds\":[{\"tag\":\"in_proxy\",\"port\":10807,"
                + "\"protocol\":\"socks\",\"listen\":\"127.0.0.1\","
                + "\"settings\":{\"auth\":\"noauth\",\"udp\":true,"
                + "\"userLevel\":8},\"sniffing\":{\"enabled\":false}}],"
                + "\"outbounds\":[" + outbound + ","
                + "{\"tag\":\"direct\",\"protocol\":\"freedom\"},"
                + "{\"tag\":\"blackhole\",\"protocol\":\"blackhole\"}],"
                + "\"dns\":{\"servers\":[" + dns + "],"
                + "\"queryStrategy\":\"UseIPv4\"},"
                + "\"routing\":{\"domainStrategy\":\"AsIs\",\"rules\":["
                + "{\"type\":\"field\",\"port\":\"853\","
                + "\"outboundTag\":\"direct\"}]}}";
    }

    private static List<String> defaultDns() {
        List<String> list = new ArrayList<String>();
        list.add("1.1.1.1");
        list.add("8.8.8.8");
        return list;
    }

    private static String hysteriaOutbound(Info info) {
        String sni = param(info, "sni");
        if (sni.length() == 0) sni = info.host;
        String alpn = param(info, "alpn");
        StringBuilder alpnJson = new StringBuilder("[");
        if (alpn.length() == 0) {
            alpnJson.append("\"h3\"");
        } else {
            String[] parts = alpn.split(",");
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) alpnJson.append(',');
                alpnJson.append(q(parts[i].trim()));
            }
        }
        alpnJson.append(']');
        String pin = param(info, "pinSHA256");
        if (pin.length() == 0) pin = param(info, "pcs");

        StringBuilder stream = new StringBuilder();
        stream.append("{\"network\":\"hysteria\",\"security\":\"tls\",");
        stream.append("\"tlsSettings\":{\"serverName\":").append(q(sni))
                .append(",\"alpn\":").append(alpnJson);
        if (pin.length() > 0) {
            stream.append(",\"pinnedPeerCertSha256\":").append(q(pin));
        }
        stream.append("},\"hysteriaSettings\":{\"version\":2,\"auth\":")
                .append(q(info.user));
        int idle = parsePort(param(info, "udpIdleTimeout"), -1);
        if (idle >= 2 && idle <= 600) {
            stream.append(",\"udpIdleTimeout\":").append(idle);
        }
        stream.append('}');

        String finalmask = finalmask(info);
        if (finalmask != null) {
            stream.append(",\"finalmask\":").append(finalmask);
        }
        stream.append('}');

        return "{\"tag\":\"proxy\",\"protocol\":\"hysteria\","
                + "\"settings\":{\"version\":2,\"address\":" + q(info.host)
                + ",\"port\":" + info.port + "},\"streamSettings\":"
                + stream + ",\"mux\":{\"enabled\":false}}";
    }

    /** Salamander obfs / port-hopping finalmask, or null when unused. */
    private static String finalmask(Info info) {
        String fm = param(info, "fm");
        boolean hasFm = fm.length() > 0 && fm.trim().startsWith("{");
        boolean salamander = "salamander".equals(lower(param(info, "obfs")));
        String hop = param(info, "_portHop");
        if (!hasFm && !salamander && hop.length() == 0) return null;
        if (hasFm && !salamander && hop.length() == 0) return fm.trim();
        // Build a fresh mask; an explicit fm object is kept only when
        // nothing else needs folding in (merging JSON by hand is error
        // prone and the explicit form already carries its own masks).
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        if (salamander) {
            sb.append("\"udp\":[{\"type\":\"salamander\",\"settings\":")
                    .append("{\"password\":")
                    .append(q(param(info, "obfs-password"))).append("}}]");
            first = false;
        }
        if (hop.length() > 0) {
            if (!first) sb.append(',');
            sb.append("\"quicParams\":{\"udpHop\":{\"ports\":")
                    .append(q(hop)).append(",\"interval\":\"30\"}}");
        }
        sb.append('}');
        return sb.toString();
    }

    /** Transport + TLS/Reality stream settings from link parameters. */
    private static String streamSettings(Info info) {
        boolean vmess = "vmess".equals(info.scheme);
        String transport = vmess ? paramOr(info, "net", "tcp")
                : paramOr(info, "type", "tcp");
        String headerType = vmess ? param(info, "type") : param(info, "headerType");
        String host = param(info, "host");
        String path = param(info, "path");
        String security = vmess ? param(info, "tls") : param(info, "security");
        if ("trojan".equals(info.scheme) && security.length() == 0) {
            security = "tls";
        }

        StringBuilder sb = new StringBuilder("{");
        String sniFromTransport = "";
        if ("ws".equals(transport)) {
            sb.append("\"network\":\"ws\",\"wsSettings\":{\"path\":")
                    .append(q(path.length() > 0 ? path : "/"))
                    .append(",\"headers\":{\"Host\":").append(q(host))
                    .append("}}");
            sniFromTransport = host;
        } else if ("grpc".equals(transport)) {
            String serviceName = vmess ? path : param(info, "serviceName");
            sb.append("\"network\":\"grpc\",\"grpcSettings\":{")
                    .append("\"serviceName\":").append(q(serviceName))
                    .append(",\"multiMode\":")
                    .append("multi".equals(param(info, "mode"))).append('}');
            sniFromTransport = host;
        } else if ("h2".equals(transport) || "http".equals(transport)) {
            sb.append("\"network\":\"h2\",\"httpSettings\":{\"host\":[")
                    .append(q(host)).append("],\"path\":")
                    .append(q(path.length() > 0 ? path : "/")).append('}');
            sniFromTransport = host;
        } else if ("xhttp".equals(transport) || "splithttp".equals(transport)) {
            sb.append("\"network\":\"xhttp\",\"xhttpSettings\":{\"path\":")
                    .append(q(path.length() > 0 ? path : "/"))
                    .append(",\"host\":").append(q(host))
                    .append(",\"mode\":")
                    .append(q(paramOr(info, "mode", "auto")));
            String extra = param(info, "extra");
            if (extra.trim().startsWith("{")) {
                sb.append(",\"extra\":").append(extra.trim());
            }
            sb.append('}');
            sniFromTransport = host;
        } else if ("kcp".equals(transport)) {
            sb.append("\"network\":\"kcp\",\"kcpSettings\":{\"mtu\":1350,")
                    .append("\"tti\":50,\"uplinkCapacity\":12,")
                    .append("\"downlinkCapacity\":100,\"congestion\":false,")
                    .append("\"readBufferSize\":1,\"writeBufferSize\":1,")
                    .append("\"header\":{\"type\":")
                    .append(q(headerType.length() > 0 ? headerType : "none"))
                    .append('}');
            String seed = vmess ? path : param(info, "seed");
            if (seed.length() > 0) sb.append(",\"seed\":").append(q(seed));
            sb.append('}');
        } else if ("quic".equals(transport)) {
            sb.append("\"network\":\"quic\",\"quicSettings\":{\"security\":")
                    .append(q(paramOr(info, "quicSecurity", "none")))
                    .append(",\"key\":").append(q(param(info, "key")))
                    .append(",\"header\":{\"type\":")
                    .append(q(headerType.length() > 0 ? headerType : "none"))
                    .append("}}");
        } else {
            sb.append("\"network\":\"tcp\",\"tcpSettings\":{\"header\":{");
            if ("http".equals(headerType)) {
                sb.append("\"type\":\"http\",\"request\":{\"path\":[")
                        .append(q(path.length() > 0 ? path : "/"))
                        .append("],\"headers\":{\"Host\":[").append(q(host))
                        .append("]},\"version\":\"1.1\",\"method\":\"GET\"}");
                sniFromTransport = host;
            } else {
                sb.append("\"type\":\"none\"}");
                sniFromTransport = host;
            }
            sb.append('}');
        }

        String sni = param(info, "sni");
        if (sni.length() == 0) sni = sniFromTransport;
        String fingerprint = param(info, "fp");
        if ("tls".equals(security)) {
            sb.append(",\"security\":\"tls\",\"tlsSettings\":{");
            sb.append("\"serverName\":").append(q(sni));
            String alpn = param(info, "alpn");
            if (alpn.length() > 0) {
                sb.append(",\"alpn\":[");
                String[] parts = alpn.split(",");
                for (int i = 0; i < parts.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(q(parts[i].trim()));
                }
                sb.append(']');
            }
            if (fingerprint.length() > 0) {
                sb.append(",\"fingerprint\":").append(q(fingerprint));
            }
            String pin = param(info, "pcs");
            if (pin.length() == 0) pin = param(info, "pinSHA256");
            if (pin.length() > 0) {
                sb.append(",\"pinnedPeerCertSha256\":").append(q(pin));
            }
            String vcn = param(info, "vcn");
            if (vcn.length() > 0) {
                sb.append(",\"verifyPeerCertByName\":").append(q(vcn));
            }
            sb.append('}');
        } else if ("reality".equals(security)) {
            sb.append(",\"security\":\"reality\",\"realitySettings\":{");
            sb.append("\"serverName\":").append(q(sni));
            sb.append(",\"fingerprint\":")
                    .append(q(fingerprint.length() > 0 ? fingerprint : "chrome"));
            sb.append(",\"show\":false");
            sb.append(",\"publicKey\":").append(q(param(info, "pbk")));
            sb.append(",\"shortId\":").append(q(param(info, "sid")));
            sb.append(",\"spiderX\":").append(q(param(info, "spx")));
            sb.append('}');
        } else {
            sb.append(",\"security\":\"\"");
        }
        // Fast open + keepalive: first byte sooner, dead peers
        // detected in seconds instead of hanging websites.
        sb.append(",\"sockopt\":{\"tcpFastOpen\":true,"
                + "\"tcpKeepAliveInterval\":30}");
        sb.append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------ helpers

    private static String param(Info info, String key) {
        String value = info.params.get(key);
        return value == null ? "" : value;
    }

    private static String paramOr(Info info, String key, String fallback) {
        String value = param(info, key);
        return value.length() > 0 ? value : fallback;
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static int parsePort(String value, int fallback) {
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int firstPort(String expr) {
        if (expr == null || expr.trim().length() == 0) return -1;
        String first = expr.split(",")[0].split("-")[0].trim();
        return parsePort(first, -1);
    }

    private static String[] parseHostPort(String hostPort) {
        String hp = hostPort.trim();
        String host;
        int port;
        if (hp.startsWith("[")) {
            int close = hp.indexOf(']');
            if (close < 0) return null;
            host = hp.substring(1, close);
            String rest = hp.substring(close + 1);
            if (!rest.startsWith(":")) return null;
            port = parsePort(rest.substring(1), -1);
        } else {
            int colon = hp.lastIndexOf(':');
            if (colon <= 0) return null;
            host = hp.substring(0, colon);
            port = parsePort(hp.substring(colon + 1), -1);
        }
        if (host.length() == 0 || port < 1 || port > 65535) return null;
        return new String[]{host, String.valueOf(port)};
    }

    /** Query split keeping '+' literal (share-link values may carry one). */
    static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (String pair : query.split("&")) {
            if (pair.length() == 0) continue;
            int eq = pair.indexOf('=');
            if (eq < 0) out.put(decode(pair), "");
            else out.put(decode(pair.substring(0, eq)),
                    decode(pair.substring(eq + 1)));
        }
        return out;
    }

    static String decode(String value) {
        if (value == null) return "";
        try {
            // URLDecoder turns '+' into space; share links keep it literal.
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    static String decodeBase64Text(String input) {
        try {
            String s = input.replaceAll("\\s", "")
                    .replace('-', '+').replace('_', '/');
            int remainder = s.length() % 4;
            if (remainder == 1) return null;
            if (remainder > 0) {
                StringBuilder padded = new StringBuilder(s);
                for (int i = remainder; i < 4; i++) padded.append('=');
                s = padded.toString();
            }
            byte[] bytes = base64Decode(s);
            return new String(bytes, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /** Small base64 decoder (avoids Android/JVM API differences). */
    static byte[] base64Decode(String s) throws UnsupportedEncodingException {
        String alphabet =
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        List<Byte> out = new ArrayList<Byte>();
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') break;
            int value = alphabet.indexOf(c);
            if (value < 0) throw new IllegalArgumentException("bad base64");
            buffer = (buffer << 6) | value;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.add((byte) ((buffer >> bits) & 0xFF));
            }
        }
        byte[] bytes = new byte[out.size()];
        for (int i = 0; i < out.size(); i++) bytes[i] = out.get(i);
        return bytes;
    }

    /** Flat JSON object reader for vmess payloads (string/number values). */
    static Map<String, String> parseFlatJson(String text) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            int keyStart = text.indexOf('"', i);
            if (keyStart < 0) break;
            StringBuilder key = new StringBuilder();
            i = readJsonString(text, keyStart, key);
            if (i < 0) break;
            int colon = text.indexOf(':', i);
            if (colon < 0) break;
            i = colon + 1;
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= n) break;
            char c = text.charAt(i);
            if (c == '"') {
                StringBuilder value = new StringBuilder();
                i = readJsonString(text, i, value);
                if (i < 0) break;
                out.put(key.toString(), value.toString());
            } else if (c == '{' || c == '[') {
                // Nested value: skip it, vmess fields are flat.
                int depth = 0;
                while (i < n) {
                    char ch = text.charAt(i);
                    if (ch == '{' || ch == '[') depth++;
                    else if (ch == '}' || ch == ']') {
                        depth--;
                        if (depth == 0) { i++; break; }
                    }
                    i++;
                }
            } else {
                int end = i;
                while (end < n && ",}] \t\r\n".indexOf(text.charAt(end)) < 0) end++;
                out.put(key.toString(), text.substring(i, end));
                i = end;
            }
        }
        return out;
    }

    /** Reads a JSON string starting at the quote; returns index after it. */
    private static int readJsonString(String text, int quote, StringBuilder out) {
        int i = quote + 1;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '"') return i + 1;
            if (c == '\\' && i + 1 < n) {
                char esc = text.charAt(i + 1);
                switch (esc) {
                    case 'n': out.append('\n'); i += 2; break;
                    case 't': out.append('\t'); i += 2; break;
                    case 'r': out.append('\r'); i += 2; break;
                    case 'b': out.append('\b'); i += 2; break;
                    case 'f': out.append('\f'); i += 2; break;
                    case 'u':
                        if (i + 5 < n) {
                            try {
                                out.append((char) Integer.parseInt(
                                        text.substring(i + 2, i + 6), 16));
                            } catch (Exception e) {
                                out.append('?');
                            }
                            i += 6;
                        } else {
                            i = n;
                        }
                        break;
                    default: out.append(esc); i += 2; break;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return -1;
    }

    /** JSON string literal with escaping. */
    static String q(String value) {
        if (value == null) value = "";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
