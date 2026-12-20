package io.github.shivytyahoo.glidebrowser;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure sniffing classification, ported from LinkGrab's working method
 * (same author): playlist-like disguised names, segment detection and
 * segment-derived playlist probing, embed/player-API discovery, and
 * media-URL extraction from arbitrary text (fetch/XHR bodies, page
 * source, player API JSON). Kept Android-free so the desktop harness
 * can prove every case, including the twinrdengine ad-engine log
 * where GlideBrowser captured no real stream at all.
 */
public final class SniffLogic {

    private SniffLogic() { }

    // ------------------------------------------------------------ types

    /**
     * Candidate type for a URL, LinkGrab rules plus the disguised
     * playlist names embed players use (playlist.txt, 720p/index.txt,
     * master.txt, /hls/... with no extension). GlideBrowser 1.2.1
     * only knew .m3u8/.mpd/.mp4, so a disguised playlist request was
     * silently dropped in shouldInterceptRequest — the exact miss
     * behind "LinkGrab pakad leta hai, Glide nahi".
     */
    public static int typeFor(String url) {
        if (url == null) return 0;
        String lower = url.toLowerCase();
        String path = pathOf(lower);
        if (lower.contains("m3u8")) return Candidate.TYPE_HLS;
        if (path.endsWith(".mpd") || lower.contains(".mpd?")) {
            return Candidate.TYPE_DASH;
        }
        if (isPlaylistLikeUrl(url)) return Candidate.TYPE_HLS;
        if (path.endsWith(".mp4") || path.endsWith(".m4v")
                || path.endsWith(".mkv") || path.endsWith(".webm")
                || path.endsWith(".mov")
                || lower.contains("googlevideo.com/videoplayback")) {
            return Candidate.TYPE_DIRECT;
        }
        return 0;
    }

    /** LinkGrab isPlaylistLikeUrl, widened with disguised .txt names. */
    public static boolean isPlaylistLikeUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        String path = pathOf(lower);
        if (path.endsWith(".js") || path.endsWith(".css")
                || path.endsWith(".png") || path.endsWith(".jpg")
                || path.endsWith(".jpeg") || path.endsWith(".gif")
                || path.endsWith(".svg") || path.endsWith(".woff")
                || path.endsWith(".woff2") || path.endsWith(".ico")) {
            // Disguised segments (seg_00000.png) are segments, not
            // playlists; isSegmentUrl handles them.
            return false;
        }
        String file = path.substring(path.lastIndexOf('/') + 1);
        if (file.equals("playlist.txt") || file.equals("index.txt")
                || file.equals("master.txt") || file.equals("manifest.txt")
                || file.equals("stream.txt") || file.equals("video.txt")
                || file.equals("playlist") || file.equals("master")
                || file.equals("manifest") || file.equals("index")) {
            return true;
        }
        if ((file.contains("playlist") || file.contains("master")
                || file.contains("manifest"))
                && (path.endsWith(".txt") || path.indexOf('.',
                        path.lastIndexOf('/')) < 0)) {
            return true;
        }
        return lower.contains("/hls/") || lower.contains("/hls?")
                || path.contains("/playlist/") || path.contains("/master/")
                || path.endsWith("/playlist") || path.endsWith("/master");
    }

    /**
     * A media segment feeding the player (MSE/blob included):
     * .ts/.m4s/.cmfv/.cmfa/.aac, DASH fragments, and disguised
     * segment names (seg_00000.png, chunk-12.jpg) embed CDNs use.
     */
    public static boolean isSegmentUrl(String url) {
        if (url == null) return false;
        String path = pathOf(url.toLowerCase());
        if (path.endsWith(".ts") || path.endsWith(".m4s")
                || path.endsWith(".cmfv") || path.endsWith(".cmfa")
                || path.endsWith(".aac") || path.endsWith(".m4a")
                || path.endsWith(".m4v") && path.contains("seg")) {
            return true;
        }
        String file = path.substring(path.lastIndexOf('/') + 1);
        if (file.matches("(seg|segment|chunk|frag|fragment|part)[-_]?\\d+\\..*")) {
            return true;
        }
        if (file.matches(".*\\.(png|jpg|jpeg|gif|webp|txt)")
                && file.matches(".*\\d{3,}.*")
                && (path.contains("/seg") || path.contains("segment")
                        || path.contains("/chunk") || path.contains("/frag"))) {
            return true;
        }
        return path.contains("/segments/") || path.contains("/segment/")
                || path.contains("/chunks/") || path.contains("/fragments/");
    }

    /** Init segment (X/Twitter /0/0/ style): never a whole video. */
    public static boolean isInitSegment(String url) {
        if (url == null) return false;
        String path = pathOf(url.toLowerCase());
        String file = path.substring(path.lastIndexOf('/') + 1);
        return path.contains("/0/0/") || file.equals("init.mp4")
                || file.equals("init.m4s") || file.startsWith("init-")
                || file.startsWith("init_");
    }

    // ------------------------------------------------------------ embeds

    private static final String[] EMBED_HOSTS = {
            "f4splay", "f4scdn", "streamtape", "dood", "filemoon",
            "voe.", "mixdrop", "vidhide", "filelions", "streamwish",
            "lulustream", "playtube", "hanerix", "vibuxer", "streamtavrino",
            "upstream", "vidcloud", "rabbitstream", "megacloud",
                        "filemoon", "streamhub", "vidmoly", "wolfstream",
            "earnvids", "streamvid", "tubeload", "highstream",
    };

    /** Embed/player page worth probing natively (source + API). */
    public static boolean isEmbedUrl(String url) {
        if (url == null || !url.startsWith("http")) return false;
        String lower = url.toLowerCase();
        String path = pathOf(lower);
        if (path.matches(".*/(e|v|embed|player|watch|video|play)/[^/]+.*")) {
            return true;
        }
        for (String host : EMBED_HOSTS) {
            if (lower.contains(host)) return true;
        }
        // hanerix-style: host.com/e + 8 hex/dash chars (LinkGrab rule).
        return lower.matches(".*\\.com/e[0-9a-f-]{8,}.*");
    }

    /** Player API endpoints to probe for an embed/page URL (f4 family). */
    public static List<String> apiPlayUrls(String pageUrl) {
        List<String> out = new ArrayList<String>();
        if (pageUrl == null) return out;
        try {
            URI uri = new URI(pageUrl);
            if (uri.getHost() == null) return out;
            String[] parts = uri.getPath().split("/");
            String id = null;
            for (int i = 0; i + 1 < parts.length; i++) {
                if ("e".equals(parts[i]) || "v".equals(parts[i])
                        || "embed".equals(parts[i])
                        || "watch".equals(parts[i])
                        || "player".equals(parts[i])) {
                    id = parts[i + 1];
                    break;
                }
            }
            if (id == null || id.length() == 0) return out;
            String base = uri.getScheme() + "://" + uri.getHost()
                    + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
            out.add(base + "/api/play/" + id);
            out.add(base + "/api/play/" + id + "?n=1");
            out.add(base + "/api/source/" + id);
            out.add(base + "/api/video/" + id);
        } catch (Exception ignored) { }
        return out;
    }

    // ------------------------------------------------- derived playlists

    /**
     * Playlist URLs to probe next to a segment (LinkGrab
     * probeDerivedPlaylists, widened): same directory names, disguised
     * .txt names, parent directory (variant dir 720p/ -> master in
     * parent), with and without the segment's query (signed CDNs).
     */
    public static List<String> derivedPlaylistUrls(String segmentUrl) {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        if (segmentUrl == null) return new ArrayList<String>(out);
        String query = "";
        int q = segmentUrl.indexOf('?');
        if (q >= 0) query = segmentUrl.substring(q);
        String noQuery = q >= 0 ? segmentUrl.substring(0, q) : segmentUrl;
        int slash = noQuery.lastIndexOf('/');
        if (slash < 0) return new ArrayList<String>(out);
        String dir = noQuery.substring(0, slash + 1);
        String[] names = {"index.m3u8", "playlist.m3u8", "master.m3u8",
                "manifest.m3u8", "stream.m3u8", "video.m3u8",
                "playlist.txt", "index.txt", "master.txt",
                "manifest.txt"};
        for (String name : names) {
            out.add(dir + name);
            if (query.length() > 0) out.add(dir + name + query);
        }
        // Parent directory: segments under 720p/ or chunks/ often have
        // the master one level up.
        String trimmed = dir.endsWith("/") ? dir.substring(0, dir.length() - 1) : dir;
        int parentSlash = trimmed.lastIndexOf('/');
        if (parentSlash > "https://".length()) {
            String parent = trimmed.substring(0, parentSlash + 1);
            String[] parentNames = {"master.m3u8", "playlist.m3u8",
                    "index.m3u8", "manifest.m3u8",
                    "playlist.txt", "master.txt", "index.txt"};
            for (String name : parentNames) {
                out.add(parent + name);
                if (query.length() > 0) out.add(parent + name + query);
            }
        }
        return new ArrayList<String>(out);
    }

    /** Directory key for derived-probe dedupe (one probe per dir). */
    public static String segmentDirKey(String segmentUrl) {
        if (segmentUrl == null) return "";
        int q = segmentUrl.indexOf('?');
        String noQuery = q >= 0 ? segmentUrl.substring(0, q) : segmentUrl;
        int slash = noQuery.lastIndexOf('/');
        return slash >= 0 ? noQuery.substring(0, slash + 1) : noQuery;
    }

    // ------------------------------------------------------- text scan

    private static final Pattern MEDIA_IN_TEXT = Pattern.compile(
            "https?://[^\\s\"'<>\\\\]+?\\.(?:m3u8|mpd|mp4|webm|mov|m4v|mp3|m4a)"
                    + "(?:\\?[^\\s\"'<>\\\\]*)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PLAYLIST_TXT_IN_TEXT = Pattern.compile(
            "https?://[^\\s\"'<>\\\\]+?/(?:playlist|index|master|manifest)"
                    + "\\.txt(?:\\?[^\\s\"'<>\\\\]*)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EMBED_IN_TEXT = Pattern.compile(
            "https?://[^\\s\"'<>\\\\]+?/(?:e|v|embed)/[^\\s\"'<>\\\\]+",
            Pattern.CASE_INSENSITIVE);

    /**
     * Media + embed URLs inside arbitrary text (fetch/XHR body, page
     * source, player-API JSON), LinkGrab scanText widened: escaped
     * slashes, disguised .txt playlists, embed links for native
     * probing. Relative URLs are the caller's job (resolve vs base).
     */
    public static List<String> extractMediaUrls(String text) {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        if (text == null || text.length() == 0) {
            return new ArrayList<String>(out);
        }
        String clean = text.replace("\\/", "/")
                .replace("\\u0026", "&").replace("\\u003d", "=");
        Matcher m = MEDIA_IN_TEXT.matcher(clean);
        while (m.find() && out.size() < 60) out.add(trimTail(m.group()));
        m = PLAYLIST_TXT_IN_TEXT.matcher(clean);
        while (m.find() && out.size() < 60) out.add(trimTail(m.group()));
        return new ArrayList<String>(out);
    }

    public static List<String> extractEmbedUrls(String text) {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        if (text == null || text.length() == 0) {
            return new ArrayList<String>(out);
        }
        String clean = text.replace("\\/", "/");
        Matcher m = EMBED_IN_TEXT.matcher(clean);
        while (m.find() && out.size() < 30) {
            String url = trimTail(m.group());
            if (isEmbedUrl(url)) out.add(url);
        }
        return new ArrayList<String>(out);
    }

    private static String trimTail(String url) {
        String out = url;
        while (out.length() > 0) {
            char c = out.charAt(out.length() - 1);
            if (c == ')' || c == ']' || c == '}' || c == ','
                    || c == ';' || c == '"' || c == '\'') {
                out = out.substring(0, out.length() - 1);
            } else {
                break;
            }
        }
        return out;
    }

    // --------------------------------------------------------- logging

    /** Diagnostics-safe media line: host + path, never the query. */
    public static String mediaLogLine(String kind, String url) {
        String host = "";
        String path = "";
        try {
            URI uri = new URI(url);
            host = uri.getHost() == null ? "" : uri.getHost();
            path = uri.getPath() == null ? "" : uri.getPath();
        } catch (Exception ignored) {
            int q = url == null ? -1 : url.indexOf('?');
            path = url == null ? "" : q >= 0 ? url.substring(0, q) : url;
        }
        if (path.length() > 120) path = path.substring(0, 120) + "…";
        return "MEDIA " + kind + " " + host + path;
    }

    /** Kind tag for a request, or null when not media-ish. */
    public static String mediaKind(String url, String accept) {
        if (url == null || !url.startsWith("http")) return null;
        int type = typeFor(url);
        if (type == Candidate.TYPE_HLS) return "hls";
        if (type == Candidate.TYPE_DASH) return "dash";
        if (type == Candidate.TYPE_DIRECT) return "direct";
        if (isSegmentUrl(url)) return "segment";
        String lower = url.toLowerCase();
        String path = pathOf(lower);
        if (path.contains("/api/") && (path.contains("play")
                || path.contains("source") || path.contains("video")
                || path.contains("stream") || path.contains("player"))) {
            return "api";
        }
        if (isEmbedUrl(url)) return "embed";
        if (accept != null) {
            String a = accept.toLowerCase();
            if (a.contains("mpegurl") || a.contains("dash+xml")
                    || a.startsWith("video/")) {
                return "media-accept";
            }
        }
        return null;
    }

    static String pathOf(String lowerUrl) {
        int q = lowerUrl.indexOf('?');
        String noQuery = q >= 0 ? lowerUrl.substring(0, q) : lowerUrl;
        int scheme = noQuery.indexOf("://");
        if (scheme >= 0) {
            int slash = noQuery.indexOf('/', scheme + 3);
            return slash >= 0 ? noQuery.substring(slash) : "/";
        }
        return noQuery;
    }

    /** Same stream ignoring query (signed URLs rotate). */
    public static boolean sameStream(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        int qa = a.indexOf('?');
        int qb = b.indexOf('?');
        String pa = qa >= 0 ? a.substring(0, qa) : a;
        String pb = qb >= 0 ? b.substring(0, qb) : b;
        return pa.equals(pb);
    }

    /** Dedupe-preserving cap helper for probe queues. */
    public static List<String> cap(List<String> in, int max) {
        if (in.size() <= max) return in;
        return new ArrayList<String>(in.subList(0, max));
    }

    public static Set<String> newSet() {
        return new LinkedHashSet<String>();
    }
}
