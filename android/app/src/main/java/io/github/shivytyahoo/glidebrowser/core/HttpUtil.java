package io.github.shivytyahoo.glidebrowser.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Small HTTP helper that carries the headers a stream was sniffed with. */
public final class HttpUtil {

    private HttpUtil() {
    }

    public static Map<String, String> headers(String referer, String userAgent, String cookie) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        if (userAgent != null && userAgent.length() > 0) {
            h.put("User-Agent", userAgent);
        }
        if (referer != null && referer.length() > 0) {
            h.put("Referer", referer);
            try {
                URL u = new URL(referer);
                h.put("Origin", u.getProtocol() + "://" + u.getHost());
            } catch (Exception ignored) {
            }
        }
        if (cookie != null && cookie.length() > 0) {
            h.put("Cookie", cookie);
        }
        h.put("Accept", "*/*");
        return h;
    }

    /** Opens a connection, following redirects manually so headers survive them. */
    public static URLConnection open(String url, Map<String, String> headers) throws IOException {
        String current = url;
        for (int hop = 0; hop < 6; hop++) {
            URLConnection raw = new URL(current).openConnection();
            if (!(raw instanceof HttpURLConnection)) {
                raw.setConnectTimeout(20000);
                raw.setReadTimeout(60000);
                return raw;
            }
            HttpURLConnection conn = (HttpURLConnection) raw;
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.length() == 0) {
                    throw new IOException("Redirect without Location from " + current);
                }
                current = new URL(new URL(current), location).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                String msg = "HTTP " + code + " for " + current;
                conn.disconnect();
                throw new IOException(msg);
            }
            return conn;
        }
        throw new IOException("Too many redirects for " + url);
    }

    public static String fetchText(String url, Map<String, String> headers) throws IOException {
        URLConnection conn = open(url, headers);
        try {
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 32 * 1024 * 1024) {
                    throw new IOException("Playlist too large");
                }
            }
            in.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            disconnect(conn);
        }
    }

    public static byte[] fetchBytes(String url, Map<String, String> headers) throws IOException {
        URLConnection conn = open(url, headers);
        try {
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            return out.toByteArray();
        } finally {
            disconnect(conn);
        }
    }

    public static String postText(String url, String body, Map<String, String> headers)
            throws IOException {
        URLConnection raw = new java.net.URL(url).openConnection();
        if (!(raw instanceof HttpURLConnection)) {
            throw new IOException("POST needs an HTTP URL");
        }
        HttpURLConnection conn = (HttpURLConnection) raw;
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            conn.setRequestProperty(e.getKey(), e.getValue());
        }
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(payload.length);
        java.io.OutputStream out = conn.getOutputStream();
        out.write(payload);
        out.close();
        try {
            InputStream in = conn.getResponseCode() >= 400
                    ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                throw new IOException("HTTP " + conn.getResponseCode());
            }
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                result.write(buf, 0, n);
                if (result.size() > 32 * 1024 * 1024) {
                    throw new IOException("Response too large");
                }
            }
            in.close();
            return new String(result.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    public static void disconnect(URLConnection conn) {
        if (conn instanceof HttpURLConnection) {
            ((HttpURLConnection) conn).disconnect();
        }
    }

    public static String resolve(String base, String ref) {
        if (ref == null) {
            return null;
        }
        ref = ref.trim();
        try {
            return new URL(new URL(base), ref).toString();
        } catch (Exception e) {
            return ref;
        }
    }
}
