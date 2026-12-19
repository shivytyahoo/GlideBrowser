package io.github.shivytyahoo.glidebrowser.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal MPEG-DASH (.mpd) parser for static VOD manifests: AdaptationSets,
 * Representations, SegmentTemplate (with SegmentTimeline), SegmentList and
 * SegmentBase. Enough to download the same fMP4 segments a player would.
 */
public final class DashPlaylist {

    public static final class Representation {
        public String id;
        public long bandwidth;
        public int width;
        public int height;
        public String codecs;
        public String mimeType;
        public boolean isVideo;
        public boolean isAudio;
        public String initUrl;
        public final List<String> segmentUrls = new ArrayList<String>();

        public String label() {
            StringBuilder sb = new StringBuilder();
            if (height > 0) {
                sb.append(height).append("p");
            } else if (isAudio) {
                sb.append("Audio");
            } else {
                sb.append("Stream");
            }
            if (bandwidth > 0) {
                sb.append("  •  ").append(String.format("%.1f Mbps", bandwidth / 1000000.0));
            }
            if (codecs != null && codecs.length() > 0) {
                sb.append("  •  ").append(codecs);
            }
            return sb.toString();
        }

        /** Reuse the HLS segment downloader by shaping this as a media playlist. */
        public HlsPlaylist asMediaPlaylist() {
            HlsPlaylist media = new HlsPlaylist();
            media.initSegmentUrl = initUrl;
            long sequence = 0;
            for (String url : segmentUrls) {
                HlsPlaylist.Segment segment = new HlsPlaylist.Segment();
                segment.url = url;
                segment.sequence = sequence++;
                media.segments.add(segment);
            }
            return media;
        }
    }

    public boolean isLive;
    public double durationSeconds;
    public final List<Representation> representations = new ArrayList<Representation>();

    public List<Representation> videoRepresentations() {
        List<Representation> out = new ArrayList<Representation>();
        for (Representation r : representations) {
            if (r.isVideo && !r.segmentUrls.isEmpty()) {
                out.add(r);
            }
        }
        Collections.sort(out, new Comparator<Representation>() {
            @Override
            public int compare(Representation a, Representation b) {
                return Long.compare(b.bandwidth, a.bandwidth);
            }
        });
        return out;
    }

    public Representation bestVideo() {
        List<Representation> videos = videoRepresentations();
        return videos.isEmpty() ? null : videos.get(0);
    }

    public Representation bestAudio() {
        Representation best = null;
        for (Representation r : representations) {
            if (r.isAudio && !r.segmentUrls.isEmpty()
                    && (best == null || r.bandwidth > best.bandwidth)) {
                best = r;
            }
        }
        return best;
    }

    public Representation byId(String id) {
        for (Representation r : representations) {
            if (id != null && id.equals(r.id)) {
                return r;
            }
        }
        return null;
    }

    public static DashPlaylist parse(String xml, String mpdUrl) {
        DashPlaylist dash = new DashPlaylist();
        String mpdTag = firstTag(xml, "MPD");
        Map<String, String> mpdAttrs = attrs(mpdTag);
        dash.isLive = "dynamic".equals(mpdAttrs.get("type"));
        dash.durationSeconds = parseDuration(mpdAttrs.get("mediaPresentationDuration"));
        String mpdBase = resolveBase(mpdUrl, baseUrlIn(xml, "MPD"));

        Matcher periodMatcher = Pattern.compile(
                "<Period\\b([^>]*)>(.*?)</Period>", Pattern.DOTALL).matcher(xml);
        boolean foundPeriod = false;
        while (periodMatcher.find()) {
            foundPeriod = true;
            Map<String, String> periodAttrs = attrs(periodMatcher.group(1));
            double periodDuration = parseDuration(periodAttrs.get("duration"));
            if (periodDuration > 0) {
                dash.durationSeconds = periodDuration;
            }
            parsePeriod(dash, periodMatcher.group(2), mpdBase);
        }
        if (!foundPeriod) {
            parsePeriod(dash, xml, mpdBase);
        }
        return dash;
    }

    private static void parsePeriod(DashPlaylist dash, String periodXml, String periodBase) {
        String base = resolveBase(periodBase, firstBaseUrl(periodXml));
        Matcher setMatcher = Pattern.compile(
                "<AdaptationSet\\b([^>]*)>(.*?)</AdaptationSet>", Pattern.DOTALL)
                .matcher(periodXml);
        while (setMatcher.find()) {
            Map<String, String> setAttrs = attrs(setMatcher.group(1));
            String setXml = setMatcher.group(2);
            String setBase = resolveBase(base, firstBaseUrl(setXml));
            String setMime = setAttrs.get("mimeType");
            String contentType = setAttrs.get("contentType");
            String setTemplate = firstTag(setXml, "SegmentTemplate");

            Matcher repMatcher = Pattern.compile(
                    "<Representation\\b([^>]*?)(/>|>(.*?)</Representation>)", Pattern.DOTALL)
                    .matcher(setXml);
            while (repMatcher.find()) {
                Map<String, String> repAttrs = attrs(repMatcher.group(1));
                String repXml = repMatcher.group(3) == null ? "" : repMatcher.group(3);
                Representation rep = new Representation();
                rep.id = repAttrs.get("id");
                rep.bandwidth = parseLong(repAttrs.get("bandwidth"));
                rep.width = (int) parseLong(repAttrs.get("width"));
                rep.height = (int) parseLong(repAttrs.get("height"));
                rep.codecs = repAttrs.get("codecs");
                if (rep.codecs == null) {
                    rep.codecs = setAttrs.get("codecs");
                }
                rep.mimeType = repAttrs.get("mimeType") != null
                        ? repAttrs.get("mimeType") : setMime;
                String kind = contentType != null ? contentType
                        : (rep.mimeType != null ? rep.mimeType : "");
                rep.isVideo = kind.startsWith("video") || rep.height > 0;
                rep.isAudio = kind.startsWith("audio");
                String repBase = resolveBase(setBase, firstBaseUrl(repXml));

                String template = firstTag(repXml, "SegmentTemplate");
                if (template == null) {
                    template = setTemplate;
                }
                String timelineXml = repXml.contains("SegmentTimeline")
                        ? repXml : setXml;
                if (template != null) {
                    fillFromTemplate(dash, rep, attrs(template), timelineXml, repBase);
                } else if (repXml.contains("SegmentList") || setXml.contains("SegmentList")) {
                    fillFromSegmentList(rep, repXml.contains("SegmentList") ? repXml : setXml,
                            repBase);
                } else {
                    // SegmentBase / plain file representation.
                    String fileBase = firstBaseUrl(repXml);
                    if (fileBase != null) {
                        rep.segmentUrls.add(resolveBase(repBase, fileBase));
                    } else if (repBase != null && !repBase.endsWith("/")) {
                        rep.segmentUrls.add(repBase);
                    }
                }
                if (!rep.segmentUrls.isEmpty() || rep.initUrl != null) {
                    dash.representations.add(rep);
                }
            }
        }
    }

    private static void fillFromTemplate(DashPlaylist dash, Representation rep,
                                         Map<String, String> template, String timelineXml,
                                         String base) {
        String media = template.get("media");
        String initialization = template.get("initialization");
        long startNumber = parseLong(template.get("startNumber"));
        if (startNumber <= 0) {
            startNumber = 1;
        }
        long timescale = parseLong(template.get("timescale"));
        if (timescale <= 0) {
            timescale = 1;
        }
        long segmentDuration = parseLong(template.get("duration"));

        if (initialization != null) {
            rep.initUrl = resolveBase(base, expand(initialization, rep, startNumber, 0));
        }
        if (media == null) {
            return;
        }

        List<long[]> timeline = new ArrayList<long[]>();
        Matcher sMatcher = Pattern.compile("<S\\b([^>]*)/>").matcher(timelineXml);
        long currentTime = 0;
        boolean hasTimeline = false;
        while (sMatcher.find()) {
            hasTimeline = true;
            Map<String, String> s = attrs(sMatcher.group(1));
            long t = s.containsKey("t") ? parseLong(s.get("t")) : currentTime;
            long d = parseLong(s.get("d"));
            long r = s.containsKey("r") ? parseLong(s.get("r")) : 0;
            if (d <= 0) {
                continue;
            }
            if (r < 0) {
                long total = (long) (dash.durationSeconds * timescale);
                r = total > t ? (total - t + d - 1) / d - 1 : 0;
            }
            for (long i = 0; i <= r && timeline.size() < 20000; i++) {
                timeline.add(new long[]{t + i * d, d});
            }
            currentTime = t + (r + 1) * d;
        }

        if (hasTimeline && !timeline.isEmpty()) {
            long number = startNumber;
            for (long[] entry : timeline) {
                rep.segmentUrls.add(resolveBase(base,
                        expand(media, rep, number++, entry[0])));
            }
        } else if (segmentDuration > 0 && dash.durationSeconds > 0) {
            double segmentSeconds = (double) segmentDuration / timescale;
            int count = (int) Math.ceil(dash.durationSeconds / segmentSeconds);
            for (int i = 0; i < count && i < 20000; i++) {
                rep.segmentUrls.add(resolveBase(base,
                        expand(media, rep, startNumber + i, i * segmentDuration)));
            }
        }
    }

    private static void fillFromSegmentList(Representation rep, String xml, String base) {
        Matcher initMatcher = Pattern.compile(
                "<Initialization\\b[^>]*sourceURL=\"([^\"]+)\"").matcher(xml);
        if (initMatcher.find()) {
            rep.initUrl = resolveBase(base, unescape(initMatcher.group(1)));
        }
        Matcher urlMatcher = Pattern.compile(
                "<SegmentURL\\b[^>]*media=\"([^\"]+)\"").matcher(xml);
        while (urlMatcher.find() && rep.segmentUrls.size() < 20000) {
            rep.segmentUrls.add(resolveBase(base, unescape(urlMatcher.group(1))));
        }
    }

    private static String expand(String template, Representation rep, long number, long time) {
        String out = template;
        out = out.replace("$$", "\u0001");
        if (rep.id != null) {
            out = out.replace("$RepresentationID$", rep.id);
        }
        out = out.replace("$Bandwidth$", String.valueOf(rep.bandwidth));
        out = replaceNumber(out, "Number", number);
        out = replaceNumber(out, "Time", time);
        return out.replace("\u0001", "$");
    }

    private static String replaceNumber(String text, String name, long value) {
        Matcher m = Pattern.compile("\\$" + name + "(%0(\\d+)d)?\\$").matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String replacement;
            if (m.group(2) != null) {
                replacement = String.format("%0" + m.group(2) + "d", value);
            } else {
                replacement = String.valueOf(value);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String firstTag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + "\\b([^>]*?)/?>").matcher(xml);
        return m.find() ? m.group(1) : null;
    }

    private static String baseUrlIn(String xml, String parentTag) {
        int start = xml.indexOf("<" + parentTag);
        if (start < 0) {
            return null;
        }
        int end = xml.indexOf('>', start);
        if (end < 0) {
            return null;
        }
        return firstBaseUrl(xml.substring(end));
    }

    private static String firstBaseUrl(String xml) {
        if (xml == null) {
            return null;
        }
        Matcher m = Pattern.compile("<BaseURL[^>]*>([^<]+)</BaseURL>").matcher(xml);
        return m.find() ? unescape(m.group(1).trim()) : null;
    }

    private static String resolveBase(String base, String ref) {
        if (ref == null || ref.length() == 0) {
            return base;
        }
        return HttpUtil.resolve(base, ref);
    }

    private static Map<String, String> attrs(String tagContent) {
        Map<String, String> out = new HashMap<String, String>();
        if (tagContent == null) {
            return out;
        }
        Matcher m = Pattern.compile("([\\w:.-]+)\\s*=\\s*\"([^\"]*)\"").matcher(tagContent);
        while (m.find()) {
            out.put(m.group(1), unescape(m.group(2)));
        }
        return out;
    }

    private static String unescape(String value) {
        return value.replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"");
    }

    private static long parseLong(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** ISO-8601 duration like PT1H2M3.5S to seconds. */
    static double parseDuration(String value) {
        if (value == null) {
            return 0;
        }
        Matcher m = Pattern.compile(
                "P(?:(\\d+)D)?T(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?").matcher(value.trim());
        if (!m.find()) {
            return 0;
        }
        double seconds = 0;
        if (m.group(1) != null) {
            seconds += Long.parseLong(m.group(1)) * 86400;
        }
        if (m.group(2) != null) {
            seconds += Long.parseLong(m.group(2)) * 3600;
        }
        if (m.group(3) != null) {
            seconds += Long.parseLong(m.group(3)) * 60;
        }
        if (m.group(4) != null) {
            seconds += Double.parseDouble(m.group(4));
        }
        return seconds;
    }
}
