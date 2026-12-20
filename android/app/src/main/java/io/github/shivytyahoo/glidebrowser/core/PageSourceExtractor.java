package io.github.shivytyahoo.glidebrowser.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generic page-source extraction: the method that covers most sites without
 * a site-specific extractor. Looks for OpenGraph/Twitter player meta tags,
 * JSON-LD, and any media URL embedded in page JSON (Next.js data, player
 * configs, API responses pasted into the page).
 */
public final class PageSourceExtractor {

    public static final class Result {
        public String title;
        public final List<String> mediaUrls = new ArrayList<String>();
        public final List<String> videoLinks = new ArrayList<String>();
    }

    private static final Pattern META = Pattern.compile(
            "<meta[^>]+(?:property|name)=\"(og:video(?::url|:secure_url)?|twitter:player:stream|og:title)\""
                    + "[^>]*content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_REVERSED = Pattern.compile(
            "<meta[^>]+content=\"([^\"]+)\"[^>]*(?:property|name)=\""
                    + "(og:video(?::url|:secure_url)?|twitter:player:stream|og:title)\"",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA_URL = Pattern.compile(
            "https?://[^\"'\\s<>]+?\\.(?:m3u8|mpd|mp4|webm|mov|m4v|mp3|m4a)"
                    + "(?:\\?[^\"'\\s<>]*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_TAG = Pattern.compile(
            "<title[^>]*>([^<]+)</title>", Pattern.CASE_INSENSITIVE);

    private static final Pattern LINK = Pattern.compile(
            "(?:href|src|data-src|data-url)=[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern VIDEO_LINK = Pattern.compile(
            "(/(e|v|embed|watch|video|play)/|f4splay|streamtape|dood|filemoon"
                    + "|voe\\.|mixdrop|upstream|vidhide|filelions|streamwish"
                    + "|lulustream|playtube|embed|sextb\\.net/[a-z0-9]{6,})",
            Pattern.CASE_INSENSITIVE);

    public static boolean isAdUrl(String url) {
        String u = url.toLowerCase();
        String[] ads = {"tapioni", "labadena", "deductgreedy", "pncloudfl",
                "juicyads", "exoclick", "popads", "popcash", "adcash",
                "propeller", "hilltopads", "clickadu", "adsterra",
                "doubleclick", "googlesyndication", "imasdk", "adsbygoogle",
                "/ads/", "/ad/", "banner", "popunder", "click.php",
                "redirect", "track", "affiliate", "promo", "sample.mgstage",
                "/sample/", "preview", "dismal-library", "vicious-brick",
                "whitetrafsa", "gummy-debt", "jumpy-leadership", "fh-wgt",
                "bkcdn.net", "y6vss1aa", "tsyndicate", "realsrv", "chnsrv",
                "litevideo/freepv", "dmm.co.jp", "tencc3001", "growcdnssedge",
                "sacdnssedge", "fhcdnmedia",
                "orbsrv", "magsrv", "adplsr", "dtscout", "mrktmtrcs",
                "adserver", "adservice", "adsystem", "adnxs", "adform",
                "smartadserver", "serving-sys", "flashtalking", "sizmek",
                "ad-delivery", "adclick", "clickserve", "yieldmo",
                "teads", "outbrain", "taboola", "mgid", "revcontent",
                "/vast/", "vast.xml", "preroll", "pre-roll", "midroll",
                "instream", "ima3", "adunit", "ad_slot", "adslot",
                "livecam", "live-cam", "chattb", "stripchat", "bongacams",
                "chaturbate", "cam4", "myfreecams", "camsoda",
                "heat-preview", "thumb-ah", "fhcdn", "doppiocdn",
                "sacdn", "growcdn", "tsyndicate", "exoclick",
                "_ad.", "-ad.", "/ad-", "banner",
                "promo", "sponsor", "affiliate", "popunder", "popup",
                // Ad-creative CDNs / instream ad tags: a creative MP4
                // (e.g. htl-cdn.adtng.com/.../creatives/..._video.mp4)
                // is an ad, never the playing video.
                "adtng", "twinrdengine", "/creatives/", "/creative/", "adcreative",
                "/ad-creative", "creativecdn", "creative-cdn",
                "adcdn", "ads-cdn", "ad-cdn", "adsrvr", "adform",
                "innovid", "spotxchange", "springserve", "aniview",
                "vidazoo", "connatix", "gumgum", "primis", "venatus",
                "setupad", "adpushup", "ezoic", "monumetric",
                "mediavine", "sovrn", "lijit", "triplelift", "kargo",
                "seedtag", "smaato", "sonobi", "stickyadstv",
                "tremorhub", "xandr", "bidswitch", "contextweb",
                "emxdgt", "freewheel", "fwmrm", "improvedigital",
                "liveintent", "nativo", "ogury", "quantcast",
                "sharethrough", "casalemedia", "openx", "pubmatic",
                "rubiconproject", "amazon-adsystem", "criteo",
                "postroll", "adbreak", "ad_break", "/adtag",
                "vasttag", "vpaid", "vmap", "/instream",
                "ad_video", "video_ad", "ads_video"};
        for (String ad : ads) {
            if (u.contains(ad)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Narrow, unambiguous ad-creative / popunder / instream-ad URL
     * check. Safe for main-frame navigation and popup decisions,
     * unlike the broad sniffing filter above.
     */
    public static boolean isAdCreativeUrl(String url) {
        if (url == null) {
            return false;
        }
        String u = url.toLowerCase();
        String[] patterns = {"adtng", "twinrdengine", "/creatives/", "/creative/",
                "adcreative", "/ad-creative", "creativecdn",
                "creative-cdn", "adcdn", "ads-cdn", "ad-cdn",
                "/vast/", "vast.xml", "vasttag", "preroll", "pre-roll",
                "midroll", "postroll", "/instream", "adbreak",
                "popunder", "onclickads", "monetag",
                "highperformanceformat", "profitablecpmgate",
                "effectivecpmnetwork", "adsterra", "hilltopads",
                "clickadu", "propellerads", "juicyads", "popads",
                "popcash", "exoclick", "tsyndicate", "realsrv",
                "magsrv", "orbsrv", "chnsrv", "adplsr", "dtscout",
                "doubleclick", "googlesyndication", "googleadservices",
                "adnxs", "criteo", "taboola", "outbrain", "mgid",
                "revcontent", "smartadserver", "serving-sys",
                "flashtalking", "sizmek", "innovid", "spotxchange",
                "springserve", "aniview", "vidazoo", "connatix",
                "teads", "yieldmo", "gumgum", "primis", "venatus",
                "setupad", "adpushup", "ezoic", "livecam", "live-cam",
                "stripchat", "bongacams", "chaturbate", "camsoda"};
        for (String pattern : patterns) {
            if (u.contains(pattern)) {
                return true;
            }
        }
        return false;
    }

    public static Result extract(String html, String baseUrl) {
        Result result = new Result();
        if (html == null) {
            return result;
        }
        Set<String> seen = new LinkedHashSet<String>();

        Matcher meta = META.matcher(html);
        while (meta.find()) {
            String key = meta.group(1).toLowerCase();
            String value = unescape(meta.group(2));
            if ("og:title".equals(key)) {
                result.title = value;
            } else {
                add(seen, result, HttpUtil.resolve(baseUrl, value));
            }
        }
        Matcher reversed = META_REVERSED.matcher(html);
        while (reversed.find()) {
            String key = reversed.group(2).toLowerCase();
            String value = unescape(reversed.group(1));
            if ("og:title".equals(key)) {
                if (result.title == null) {
                    result.title = value;
                }
            } else {
                add(seen, result, HttpUtil.resolve(baseUrl, value));
            }
        }

        // JSON-embedded URLs escape slashes (https:\/\/host\/file.m3u8).
        Matcher media = MEDIA_URL.matcher(html.replace("\\/", "/"));
        while (media.find() && result.mediaUrls.size() < 40) {
            String url = unescape(media.group());
            if (isJunk(url)) {
                continue;
            }
            add(seen, result, url);
        }

        if (result.title == null) {
            Matcher title = TITLE_TAG.matcher(html);
            if (title.find()) {
                result.title = unescape(title.group(1).trim());
            }
        }
        Set<String> linkSeen = new LinkedHashSet<String>();
        Matcher links = LINK.matcher(html);
        while (links.find()) {
            String href = unescape(links.group(1)).trim();
            if (href.length() == 0 || href.startsWith("#")
                    || href.startsWith("javascript:")) {
                continue;
            }
            String absolute = HttpUtil.resolve(baseUrl, href);
            if (absolute == null || absolute.equals(baseUrl)) {
                continue;
            }
            if (VIDEO_LINK.matcher(absolute).find() && !isAdUrl(absolute)
                    && linkSeen.add(absolute)) {
                result.videoLinks.add(absolute);
            }
        }
        return result;
    }

    private static void add(Set<String> seen, Result result, String url) {
        if (url == null || url.length() == 0) {
            return;
        }
        String key = url;
        int q = key.indexOf('?');
        // Signed URLs differ per quality in the path; keep query variants of
        // the same path only once to avoid flooding the candidate list.
        if (q > 0) {
            key = key.substring(0, q);
        }
        if (seen.add(key)) {
            result.mediaUrls.add(url);
        }
    }

    private static boolean isJunk(String url) {
        String lower = url.toLowerCase();
        return lower.contains("favicon") || lower.contains("/ads/")
                || lower.contains("doubleclick") || lower.contains("googlesyndication")
                || lower.endsWith(".mp4") && lower.contains("preview")
                && lower.contains("thumb");
    }

    public static String unescape(String value) {
        if (value == null) {
            return null;
        }
        String out = value;
        out = out.replace("\\/", "/");
        out = out.replace("\\u0026", "&").replace("\\u003d", "=");
        out = out.replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">");
        return out;
    }
}
