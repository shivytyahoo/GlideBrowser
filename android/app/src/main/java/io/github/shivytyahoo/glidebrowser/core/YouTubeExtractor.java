package io.github.shivytyahoo.glidebrowser.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YouTube extraction in our own way: ask the InnerTube player API as a
 * first-party client (the same family of clients the official apps use),
 * which answers with direct stream URLs. A small client ladder is tried
 * because availability differs per video and network.
 */
public final class YouTubeExtractor {

    public static final class Format {
        public int itag;
        public String url;
        public String mimeType;
        public int width;
        public int height;
        public long bitrate;
        public boolean hasVideo;
        public boolean hasAudio;
        public String clientName;
        public String clientUserAgent;
        /**
         * The same itag as offered to other clients, best first. Stream
         * URLs are client-bound and one client's URL can return HTTP
         * 403 while another client's URL for the identical stream
         * downloads fine, so the downloader falls back through these.
         */
        public final List<Format> alternates = new ArrayList<Format>();

        public String extension() {
            if (mimeType != null && mimeType.contains("webm")) {
                return hasVideo ? "webm" : "webm";
            }
            if (mimeType != null && mimeType.contains("audio/mp4")) {
                return "m4a";
            }
            return "mp4";
        }

        public String label() {
            StringBuilder sb = new StringBuilder();
            if (hasVideo && height >= 4320) {
                sb.append(height).append("p (8K)");
            } else if (hasVideo && height >= 2160) {
                sb.append(height).append("p (4K)");
            } else if (hasVideo && height >= 1440) {
                sb.append(height).append("p (2K)");
            } else if (hasVideo && height > 0) {
                sb.append(height).append("p");
            } else if (hasVideo) {
                sb.append("Video");
            } else {
                sb.append("Audio only");
            }
            if (bitrate > 0) {
                sb.append("  •  ").append(String.format("%.1f Mbps", bitrate / 1000000.0));
            }
            if (hasVideo && hasAudio) {
                sb.append("  •  video+audio");
            }
            return sb.toString();
        }
    }

    public static final class Result {
        public String title;
        public String videoId;
        public String hlsManifestUrl;
        public final List<Format> formats = new ArrayList<Format>();

        /** Primary format for an itag, with its alternates attached. */
        public Format byItag(int itag) {
            for (Format f : formats) {
                if (f.itag == itag) {
                    return f;
                }
            }
            return null;
        }

        public List<Format> videoFormats() {
            List<Format> out = new ArrayList<Format>();
            for (Format f : formats) {
                if (f.hasVideo) {
                    out.add(f);
                }
            }
            Collections.sort(out, new Comparator<Format>() {
                @Override
                public int compare(Format a, Format b) {
                    if (b.height != a.height) {
                        return Integer.compare(b.height, a.height);
                    }
                    int codecA = a.mimeType != null && a.mimeType.contains("av01") ? 1 : 0;
                    int codecB = b.mimeType != null && b.mimeType.contains("av01") ? 1 : 0;
                    if (codecA != codecB) {
                        return Integer.compare(codecA, codecB);
                    }
                    return Long.compare(b.bitrate, a.bitrate);
                }
            });
            return out;
        }

        public Format bestAudio() {
            Format best = null;
            for (Format f : formats) {
                if (!f.hasVideo && f.hasAudio) {
                    boolean aac = f.mimeType != null
                            && f.mimeType.contains("mp4a");
                    boolean bestAac = best != null && best.mimeType != null
                            && best.mimeType.contains("mp4a");
                    if (best == null || (aac && !bestAac)
                            || (aac == bestAac && f.bitrate > best.bitrate)) {
                        best = f;
                    }
                }
            }
            return best;
        }

        public Format bestProgressive() {
            Format best = null;
            for (Format f : formats) {
                if (f.hasVideo && f.hasAudio
                        && (best == null || f.height > best.height)) {
                    best = f;
                }
            }
            return best;
        }
    }

    private static final Pattern VIDEO_ID = Pattern.compile(
            "(?:youtube\\.com/(?:watch\\?[^#]*v=|shorts/|live/|embed/|v/)|youtu\\.be/)"
                    + "([A-Za-z0-9_-]{11})");

    public static String videoId(String url) {
        if (url == null) {
            return null;
        }
        Matcher m = VIDEO_ID.matcher(url);
        return m.find() ? m.group(1) : null;
    }

    private static final String[][] CLIENTS = {
            // VisionOS and iOS Producer do not require a poToken for stream
            // URLs, which is why their links download where others 403.
            {"VISIONOS", "1.02", "101",
                    "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
                    "\"deviceMake\":\"Apple\",\"deviceModel\":\"RealityDevice17,1\",\"osName\":\"visionOS\",\"osVersion\":\"26.5.23O471\",\"userAgent\":\"Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15\""},
            {"IOS_PRODUCER", "0.147.945", "92",
                    "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\",\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\""},
            {"ANDROID_VR", "1.65.10", "28",
                    "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    "\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\",\"androidSdkVersion\":32,\"osName\":\"Android\",\"osVersion\":\"12L\""},
            {"IOS", "21.26.4", "5",
                    "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\",\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\""},
            {"ANDROID", "21.26.364", "3",
                    "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
                    "\"androidSdkVersion\":30,\"osName\":\"Android\",\"osVersion\":\"11\""},
            {"TVHTML5", "7.20251203.19.00", "7",
                    "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebkit/537.36 (KHTML, like Gecko) SamsungBrowser/4.0 Chrome/76.0.3809.146 TV Safari/537.36",
                    "\"clientScreen\":\"WATCH\""},
            {"WEB", "2.20251203.01.00", "1",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                    "\"clientScreen\":\"WATCH\""},
            {"TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "85",
                    "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebkit/537.36 (KHTML, like Gecko) SamsungBrowser/4.0 Chrome/76.0.3809.146 TV Safari/537.36",
                    "\"clientScreen\":\"EMBED\""},
    };

    public static String lastClientInfo = "";
    private static String visitorData;

    private static String mintVisitorData() {
        if (visitorData != null) {
            return visitorData;
        }
        try {
            String body = "{\"context\":{\"client\":{\"clientName\":\"WEB\","
                    + "\"clientVersion\":\"2.20251203.01.00\",\"hl\":\"en\","
                    + "\"gl\":\"US\",\"utcOffsetMinutes\":0}}}";
            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("Content-Type", "application/json");
            headers.put("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
            headers.put("X-YouTube-Client-Name", "1");
            headers.put("X-YouTube-Client-Version", "2.20251203.01.00");
            headers.put("Origin", "https://www.youtube.com");
            String json = HttpUtil.postText(
                    "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
                    body, headers);
            visitorData = jsonString(json, "visitorData");
        } catch (Exception ignored) {
        }
        return visitorData;
    }

    public static Result extract(String videoId) throws IOException {
        StringBuilder info = new StringBuilder();
        String lastStatus = "no response";
        Result merged = new Result();
        merged.videoId = videoId;
        java.util.Map<Integer, List<Format>> byItag =
                new java.util.LinkedHashMap<Integer, List<Format>>();
        // Ask every client and merge: the highest renditions (2160p/4320p)
        // are only offered to some clients, while direct URLs come from
        // others. The union is what takes quality up to 8K.
        for (String[] client : CLIENTS) {
            try {
                String json = requestPlayer(videoId, client);
                Result result = parse(json, client);
                if (merged.title == null) {
                    merged.title = result.title;
                }
                if (merged.hlsManifestUrl == null) {
                    merged.hlsManifestUrl = result.hlsManifestUrl;
                }
                for (Format format : result.formats) {
                    // Same itag from several clients: keep every client's
                    // URL. The primary is the client whose stream URLs
                    // actually download (no-poToken clients first); the
                    // rest stay as alternates for HTTP 403 fallback.
                    List<Format> sameItag = byItag.get(format.itag);
                    if (sameItag == null) {
                        sameItag = new ArrayList<Format>();
                        byItag.put(format.itag, sameItag);
                    }
                    boolean duplicateClient = false;
                    for (Format existing : sameItag) {
                        if (existing.clientName != null
                                && existing.clientName.equals(format.clientName)) {
                            duplicateClient = true;
                            break;
                        }
                    }
                    if (!duplicateClient) {
                        sameItag.add(format);
                    }
                }
                int maxH = 0;
                for (Format f : result.formats) {
                    maxH = Math.max(maxH, f.height);
                }
                info.append(client[0]).append(":").append(result.formats.size())
                        .append(" formats max ").append(maxH).append("p ")
                        .append(jsonString(json, "status")).append("; ");
                String status = jsonString(json, "status");
                if (status != null) {
                    lastStatus = status;
                }
            } catch (Exception e) {
                lastStatus = String.valueOf(e.getMessage());
            }
        }
        lastClientInfo = info.toString();
        for (List<Format> sameItag : byItag.values()) {
            Collections.sort(sameItag, new Comparator<Format>() {
                @Override
                public int compare(Format a, Format b) {
                    return Integer.compare(clientPriority(a.clientName),
                            clientPriority(b.clientName));
                }
            });
            Format primary = sameItag.get(0);
            for (int i = 1; i < sameItag.size(); i++) {
                primary.alternates.add(sameItag.get(i));
            }
            merged.formats.add(primary);
        }
        if (!merged.formats.isEmpty()) {
            return merged;
        }
        throw new IOException("YouTube did not return streams (" + lastStatus
                + "). The video may be age-restricted, private, or this network is "
                + "being checked. Browser detection below may still find it.");
    }

    private static String requestPlayer(String videoId, String[] client) throws IOException {
        String body = "{\"context\":{\"client\":{"
                + "\"clientName\":\"" + client[0] + "\","
                + "\"clientVersion\":\"" + client[1] + "\","
                + client[4] + ","
                + "\"hl\":\"en\",\"gl\":\"US\",\"utcOffsetMinutes\":0"
                + (mintVisitorData() != null
                        ? ",\"visitorData\":\"" + mintVisitorData() + "\"" : "")
                + "}},"
                + "\"videoId\":\"" + videoId + "\","
                + "\"playbackContext\":{\"contentPlaybackContext\":"
                + "{\"html5Preference\":\"HTML5_PREF_WANTS\"}},"
                + "\"contentCheckOk\":true,\"racyCheckOk\":true}";
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Content-Type", "application/json");
        headers.put("User-Agent", client[3]);
        headers.put("X-YouTube-Client-Name", client[2]);
        headers.put("X-YouTube-Client-Version", client[1]);
        headers.put("Origin", "https://www.youtube.com");
        if (mintVisitorData() != null) {
            headers.put("X-Goog-Visitor-Id", mintVisitorData());
        }
        String endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
        if ("VISIONOS".equals(client[0])) {
            endpoint += "&t=" + java.util.UUID.randomUUID().toString()
                    .replace("-", "").substring(0, 16);
        }
        return HttpUtil.postText(endpoint, body, headers);
    }

    static Result parse(String json) {
        return parse(json, null);
    }

    static Result parse(String json, String[] client) {
        Result result = new Result();
        result.title = jsonString(json, "title");
        result.hlsManifestUrl = jsonString(json, "hlsManifestUrl");
        parseFormats(json, "\"formats\"", result, true, client);
        parseFormats(json, "\"adaptiveFormats\"", result, false, client);
        return result;
    }

    private static int clientPriority(String clientName) {
        // No-poToken clients first: their URLs download as-is.
        if ("VISIONOS".equals(clientName)) {
            return 0;
        }
        if ("IOS_PRODUCER".equals(clientName)) {
            return 1;
        }
        if ("ANDROID_VR".equals(clientName)) {
            return 2;
        }
        if ("ANDROID".equals(clientName)) {
            return 3;
        }
        if ("IOS".equals(clientName)) {
            return 4;
        }
        return 5;
    }

    private static void parseFormats(String json, String key, Result result,
                                     boolean progressive, String[] client) {
        int start = json.indexOf(key);
        if (start < 0) {
            return;
        }
        int arrayStart = json.indexOf('[', start);
        if (arrayStart < 0) {
            return;
        }
        int depth = 0;
        int end = -1;
        boolean inString = false;
        boolean escaped = false;
        for (int i = arrayStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        if (end < 0) {
            return;
        }
        String array = json.substring(arrayStart, end + 1);
        for (String object : splitObjects(array)) {
            String url = jsonString(object, "url");
            if (url == null) {
                continue; // signature-ciphered format, not directly usable
            }
            Format format = new Format();
            if (client != null) {
                format.clientName = client[0];
                format.clientUserAgent = client[3];
            }
            format.url = PageSourceExtractor.unescape(url);
            format.itag = (int) jsonLong(object, "itag");
            format.mimeType = jsonString(object, "mimeType");
            format.width = (int) jsonLong(object, "width");
            format.height = (int) jsonLong(object, "height");
            format.bitrate = jsonLong(object, "bitrate");
            String mime = format.mimeType == null ? "" : format.mimeType;
            if (format.height == 0) {
                format.height = heightForItag(format.itag);
            }
            format.hasVideo = mime.startsWith("video");
            format.hasAudio = mime.startsWith("audio") || progressive
                    || object.contains("\"audioQuality\"");
            if (progressive) {
                format.hasVideo = true;
                format.hasAudio = true;
            }
            result.formats.add(format);
        }
    }

    private static List<String> splitObjects(String array) {
        List<String> out = new ArrayList<String>();
        int depth = 0;
        int objectStart = -1;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < array.length(); i++) {
            char c = array.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                if (depth == 0) {
                    objectStart = i;
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && objectStart >= 0) {
                    out.add(array.substring(objectStart, i + 1));
                    objectStart = -1;
                }
            }
        }
        return out;
    }

    private static int heightForItag(int itag) {
        switch (itag) {
            case 571: case 272: return 4320;
            case 701: case 401: case 315: case 266: return 2160;
            case 700: case 400: case 308: case 264: return 1440;
            case 699: case 399: case 303: case 248: case 137: return 1080;
            case 698: case 398: case 302: case 247: case 136: return 720;
            case 697: case 397: case 244: case 135: return 480;
            case 696: case 396: case 243: case 134: return 360;
            case 695: case 395: case 242: case 133: return 240;
            case 694: case 394: case 278: case 160: return 144;
            default: return 0;
        }
    }

    static String jsonString(String json, String key) {
        Matcher m = Pattern.compile(
                "\"" + key + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        if (!m.find()) {
            return null;
        }
        String value = m.group(1);
        value = value.replace("\\\"", "\"").replace("\\n", " ");
        return PageSourceExtractor.unescape(value);
    }

    private static long jsonLong(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }
}
