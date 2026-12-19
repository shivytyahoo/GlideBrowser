package io.github.shivytyahoo.glidebrowser.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal HLS (m3u8) parser: master variants, audio renditions and media segments. */
public final class HlsPlaylist {

    public static final class Variant {
        public String url;
        public long bandwidth;
        public int width;
        public int height;
        public String codecs;
        public String audioGroup;

        public String label() {
            StringBuilder sb = new StringBuilder();
            if (height > 0) {
                sb.append(height).append("p");
            } else if (width > 0) {
                sb.append(width).append("x?");
            } else {
                sb.append("Stream");
            }
            if (bandwidth > 0) {
                sb.append("  •  ").append(String.format("%.1f Mbps", bandwidth / 1000000.0));
            }
            return sb.toString();
        }
    }

    public static final class AudioRendition {
        public String groupId;
        public String name;
        public String url;
        public boolean isDefault;
    }

    public static final class Segment {
        public String url;
        public double duration;
        public long byteRangeLength = -1;
        public long byteRangeOffset = -1;
        public String keyUrl;
        public String keyIvHex;
        public long sequence;
    }

    public boolean isMaster;
    public boolean isLive;
    public final List<Variant> variants = new ArrayList<Variant>();
    public final List<AudioRendition> audioRenditions = new ArrayList<AudioRendition>();
    public final List<Segment> segments = new ArrayList<Segment>();
    public String initSegmentUrl;
    public long initByteRangeLength = -1;
    public long initByteRangeOffset = -1;
    public double totalDuration;

    public Variant bestVariant() {
        Variant best = null;
        for (Variant v : variants) {
            if (best == null || v.bandwidth > best.bandwidth
                    || (v.bandwidth == best.bandwidth && v.height > best.height)) {
                best = v;
            }
        }
        return best;
    }

    public AudioRendition audioFor(Variant variant) {
        if (variant == null || variant.audioGroup == null) {
            return null;
        }
        AudioRendition fallback = null;
        for (AudioRendition a : audioRenditions) {
            if (variant.audioGroup.equals(a.groupId) && a.url != null) {
                if (a.isDefault) {
                    return a;
                }
                if (fallback == null) {
                    fallback = a;
                }
            }
        }
        return fallback;
    }

    public static HlsPlaylist parse(String text, String playlistUrl) {
        HlsPlaylist pl = new HlsPlaylist();
        String[] lines = text.split("\\r?\\n");
        Variant pendingVariant = null;
        double pendingDuration = 0;
        long pendingRangeLength = -1;
        long pendingRangeOffset = -1;
        long nextRangeOffset = 0;
        String currentKeyUrl = null;
        String currentKeyIv = null;
        long sequence = 0;
        boolean sawEndList = false;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0) {
                continue;
            }
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pl.isMaster = true;
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-STREAM-INF:".length()));
                pendingVariant = new Variant();
                pendingVariant.bandwidth = parseLong(attrs.get("BANDWIDTH"));
                pendingVariant.codecs = attrs.get("CODECS");
                pendingVariant.audioGroup = attrs.get("AUDIO");
                String res = attrs.get("RESOLUTION");
                if (res != null && res.contains("x")) {
                    String[] parts = res.split("x");
                    pendingVariant.width = (int) parseLong(parts[0]);
                    pendingVariant.height = (int) parseLong(parts[1]);
                }
            } else if (line.startsWith("#EXT-X-MEDIA:")) {
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-MEDIA:".length()));
                if ("AUDIO".equals(attrs.get("TYPE"))) {
                    AudioRendition a = new AudioRendition();
                    a.groupId = attrs.get("GROUP-ID");
                    a.name = attrs.get("NAME");
                    a.isDefault = "YES".equals(attrs.get("DEFAULT"));
                    String uri = attrs.get("URI");
                    if (uri != null) {
                        a.url = HttpUtil.resolve(playlistUrl, uri);
                    }
                    pl.audioRenditions.add(a);
                }
            } else if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()));
            } else if (line.startsWith("#EXT-X-KEY:")) {
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-KEY:".length()));
                String method = attrs.get("METHOD");
                if (method == null || "NONE".equals(method)) {
                    currentKeyUrl = null;
                    currentKeyIv = null;
                } else if ("AES-128".equals(method)) {
                    String uri = attrs.get("URI");
                    currentKeyUrl = uri == null ? null : HttpUtil.resolve(playlistUrl, uri);
                    currentKeyIv = attrs.get("IV");
                } else {
                    // SAMPLE-AES and friends are DRM-adjacent; mark so the caller can refuse.
                    currentKeyUrl = "unsupported:" + method;
                    currentKeyIv = null;
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-MAP:".length()));
                String uri = attrs.get("URI");
                if (uri != null) {
                    pl.initSegmentUrl = HttpUtil.resolve(playlistUrl, uri);
                }
                String range = attrs.get("BYTERANGE");
                if (range != null) {
                    long[] r = parseByteRange(range, 0);
                    pl.initByteRangeLength = r[0];
                    pl.initByteRangeOffset = r[1];
                }
            } else if (line.startsWith("#EXTINF:")) {
                String rest = line.substring("#EXTINF:".length());
                int comma = rest.indexOf(',');
                if (comma >= 0) {
                    rest = rest.substring(0, comma);
                }
                try {
                    pendingDuration = Double.parseDouble(rest.trim());
                } catch (NumberFormatException e) {
                    pendingDuration = 0;
                }
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                long[] r = parseByteRange(line.substring("#EXT-X-BYTERANGE:".length()), nextRangeOffset);
                pendingRangeLength = r[0];
                pendingRangeOffset = r[1];
                nextRangeOffset = r[1] + r[0];
            } else if (line.startsWith("#EXT-X-ENDLIST")) {
                sawEndList = true;
            } else if (!line.startsWith("#")) {
                String url = HttpUtil.resolve(playlistUrl, line);
                if (pendingVariant != null) {
                    pendingVariant.url = url;
                    pl.variants.add(pendingVariant);
                    pendingVariant = null;
                } else {
                    Segment s = new Segment();
                    s.url = url;
                    s.duration = pendingDuration;
                    s.byteRangeLength = pendingRangeLength;
                    s.byteRangeOffset = pendingRangeOffset;
                    s.keyUrl = currentKeyUrl;
                    s.keyIvHex = currentKeyIv;
                    s.sequence = sequence++;
                    pl.segments.add(s);
                    pl.totalDuration += pendingDuration;
                    pendingDuration = 0;
                    pendingRangeLength = -1;
                    pendingRangeOffset = -1;
                }
            }
        }
        pl.isLive = !pl.isMaster && !sawEndList;
        return pl;
    }

    private static long[] parseByteRange(String value, long defaultOffset) {
        long length = -1;
        long offset = defaultOffset;
        String[] parts = value.trim().split("@");
        length = parseLong(parts[0]);
        if (parts.length > 1) {
            offset = parseLong(parts[1]);
        }
        return new long[]{length, offset};
    }

    private static long parseLong(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Parses an HLS attribute list, honouring quoted values that contain commas. */
    static Map<String, String> parseAttrs(String text) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        int i = 0;
        int len = text.length();
        while (i < len) {
            int eq = text.indexOf('=', i);
            if (eq < 0) {
                break;
            }
            String key = text.substring(i, eq).trim();
            String value;
            if (eq + 1 < len && text.charAt(eq + 1) == '"') {
                int end = text.indexOf('"', eq + 2);
                if (end < 0) {
                    end = len;
                }
                value = text.substring(eq + 2, end);
                i = end + 1;
                if (i < len && text.charAt(i) == ',') {
                    i++;
                }
            } else {
                int end = text.indexOf(',', eq + 1);
                if (end < 0) {
                    end = len;
                }
                value = text.substring(eq + 1, end).trim();
                i = end + 1;
            }
            map.put(key, value);
        }
        return map;
    }
}
