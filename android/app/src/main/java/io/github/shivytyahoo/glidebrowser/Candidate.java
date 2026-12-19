package io.github.shivytyahoo.glidebrowser;

import java.net.URL;

/** A stream found while sniffing a page. */
public final class Candidate {
    public static final int TYPE_HLS = 1;
    public static final int TYPE_DASH = 2;
    public static final int TYPE_DIRECT = 3;

    public final String url;
    public final int type;
    public final String pageUrl;
    public final String userAgent;
    public final String cookie;

    public Candidate(String url, int type, String pageUrl, String userAgent, String cookie) {
        this.url = url;
        this.type = type;
        this.pageUrl = pageUrl;
        this.userAgent = userAgent;
        this.cookie = cookie;
    }

    public static int typeFor(String url) {
        if (url == null) {
            return 0;
        }
        String lower = url.toLowerCase();
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        if (lower.contains("m3u8")) {
            return TYPE_HLS;
        }
        if (path.endsWith(".mpd") || lower.contains(".mpd?")) {
            return TYPE_DASH;
        }
        if (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mkv")
                || path.endsWith(".webm") || path.endsWith(".mov")) {
            return TYPE_DIRECT;
        }
        return 0;
    }

    /** Higher is more likely to be the main stream (master playlist first). */
    public int score() {
        String lower = url.toLowerCase();
        int score = 0;
        if (type == TYPE_HLS) {
            score += 100;
            if (lower.contains("master")) {
                score += 50;
            }
            if (lower.contains("playlist") || lower.contains("index")) {
                score += 20;
            }
        } else if (type == TYPE_DIRECT) {
            score += 60;
        } else if (type == TYPE_DASH) {
            score += 40;
        }
        if (lower.contains("/0/0/")) {
            score -= 120;
        }
        if (lower.contains("/vid/avc1/") && lower.contains(".mp4")
                && !lower.contains("/0/0/")) {
            score += 90;
        }
        if (lower.contains("/aud/") || lower.contains("/pl/mp4a/")) {
            score -= 90;
        }
        if (lower.contains("progressive") || lower.contains("/m86/")) {
            score += 80;
        }
        if (lower.contains("/m367/") || lower.contains("/m78/")) {
            score -= 40;
        }
        if (lower.contains("preview") || lower.contains("trailer") || lower.contains("thumb")
                || lower.contains("ad/") || lower.contains("/ads/")) {
            score -= 80;
        }
        return score;
    }

    public String label() {
        String kind = type == TYPE_HLS ? "HLS stream"
                : type == TYPE_DASH ? "DASH stream" : "Video file";
        String host = "";
        try {
            host = new URL(url).getHost();
        } catch (Exception ignored) {
        }
        String file = url;
        int slash = file.lastIndexOf('/');
        if (slash >= 0) {
            file = file.substring(slash + 1);
        }
        int q = file.indexOf('?');
        if (q >= 0) {
            file = file.substring(0, q);
        }
        if (file.length() > 42) {
            file = file.substring(0, 42) + "…";
        }
        return kind + "  •  " + host + "\n" + file;
    }
}
