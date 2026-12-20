package io.github.shivytyahoo.glidebrowser;

import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Hardcore anti-detect ad blocking: ads are blocked, but the page must not
 * be able to tell. Three layers, all hand-written:
 *
 * 1. Network surrogates (shouldIntercept): a blocked ad/tracker request is
 *    answered locally with a plausible empty-but-valid resource (200 OK,
 *    correct-ish MIME type, CORS header) instead of an error or an empty
 *    text/plain body. Ad scripts get a stub that defines the globals pages
 *    probe for (adsbygoogle, googletag, ga, gtag, fbq, pbjs, google.ima),
 *    images get a 1x1 transparent pixel so onload fires, iframes get blank
 *    HTML, fetch/XHR probes resolve with {}, video ad tags get an empty
 *    VAST document ("no ad" - the player just plays the content).
 *    Detection-probe scripts themselves (adsbygoogle.js, show_ads.js,
 *    canRunAds bait, gpt.js, ...) are therefore never "blocked" in a way a
 *    site can observe: they load successfully and define what the site
 *    expects. They just never fetch or render a real ad.
 *
 * 2. Injected JS (injectJs): pre-defines the same ad globals before site
 *    code runs, spoofs geometry/computed-style reads for known bait
 *    elements (.adsbygoogle, #ad-banner, .pub_300x250, ...) so collapsed
 *    bait still measures as a filled ad slot, marks adsbygoogle slots as
 *    filled, wraps fetch/XMLHttpRequest/sendBeacon/Image only for known
 *    ad-probe URL patterns so probes resolve instead of rejecting, and
 *    swallows error events from ad scripts so onerror flags never trip.
 *    Wrapped functions report "[native code]" from Function.prototype
 *    .toString. Everything is try/catch wrapped and only ad/bait patterns
 *    are touched; normal site behaviour is preserved.
 *
 * 3. Cosmetic hiding (part of injectJs, re-appliable via cosmeticJs):
 *    ad containers are collapsed/hidden with CSS, but bait elements stay
 *    in the DOM (never removed, never display:none) so bait checks that
 *    look for their presence/size/style see a normal filled slot.
 *
 * Honest limits: no blocker is 100% undetectable. WebView has no true
 * document-start injection (evaluateJavascript in onPageStarted runs after
 * parsing has begun, so a head inline script can run first); the network
 * surrogate layer covers script-load probes regardless of that timing.
 * A site that measures real ad fill (e.g. checks an iframe actually
 * rendered creative content, or compares timing) can still infer blocking.
 * First-party ads served from the site's own domain with innocuous paths
 * (e.g. YouTube's own ad endpoints) are not caught by host matching.
 *
 * Wiring (MainActivity):
 *   shouldInterceptRequest: if ad-block setting on, call
 *     WebResourceResponse r = AdShield.shouldIntercept(request);
 *     if (r != null) { tab.blocked++; return r; }
 *   onPageStarted AND onPageFinished (idempotent, safe to run twice):
 *     if (store.adBlock()) view.evaluateJavascript(AdShield.injectJs(), null);
 *   Optionally onPageFinished also evaluate AdShield.cosmeticJs() is not
 *   needed - injectJs already includes cosmetic + a MutationObserver.
 *   The setting toggle stays in MainActivity; AdShield assumes enabled.
 */
public final class AdShield {

    private AdShield() { }

    // ------------------------------------------------------------------
    // Blocked counter (menu display). shouldIntercept increments it.
    // MainActivity may keep its own per-tab counter instead; do not add
    // both together for display or the number doubles.
    // ------------------------------------------------------------------
    private static final AtomicInteger BLOCKED = new AtomicInteger(0);

    public static int blockedCount() { return BLOCKED.get(); }

    public static void resetBlockedCount() { BLOCKED.set(0); }

    // ------------------------------------------------------------------
    // Host blocklist (suffix match: entry also covers its subdomains).
    // ------------------------------------------------------------------
    private static final Set<String> HOSTS = new HashSet<String>();
    /** Never block, even if a path pattern matches: captcha, fonts, video
     *  playback, payments. Breaking these is instantly visible to the user
     *  and to detection scripts. */
    private static final Set<String> NEVER_HOSTS = new HashSet<String>();

    static {
        String[] list = {
            "doubleclick.net","googlesyndication.com","googleadservices.com",
            "google-analytics.com","googletagmanager.com","googletagservices.com",
            "adservice.google.com","ads.google.com","2mdn.net",
            "fundingchoicesmessages.google.com","adtrafficquality.google",
            "amazon-adsystem.com","adsrvr.org","adnxs.com","criteo.com","criteo.net",
            "taboola.com","outbrain.com","mgid.com","revcontent.com","zergnet.com",
            "exoclick.com","juicyads.com","popads.net","popcash.net","adcash.com",
            "propellerads.com","hilltopads.com","clickadu.com","adsterra.com",
            "tsyndicate.com","realsrv.com","chnsrv.com","orbsrv.com","magsrv.com",
            "adplsr.com","dtscout.com","tapioni.com","labadena.com","pncloudfl.com",
            "bkcdn.net","fh-wgt.com","y6vss1aa.xyz","deductgreedyheadroom.com",
            "dismal-library.pro","vicious-brick.com","whitetrafsa.com",
            "gummy-debt.com","jumpy-leadership.com","growcdnssedge.com",
            "sacdnssedge.com","fhcdnmedia.online","imasdk.googleapis.com",
            "facebook.net","scorecardresearch.com",
            "quantserve.com","hotjar.com","mixpanel.com","segment.io",
            "segment.com","amplitude.com","fullstory.com","mouseflow.com",
            "clarity.ms","bat.bing.com","ads.yahoo.com","advertising.com",
            "rubiconproject.com","pubmatic.com","openx.net","smartadserver.com",
            "casalemedia.com","indexww.com","33across.com","sharethrough.com",
            "teads.tv","yieldmo.com","gumgum.com","connatix.com","spotxchange.com",
            "spotx.tv","telaria.com","springserve.com","aniview.com","vidazoo.com",
            "primis.tech","playwire.com","venatus.com","snigelweb.com","setupad.com",
            "adpushup.com","ezoic.net","monumetric.com","mediavine.com",
            "sovrn.com","lijit.com","triplelift.com","yieldlab.net",
            "adform.net","bidswitch.net","contextweb.com","districtm.io",
            "emxdgt.com","freewheel.com","fwmrm.net","gamoshi.io","improvedigital.com",
            "kargo.com","liveintent.com","media.net","nativo.com","nexx360.io",
            "ogury.com","onemobile.yahoo.com","perfectaudience.com","quantcast.com",
            "seedtag.com","smaato.net","sonobi.com","stickyadstv.com","sunnyside.com",
            "synacor.com","the-ozone-project.com","tremorhub.com","unrulymedia.com",
            "verizonmedia.com","widespace.com","xandr.com","yieldlove.com",
            "zemanta.com","zucks.co.jp","adcolony.com","applovin.com","chartboost.com",
            "inmobi.com","ironsrc.com","liftoff.io","mintegral.com","mopub.com",
            "startapp.com","tapjoy.com","unityads.unity3d.com","vungle.com",
            "mc.yandex.ru","metrika.yandex.ru","an.yandex.ru",
            "counter.yadro.ru","top.mail.ru","tns-counter.ru","adfox.ru",
            "cackle.me","disqusads.com","livefyre.com","nr-data.net","newrelic.com",
            "sentry.io","bugsnag.com","loggly.com","papertrailapp.com",
            "ads-twitter.com","analytics.twitter.com","ads.linkedin.com",
            "snap.licdn.com","px.ads.linkedin.com","ads.pinterest.com",
            "analytics.pinterest.com","ct.pinterest.com","tr.snapchat.com",
            "sc-static.net","ads.tiktok.com","analytics.tiktok.com",
            "business-api.tiktok.com","log.byteoversea.com","mcs-sg.byteoversea.com",
            // Anti-adblock walls / detection vendors: stubbing these stops
            // the "please disable your ad blocker" wall from ever loading.
            "blockadblock.com","adblockanalytics.com","getadmiral.com",
            // Verification / measurement / identity sync.
            "adsafeprotected.com","doubleverify.com","moatads.com",
            "imrworldwide.com","chartbeat.com","parsely.com","krxd.net",
            "bluekai.com","demdex.net","omtrdc.net","everesttech.net",
            "rfihub.com","mathtag.com","simpli.fi","bidr.io","eyeota.net",
            "liveramp.com","rlcdn.com","agkn.com","crwdcntrl.net",
            "exelator.com","innovid.com","flashtalking.com","sizmek.com",
            // Push / pop / vignette networks.
            "monetag.com","onclickads.net","onclickperformance.com",
            "ad-maven.com","richads.com","notix.io","push.house",
            "highperformanceformat.com","profitablecpmgate.com",
            "effectivecpmnetwork.com","ad.gt","adtng.com","twinrdengine.com"
        };
        for (String h : list) HOSTS.add(h);

        String[] never = {
            "challenges.cloudflare.com","hcaptcha.com","recaptcha.net",
            "fonts.googleapis.com","fonts.gstatic.com","www.gstatic.com",
            "ssl.gstatic.com","ajax.googleapis.com","maps.googleapis.com",
            "youtube.com","googlevideo.com","ytimg.com",
            "js.stripe.com","checkout.stripe.com","www.paypal.com",
            "checkout.razorpay.com","api.razorpay.com"
        };
        for (String h : never) NEVER_HOSTS.add(h);
    }

    /**
     * Path patterns (lowercase, matched against the URL path only, never
     * the query - a search for "prebid" must not block anything). These
     * catch first-party-proxied ad scripts and classic bait files.
     * Deliberately specific: broad patterns like "/ads/" break real sites.
     */
    private static final String[] PATH_PATTERNS = {
        "adsbygoogle", "/pagead/", "show_ads", "canrunads", "/gpt.js",
        "googletagservices", "doubleclick", "/adserver/", "adservice",
        "/banner_ads", "prebid", "/pubads", "adframe", "/ads.js",
        "imasdk", "/ima3", "/vast/", "vast.xml", "adnxs", "criteo",
        "taboola", "outbrain", "exoclick", "popads", "propellerads",
        "/adx/", "fundingchoices",
        // Ad-creative / instream-ad shapes (creative MP4s etc.).
        "/creatives/", "/creative/", "adcreative", "adtng",
        "preroll", "pre-roll", "midroll", "postroll", "/instream",
        "popunder", "onclickads"
    };

    /** True if the URL is an ad/tracker request we answer with a surrogate. */
    public static boolean isAd(String url) {
        if (url == null) return false;
        String host = hostOf(url);
        if (host == null) return false;
        if (suffixMatch(NEVER_HOSTS, host)) return false;
        if (suffixMatch(HOSTS, host)) return true;
        String path = pathOf(url);
        if (path == null) return false;
        for (String p : PATH_PATTERNS) {
            if (path.contains(p)) return true;
        }
        return false;
    }

    /**
     * True if a main-frame navigation / popup target is an ad host
     * or an unambiguous ad-creative/popunder URL. Used to keep the
     * user on the page when a video click tries to hijack them;
     * deliberately narrower than candidate sniffing so real links
     * and server buttons the user taps still work.
     */
    public static boolean isAdNavigation(String url) {
        if (url == null) return false;
        if (isAd(url)) return true;
        String path = pathOf(url);
        if (path == null) return false;
        String[] patterns = {"/creatives/", "/creative/", "adcreative",
                "adtng", "preroll", "pre-roll", "midroll", "postroll",
                "/instream", "/vast/", "vast.xml", "popunder",
                "onclickads", "adbreak"};
        for (String pattern : patterns) {
            if (path.contains(pattern)) return true;
        }
        String host = hostOf(url);
        return host != null && (host.contains("adtng")
                || host.contains("popunder") || host.contains("onclickads"));
    }

    static boolean suffixMatch(Set<String> set, String host) {
        if (set.contains(host)) return true;
        int dot = host.indexOf('.');
        while (dot >= 0) {
            if (set.contains(host.substring(dot + 1))) return true;
            dot = host.indexOf('.', dot + 1);
        }
        return false;
    }

    static String hostOf(String url) {
        try {
            String host = new URI(url).getHost();
            return host == null ? null : host.toLowerCase();
        } catch (Exception e) {
            return null;
        }
    }

    static String pathOf(String url) {
        try {
            String path = new URI(url).getPath();
            return path == null ? null : path.toLowerCase();
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Network surrogate layer
    // ------------------------------------------------------------------

    // Resource kinds for surrogate selection (package-private for tests).
    static final int KIND_JS = 1;
    static final int KIND_CSS = 2;
    static final int KIND_IMAGE_GIF = 3;
    static final int KIND_IMAGE_PNG = 4;
    static final int KIND_IMAGE_SVG = 5;
    static final int KIND_HTML = 6;
    static final int KIND_JSON = 7;
    static final int KIND_VAST = 8;
    static final int KIND_MEDIA = 9;
    static final int KIND_FONT = 10;

    /**
     * Decide the surrogate kind from the URL path extension first, then
     * the Accept header, then known ad-tag shapes. Unknown subresources
     * default to JSON {} so fetch/XHR probes resolve as success.
     */
    static int classify(String url, String accept) {
        String path = pathOf(url);
        if (path == null) path = "";
        String a = accept == null ? "" : accept.toLowerCase();

        if (path.endsWith(".js") || path.endsWith(".mjs")
                || a.contains("javascript") || a.contains("ecmascript")) {
            return KIND_JS;
        }
        if (path.endsWith(".css") || a.contains("text/css")) return KIND_CSS;
        if (path.endsWith(".svg")) return KIND_IMAGE_SVG;
        if (path.endsWith(".png")) return KIND_IMAGE_PNG;
        if (path.endsWith(".gif") || path.endsWith(".jpg")
                || path.endsWith(".jpeg") || path.endsWith(".webp")
                || path.endsWith(".ico") || path.endsWith(".bmp")
                || path.endsWith(".avif") || a.startsWith("image/")) {
            return KIND_IMAGE_GIF;
        }
        if (path.endsWith(".xml") || path.contains("/vast")
                || path.contains("vast.xml") || path.contains("/ima")
                || a.contains("xml")) {
            return KIND_VAST;
        }
        if (path.endsWith(".html") || path.endsWith(".htm")
                || a.contains("text/html")) {
            return KIND_HTML;
        }
        if (path.endsWith(".mp4") || path.endsWith(".webm")
                || path.endsWith(".mov") || path.endsWith(".m4v")
                || path.endsWith(".mp3") || path.endsWith(".ogg")
                || path.endsWith(".wav") || path.endsWith(".m4a")
                || a.startsWith("video/") || a.startsWith("audio/")) {
            return KIND_MEDIA;
        }
        if (path.endsWith(".woff") || path.endsWith(".woff2")
                || path.endsWith(".ttf") || path.endsWith(".otf")) {
            return KIND_FONT;
        }
        // Tracking pixels / beacons with no extension: a 1x1 image is the
        // most plausible answer and fires onload for Image() probes.
        if (path.endsWith("/pixel") || path.contains("/pixel/")
                || path.contains("/pixel.")
                || path.endsWith("/collect") || path.contains("/collect/")
                || path.endsWith("/tr")
                || path.endsWith("/beacon") || path.contains("/beacon/")
                || path.endsWith("/ping")) {
            return KIND_IMAGE_GIF;
        }
        return KIND_JSON;
    }

    private static final Pattern JSONP_CALLBACK =
            Pattern.compile("[A-Za-z_$][A-Za-z0-9_$.]*");

    /** JSONP callback name from the query, or null. Validated strictly so
     *  the surrogate body can never become arbitrary script. */
    static String jsonpCallback(String url) {
        try {
            String q = new URI(url).getQuery();
            if (q == null) return null;
            for (String pair : q.split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String key = pair.substring(0, eq);
                if (key.equals("callback") || key.equals("jsonp")
                        || key.equals("cb")) {
                    String val = pair.substring(eq + 1);
                    if (JSONP_CALLBACK.matcher(val).matches()) return val;
                    return null;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    // 1x1 transparent GIF (43 bytes) and PNG (67 bytes).
    private static final byte[] PIXEL_GIF = {
        0x47,0x49,0x46,0x38,0x39,0x61,0x01,0x00,0x01,0x00,(byte)0x80,0x00,
        0x00,0x00,0x00,0x00,(byte)0xFF,(byte)0xFF,(byte)0xFF,0x21,(byte)0xF9,
        0x04,0x01,0x00,0x00,0x00,0x00,0x2C,0x00,0x00,0x00,0x00,0x01,0x00,
        0x01,0x00,0x00,0x02,0x02,0x44,0x01,0x00,0x3B
    };
    private static final byte[] PIXEL_PNG = {
        (byte)0x89,0x50,0x4E,0x47,0x0D,0x0A,0x1A,0x0A,0x00,0x00,0x00,0x0D,
        0x49,0x48,0x44,0x52,0x00,0x00,0x00,0x01,0x00,0x00,0x00,0x01,0x08,
        0x06,0x00,0x00,0x00,0x1F,0x15,(byte)0xC4,(byte)0x89,0x00,0x00,0x00,
        0x0A,0x49,0x44,0x41,0x54,0x78,(byte)0x9C,0x63,0x00,0x01,0x00,0x00,
        0x05,0x00,0x01,0x0D,0x0A,0x2D,(byte)0xB4,0x00,0x00,0x00,0x00,0x49,
        0x45,0x4E,0x44,(byte)0xAE,0x42,0x60,(byte)0x82
    };

    private static final String BLANK_HTML =
            "<!doctype html><html><head><meta charset=\"utf-8\">"
            + "<title></title></head><body></body></html>";
    private static final String EMPTY_SVG =
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1\" "
            + "height=\"1\"></svg>";
    private static final String EMPTY_VAST =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<VAST version=\"3.0\"></VAST>";

    /**
     * Surrogate ad SDK script. Defines every global pages commonly probe
     * for, with working no-op APIs, so "did the ad library load?" checks
     * pass while no ad is ever fetched. Served only for blocked ad/tracker
     * requests, never for first-party content.
     */
    static final String JS_SURROGATE =
            "(function(){function n(){}"
            + "function slot(){var s={addService:function(){return s},"
            + "setTargeting:function(){return s},setCollapseEmptyDiv:function(){return s},"
            + "getSlotElementId:function(){return ''},getAdUnitPath:function(){return ''},"
            + "setCategoryExclusion:function(){return s}};return s}"
            + "if(!window.adsbygoogle){var a=[];a.loaded=true;"
            + "a.enable_page_level_ads=n;window.adsbygoogle=a}"
            + "if(!window.googletag){var pub={refresh:n,clear:n,enableSyncRendering:n,"
            + "collapseEmptyDivs:n,disableInitialLoad:n,enableSingleRequest:n,"
            + "setForceSafeFrame:n,updateCorrelator:n,setPublisherProvidedId:n,"
            + "setTargeting:function(){return pub},setCategoryExclusion:function(){return pub},"
            + "addEventListener:n,getTargeting:function(){return[]}};"
            + "var cmd=[];var cp=cmd.push;"
            + "cmd.push=function(){for(var i=0;i<arguments.length;i++){"
            + "var f=arguments[i];if(typeof f==='function'){try{f()}catch(e){}}}"
            + "return cp.apply(cmd,arguments)};"
            + "window.googletag={cmd:cmd,pubads:function(){return pub},"
            + "defineSlot:function(){return slot()},defineOutOfPageSlot:function(){return slot()},"
            + "display:n,enableServices:n,destroySlots:function(){return true},"
            + "setTargeting:function(){return window.googletag},"
            + "sizeMapping:function(){var b={addSize:function(){return b},"
            + "build:function(){return[]}};return b},"
            + "companionAds:function(){return{setRefreshUnfilledSlots:n,enableSyncLoading:n}},"
            + "content:function(){return{setContent:n}},getVersion:function(){return'1.0'}}}"
            + "window.dataLayer=window.dataLayer||[];"
            + "if(!window.gtag){window.gtag=function(){try{window.dataLayer.push(arguments)}catch(e){}}}"
            + "if(!window.ga){window.ga=function(){var c=arguments[arguments.length-1];"
            + "if(typeof c==='function'){try{c({get:function(){return''}})}catch(e){}}}}"
            + "if(!window.fbq){var q=function(){var c=arguments[arguments.length-1];"
            + "if(typeof c==='function'){try{c()}catch(e){}}};"
            + "q.queue=[];q.loaded=true;q.version='2.0';q.push=q;"
            + "window.fbq=q;window._fbq=window._fbq||q}"
            + "window.hj=window.hj||n;window.clarity=window.clarity||n;"
            + "window._paq=window._paq||[];"
            + "if(!window.mixpanel){window.mixpanel={track:n,identify:n,init:n,"
            + "register:n,alias:n,reset:n,people:{set:n},"
            + "get_distinct_id:function(){return''}}}"
            + "if(!window.amplitude){var amp={init:n,logEvent:n,setUserId:n,"
            + "setUserProperties:n,getInstance:function(){return amp}};"
            + "window.amplitude=amp}"
            + "if(!window.analytics){window.analytics={track:n,page:n,identify:n,"
            + "group:n,alias:n,load:n,initialize:true,"
            + "ready:function(f){if(typeof f==='function'){try{f()}catch(e){}}}}}"
            + "if(!window.pbjs){var que=[];var qp=que.push;"
            + "que.push=function(){for(var i=0;i<arguments.length;i++){"
            + "var f=arguments[i];if(typeof f==='function'){try{f()}catch(e){}}}"
            + "return qp.apply(que,arguments)};"
            + "window.pbjs={que:que,addAdUnits:n,setConfig:n,onEvent:n,offEvent:n,"
            + "processQueue:n,getAdserverTargeting:function(){return{}},"
            + "getHighestCpmBids:function(){return[]},"
            + "requestBids:function(o){if(o&&typeof o.bidsBackHandler==='function'){"
            + "setTimeout(function(){try{o.bidsBackHandler({})}catch(e){}},0)}}}}"
            + "window.google=window.google||{};"
            + "if(!window.google.ima){var ima={"
            + "AdDisplayContainer:function(){this.initialize=n;this.destroy=n},"
            + "AdsLoader:function(){this.addEventListener=n;this.requestAds=n;"
            + "this.contentComplete=n;this.destroy=n;this.getSettings=function(){return{setAutoPlayAdBreaks:n,setLocale:n}}},"
            + "AdsRequest:function(){},ImaSdkSettings:function(){this.setLocale=n},"
            + "AdsManagerLoadedEvent:{Type:{ADS_MANAGER_LOADED:'adsManagerLoaded'}},"
            + "AdErrorEvent:{Type:{AD_ERROR:'adError'}},"
            + "AdEvent:{Type:{LOADED:'loaded',STARTED:'started',COMPLETE:'complete',"
            + "ALL_ADS_COMPLETED:'allAdsCompleted',CONTENT_PAUSE_REQUESTED:'contentPauseRequested',"
            + "CONTENT_RESUME_REQUESTED:'contentResumeRequested'}},"
            + "ViewMode:{NORMAL:'normal',FULLSCREEN:'fullscreen'}};"
            + "window.google.ima=ima}"
            + "if(typeof window.canRunAds==='undefined'){window.canRunAds=true}"
            + "})();";

    private static WebResourceResponse response(String mime, String encoding,
                                                byte[] body) {
        Map<String, String> headers = new HashMap<String, String>();
        // Real ad servers send CORS headers; without them a cross-origin
        // fetch/XHR probe rejects even on HTTP 200, which is exactly what
        // detection scripts check. No identifying headers are added.
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Cache-Control", "public, max-age=3600");
        return new WebResourceResponse(mime, encoding, 200, "OK", headers,
                new ByteArrayInputStream(body));
    }

    private static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            return new byte[0];
        }
    }

    /** Build the surrogate response for a blocked URL. Never null. */
    static WebResourceResponse surrogate(String url, String accept) {
        switch (classify(url, accept)) {
            case KIND_JS:
                return response("text/javascript", "utf-8", utf8(JS_SURROGATE));
            case KIND_CSS:
                return response("text/css", "utf-8", utf8("/* */"));
            case KIND_IMAGE_PNG:
                return response("image/png", null, PIXEL_PNG);
            case KIND_IMAGE_SVG:
                return response("image/svg+xml", "utf-8", utf8(EMPTY_SVG));
            case KIND_IMAGE_GIF:
                return response("image/gif", null, PIXEL_GIF);
            case KIND_HTML:
                return response("text/html", "utf-8", utf8(BLANK_HTML));
            case KIND_VAST:
                return response("application/xml", "utf-8", utf8(EMPTY_VAST));
            case KIND_MEDIA:
                return response("video/mp4", null, new byte[0]);
            case KIND_FONT:
                return response("font/woff2", null, new byte[0]);
            case KIND_JSON:
            default: {
                String cb = jsonpCallback(url);
                if (cb != null) {
                    return response("text/javascript", "utf-8",
                            utf8(cb + "({});"));
                }
                return response("application/json", "utf-8", utf8("{}"));
            }
        }
    }

    /**
     * Main entry point for shouldInterceptRequest.
     *
     * @return a plausible surrogate response if the request is an ad or
     *         tracker subresource, or null to let the request load normally.
     *         Main-frame navigations are never intercepted (typing an ad
     *         host into the address bar must not blank-page, and a blocked
     *         main frame is the most detectable outcome of all).
     */
    public static WebResourceResponse shouldIntercept(String url,
                                                      boolean isMainFrame,
                                                      String acceptHeader) {
        if (isMainFrame || url == null) return null;
        if (!isAd(url)) return null;
        BLOCKED.incrementAndGet();
        return surrogate(url, acceptHeader);
    }

    /** Convenience overload taking the WebResourceRequest directly. */
    public static WebResourceResponse shouldIntercept(WebResourceRequest request) {
        if (request == null) return null;
        String accept = null;
        try {
            Map<String, String> headers = request.getRequestHeaders();
            if (headers != null) {
                accept = headers.get("Accept");
                if (accept == null) accept = headers.get("accept");
            }
        } catch (Exception ignored) { }
        return shouldIntercept(request.getUrl().toString(),
                request.isForMainFrame(), accept);
    }

    // ------------------------------------------------------------------
    // Injected JS layer
    // ------------------------------------------------------------------

    /**
     * Cosmetic CSS. Two groups:
     * - Bait/slot elements (.adsbygoogle, .ad-banner, GPT slot divs, ...):
     *   collapsed to zero height but kept in the DOM with display intact.
     *   Removing them or display:none is precisely what bait detection
     *   measures; the JS below spoofs their geometry/computed style so the
     *   collapse is invisible to those reads. Tradeoff: a site reading
     *   e.g. elementFromPoint or IntersectionObserver at the slot position
     *   could still notice; spoofing those too would break real layout
     *   code, so they are deliberately left alone.
     * - Known ad containers/widgets and ad iframes: display:none.
     * The style element itself is readable via document.styleSheets; any
     * cosmetic CSS is. It carries no id/class marker.
     */
    private static final String COSMETIC_CSS =
            ".adsbygoogle,.ad-banner,.adsbox,.ad-slot,.ad-placeholder,"
            + ".pub_300x250,.pub_300x600,.pub_728x90,.text-ad,.textAd,"
            + ".text_ad,.text_ads,.text-ads,.banner-ad,.ad-container,"
            + ".ad-wrapper,.adunit,.ad-unit,.google-auto-placed,"
            + "[id^='div-gpt-ad']"
            + "{height:0!important;min-height:0!important;max-height:0!important;"
            + "margin-top:0!important;margin-bottom:0!important;"
            + "padding-top:0!important;padding-bottom:0!important;"
            + "border:0!important;overflow:hidden!important}"
            + "[id^='google_ads_iframe'],[id^='google_ads_anchor'],"
            + "[id^='taboola-'],.trc_related_container,.OUTBRAIN,"
            + "[data-widget-id^='taboola'],[id^='mgid'],.mgid-widget,"
            + "[id^='revcontent'],.revcontent,"
            + "iframe[src*='doubleclick'],iframe[src*='googlesyndication'],"
            + "iframe[src*='amazon-adsystem'],iframe[src*='criteo'],"
            + "iframe[src*='taboola'],iframe[src*='outbrain'],"
            + "iframe[src*='adservice'],.adsbygoogle>iframe"
            + "{display:none!important}";

    /**
     * Full anti-detection script. Evaluate in onPageStarted and again in
     * onPageFinished; it is idempotent (second run only re-applies
     * cosmetic hiding/bait marking). WebView cannot inject at true
     * document-start like an extension, so a head inline script may run
     * before this; the network surrogates cover those probes. If the app
     * ever bundles AndroidX WebKit, WebViewCompat.addDocumentStartJavaScript
     * with this same string closes that gap.
     */
    public static String injectJs() { return INJECT_JS; }

    /**
     * Cosmetic-only script (CSS + bait marking), safe to evaluate any
     * number of times, e.g. after SPA route changes. injectJs already
     * includes this plus a MutationObserver, so this is only needed if
     * the full script was not injected.
     */
    public static String cosmeticJs() { return COSMETIC_JS; }

    private static final String COSMETIC_JS =
            "(function(){try{"
            + "var css=\"" + COSMETIC_CSS + "\";"
            + "var styles=document.getElementsByTagName('style');var found=false;"
            + "for(var i=0;i<styles.length;i++){var t=styles[i].textContent||'';"
            + "if(t.indexOf('.adsbygoogle')>=0&&t.indexOf('max-height:0')>=0){found=true;break}}"
            + "if(!found){var st=document.createElement('style');st.textContent=css;"
            + "(document.head||document.documentElement).appendChild(st)}"
            + "var list=document.querySelectorAll('ins.adsbygoogle');"
            + "for(var j=0;j<list.length;j++){var ins=list[j];"
            + "if(!ins.getAttribute('data-ad-status'))ins.setAttribute('data-ad-status','filled');"
            + "if(!ins.querySelector('iframe')){var f=document.createElement('iframe');"
            + "f.setAttribute('src','about:blank');f.setAttribute('width','300');"
            + "f.setAttribute('height','250');"
            + "f.style.cssText='border:0;width:300px;height:250px;';"
            + "ins.appendChild(f)}}"
            + "}catch(e){}})();";

    private static final String INJECT_JS =
            "(function(){'use strict';"
            + "var W=window,D=document;"
            + "function noop(){}"
            + "function safe(fn){try{return fn()}catch(e){}}"
            // Idempotency guard: non-enumerable, innocuous name. Any marker
            // is in principle fingerprintable; this is the minimum needed
            // to avoid double-wrapping fetch/XHR on re-injection.
            + "if(W.__gsx){safe(function(){if(W.__gsx.apply)W.__gsx.apply()});return}"
            // --- Function.prototype.toString spoof for our wrappers ---
            + "var nativeMap=safe(function(){return new WeakMap()})||null;"
            + "var origToString=Function.prototype.toString;"
            + "function markNative(fn,name){if(nativeMap&&fn){safe(function(){"
            + "nativeMap.set(fn,'function '+(name||fn.name||'')+'() { [native code] }')})}return fn}"
            + "safe(function(){var ts=function(){"
            + "if(nativeMap&&nativeMap.has(this))return nativeMap.get(this);"
            + "return origToString.call(this)};"
            + "markNative(ts,'toString');Function.prototype.toString=ts});"
            // --- Ad globals (only if the site has not defined them) ---
            + "safe(function(){"
            + "function slot(){var s={addService:function(){return s},"
            + "setTargeting:function(){return s},setCollapseEmptyDiv:function(){return s},"
            + "getSlotElementId:function(){return''},getAdUnitPath:function(){return''},"
            + "setCategoryExclusion:function(){return s}};return s}"
            + "if(!W.adsbygoogle){var a=[];a.loaded=true;a.enable_page_level_ads=noop;"
            + "W.adsbygoogle=a}"
            + "if(!W.googletag){var pub={refresh:noop,clear:noop,enableSyncRendering:noop,"
            + "collapseEmptyDivs:noop,disableInitialLoad:noop,enableSingleRequest:noop,"
            + "setForceSafeFrame:noop,updateCorrelator:noop,setPublisherProvidedId:noop,"
            + "setTargeting:function(){return pub},setCategoryExclusion:function(){return pub},"
            + "addEventListener:noop,getTargeting:function(){return[]}};"
            + "var cmd=[];var cp=cmd.push;"
            + "cmd.push=function(){for(var i=0;i<arguments.length;i++){var f=arguments[i];"
            + "if(typeof f==='function'){try{f()}catch(e){}}}return cp.apply(cmd,arguments)};"
            + "W.googletag={cmd:cmd,pubads:function(){return pub},"
            + "defineSlot:function(){return slot()},defineOutOfPageSlot:function(){return slot()},"
            + "display:noop,enableServices:noop,destroySlots:function(){return true},"
            + "setTargeting:function(){return W.googletag},"
            + "sizeMapping:function(){var b={addSize:function(){return b},"
            + "build:function(){return[]}};return b},"
            + "companionAds:function(){return{setRefreshUnfilledSlots:noop,enableSyncLoading:noop}},"
            + "content:function(){return{setContent:noop}},getVersion:function(){return'1.0'}}}"
            + "W.dataLayer=W.dataLayer||[];"
            + "if(!W.gtag){W.gtag=function(){try{W.dataLayer.push(arguments)}catch(e){}}}"
            + "if(!W.ga){W.ga=function(){var c=arguments[arguments.length-1];"
            + "if(typeof c==='function'){try{c({get:function(){return''}})}catch(e){}}}}"
            + "if(!W.fbq){var q=function(){var c=arguments[arguments.length-1];"
            + "if(typeof c==='function'){try{c()}catch(e){}}};"
            + "q.queue=[];q.loaded=true;q.version='2.0';q.push=q;W.fbq=q;W._fbq=W._fbq||q}"
            + "W.hj=W.hj||noop;W.clarity=W.clarity||noop;W._paq=W._paq||[];"
            + "if(!W.mixpanel){W.mixpanel={track:noop,identify:noop,init:noop,register:noop,"
            + "alias:noop,reset:noop,people:{set:noop},get_distinct_id:function(){return''}}}"
            + "if(!W.amplitude){var amp={init:noop,logEvent:noop,setUserId:noop,"
            + "setUserProperties:noop,getInstance:function(){return amp}};W.amplitude=amp}"
            + "if(!W.analytics){W.analytics={track:noop,page:noop,identify:noop,group:noop,"
            + "alias:noop,load:noop,initialize:true,"
            + "ready:function(f){if(typeof f==='function'){try{f()}catch(e){}}}}}"
            + "if(!W.pbjs){var que=[];var qp=que.push;"
            + "que.push=function(){for(var i=0;i<arguments.length;i++){var f=arguments[i];"
            + "if(typeof f==='function'){try{f()}catch(e){}}}return qp.apply(que,arguments)};"
            + "W.pbjs={que:que,addAdUnits:noop,setConfig:noop,onEvent:noop,offEvent:noop,"
            + "processQueue:noop,getAdserverTargeting:function(){return{}},"
            + "getHighestCpmBids:function(){return[]},"
            + "requestBids:function(o){if(o&&typeof o.bidsBackHandler==='function'){"
            + "setTimeout(function(){try{o.bidsBackHandler({})}catch(e){}},0)}}}}"
            + "W.google=W.google||{};"
            + "if(!W.google.ima){W.google.ima={"
            + "AdDisplayContainer:function(){this.initialize=noop;this.destroy=noop},"
            + "AdsLoader:function(){this.addEventListener=noop;this.requestAds=noop;"
            + "this.contentComplete=noop;this.destroy=noop;"
            + "this.getSettings=function(){return{setAutoPlayAdBreaks:noop,setLocale:noop}}},"
            + "AdsRequest:function(){},ImaSdkSettings:function(){this.setLocale=noop},"
            + "AdsManagerLoadedEvent:{Type:{ADS_MANAGER_LOADED:'adsManagerLoaded'}},"
            + "AdErrorEvent:{Type:{AD_ERROR:'adError'}},"
            + "AdEvent:{Type:{LOADED:'loaded',STARTED:'started',COMPLETE:'complete',"
            + "ALL_ADS_COMPLETED:'allAdsCompleted',CONTENT_PAUSE_REQUESTED:'contentPauseRequested',"
            + "CONTENT_RESUME_REQUESTED:'contentResumeRequested'}},"
            + "ViewMode:{NORMAL:'normal',FULLSCREEN:'fullscreen'}}}"
            // Classic BlockAdBlock bait flag: ads.js sets canRunAds=true;
            // pre-setting it makes the check pass even if bait never loads.
            + "if(typeof W.canRunAds==='undefined'){W.canRunAds=true}"
            + "});"
            // --- Bait element recognition ---
            + "var BAIT_RE=/(^|[\\s_-])(adsbygoogle|ad-banner|adsbox|ad-slot|ad-placeholder|"
            + "pub_300x250|pub_300x600|pub_728x90|text-ad|textAd|text_ad|text_ads|text-ads|"
            + "banner-ad|ad-container|ad-wrapper|adunit|ad-unit|google-auto-placed|"
            + "div-gpt-ad)([\\s_-]|$)/;"
            + "function classId(el){var c='';try{c=(el.className&&el.className.baseVal!==undefined)"
            + "?el.className.baseVal:(el.className||'')}catch(e){}"
            + "return ' '+c+' '+(el.id||'')+' '}"
            + "function isBaitShallow(el){try{return !!el&&el.nodeType===1&&BAIT_RE.test(classId(el))}"
            + "catch(e){return false}}"
            + "function isBait(el){try{if(!el||el.nodeType!==1)return false;"
            + "if(isBaitShallow(el))return true;"
            // iframe/ins inside a bait slot: filled-ad checks measure these.
            + "if((el.tagName==='IFRAME'||el.tagName==='INS')&&el.parentElement"
            + "&&isBaitShallow(el.parentElement))return true;"
            + "return false}catch(e){return false}}"
            + "function fakeSize(el){var s=classId(el);"
            + "var m=s.match(/(\\d{2,4})x(\\d{2,4})/);"
            + "if(m)return{w:+m[1],h:+m[2]};"
            + "if(/728|leaderboard/i.test(s))return{w:728,h:90};"
            + "if(/halfpage/i.test(s))return{w:300,h:600};"
            + "return{w:300,h:250}}"
            // --- Geometry spoof: only when the real value reads as
            // collapsed (~0) and only for bait elements. A bait slot with
            // real reserved size reports its real size. ---
            + "safe(function(){var proto=HTMLElement.prototype;"
            + "['offsetHeight','offsetWidth','clientHeight','clientWidth'].forEach(function(prop){"
            + "var desc=Object.getOwnPropertyDescriptor(proto,prop);"
            + "if(!desc||!desc.get||!desc.configurable)return;"
            + "var orig=desc.get;"
            + "var getter=function(){var v=0;try{v=orig.call(this)}catch(e){}"
            + "if((!v||v<2)&&isBait(this)){var f=fakeSize(this);"
            + "return prop.indexOf('Height')>=0?f.h:f.w}return v};"
            + "markNative(getter,'get '+prop);"
            + "Object.defineProperty(proto,prop,{get:getter,configurable:true,"
            + "enumerable:desc.enumerable})});"
            + "var opDesc=Object.getOwnPropertyDescriptor(proto,'offsetParent');"
            + "if(opDesc&&opDesc.get&&opDesc.configurable){var opOrig=opDesc.get;"
            + "var opGetter=function(){var v=null;try{v=opOrig.call(this)}catch(e){}"
            + "if(!v&&isBait(this)&&D.body)return D.body;return v};"
            + "markNative(opGetter,'get offsetParent');"
            + "Object.defineProperty(proto,'offsetParent',{get:opGetter,configurable:true,"
            + "enumerable:opDesc.enumerable})}});"
            + "safe(function(){var orig=Element.prototype.getBoundingClientRect;"
            + "var wrapped=function(){var r=orig.call(this);"
            + "try{if((!r||r.height<2)&&isBait(this)){var f=fakeSize(this);"
            + "var x=r?r.left:0,y=r?r.top:0;"
            + "if(typeof DOMRect!=='undefined')return new DOMRect(x,y,f.w,f.h);"
            + "return{x:x,y:y,left:x,top:y,right:x+f.w,bottom:y+f.h,width:f.w,height:f.h,"
            + "toJSON:function(){return{}}}}}catch(e){}return r};"
            + "markNative(wrapped,'getBoundingClientRect');"
            + "Element.prototype.getBoundingClientRect=wrapped});"
            // --- Computed-style spoof for bait elements ---
            + "safe(function(){var orig=W.getComputedStyle;"
            + "var wrapped=function(el,pseudo){var st=orig.call(W,el,pseudo);"
            + "try{if(el&&isBait(el)&&typeof Proxy!=='undefined'){var f=fakeSize(el);"
            + "var fake={display:'block',visibility:'visible',opacity:'1',"
            + "height:f.h+'px',width:f.w+'px'};"
            + "return new Proxy(st,{get:function(t,p){"
            + "if(Object.prototype.hasOwnProperty.call(fake,p))return fake[p];"
            + "if(p==='getPropertyValue'){return function(name){"
            + "if(Object.prototype.hasOwnProperty.call(fake,name))return fake[name];"
            + "return t.getPropertyValue(name)}}"
            + "var v=t[p];return typeof v==='function'?v.bind(t):v}})}}catch(e){}"
            + "return st};"
            + "markNative(wrapped,'getComputedStyle');W.getComputedStyle=wrapped});"
            // --- Cosmetic CSS + bait marking ---
            + "var CSS=\"" + COSMETIC_CSS + "\";"
            + "function ensureCss(){safe(function(){"
            + "var styles=D.getElementsByTagName('style');"
            + "for(var i=0;i<styles.length;i++){var t=styles[i].textContent||'';"
            + "if(t.indexOf('.adsbygoogle')>=0&&t.indexOf('max-height:0')>=0)return}"
            + "var st=D.createElement('style');st.textContent=CSS;"
            + "(D.head||D.documentElement).appendChild(st)})}"
            + "function markBait(){safe(function(){"
            + "var list=D.querySelectorAll('ins.adsbygoogle');"
            + "for(var i=0;i<list.length;i++){var ins=list[i];"
            + "if(!ins.getAttribute('data-ad-status'))"
            + "ins.setAttribute('data-ad-status','filled');"
            + "if(!ins.querySelector('iframe')){var f=D.createElement('iframe');"
            + "f.setAttribute('src','about:blank');f.setAttribute('width','300');"
            + "f.setAttribute('height','250');"
            + "f.style.cssText='border:0;width:300px;height:250px;';"
            + "ins.appendChild(f)}}})}"
            + "function applyCosmetic(){ensureCss();markBait();"
            + "if(typeof scanOverlays==='function')scanOverlays()}"
            // --- Network probe wraps: known ad-probe patterns only.
            // The Java surrogate layer already answers these preserving the
            // URL; these wraps are a second line if a probe is issued in a
            // way interception misses. Narrow patterns keep normal site
            // traffic on the original functions. ---
            + "var PROBE_RE=/(adsbygoogle|pagead|show_ads|canrunads|doubleclick|"
            + "googlesyndication|googleadservices|gpt\\.js|\\/ads\\.js|adframe|"
            + "adservice|prebid|pubads|fundingchoices)/i;"
            + "function isProbe(u){try{return PROBE_RE.test(String(u||''))}catch(e){return false}}"
            + "safe(function(){if(!W.fetch)return;var orig=W.fetch;"
            + "var wrapped=function(input){try{var u=(typeof input==='string')"
            + "?input:((input&&input.url)||'');"
            + "if(isProbe(u)){return Promise.resolve(new Response('{}',"
            + "{status:200,statusText:'OK',headers:{'Content-Type':'application/json',"
            + "'Access-Control-Allow-Origin':'*'}}))}}catch(e){}"
            + "return orig.apply(W,arguments)};"
            + "markNative(wrapped,'fetch');W.fetch=wrapped});"
            + "safe(function(){var X=W.XMLHttpRequest;if(!X||!X.prototype)return;"
            + "var urls=safe(function(){return new WeakMap()})||null;"
            + "var origOpen=X.prototype.open,origSend=X.prototype.send;"
            + "var open=function(method,url){try{if(urls)urls.set(this,String(url||''))}catch(e){}"
            + "return origOpen.apply(this,arguments)};"
            + "markNative(open,'open');X.prototype.open=open;"
            + "var send=function(){var xhr=this;var u=urls?urls.get(xhr):'';"
            + "try{if(u&&isProbe(u)){setTimeout(function(){safe(function(){"
            + "Object.defineProperty(xhr,'readyState',{value:4,configurable:true});"
            + "Object.defineProperty(xhr,'status',{value:200,configurable:true});"
            + "Object.defineProperty(xhr,'statusText',{value:'OK',configurable:true});"
            + "Object.defineProperty(xhr,'responseText',{value:'{}',configurable:true});"
            + "Object.defineProperty(xhr,'response',{value:'{}',configurable:true});"
            + "Object.defineProperty(xhr,'responseURL',{value:u,configurable:true});"
            + "['readystatechange','load','loadend'].forEach(function(name){"
            + "var ev;try{ev=new Event(name)}catch(e){ev=D.createEvent('Event');"
            + "ev.initEvent(name,false,false)}xhr.dispatchEvent(ev)})})},0);"
            + "return}}catch(e){}return origSend.apply(this,arguments)};"
            + "markNative(send,'send');X.prototype.send=send});"
            + "safe(function(){if(!navigator.sendBeacon)return;"
            + "var orig=navigator.sendBeacon.bind(navigator);"
            + "var wrapped=function(u){try{if(isProbe(u))return true}catch(e){}"
            + "return orig(u,arguments[1])};"
            + "markNative(wrapped,'sendBeacon');navigator.sendBeacon=wrapped});"
            // Image() probe: swap probe-pattern srcs for a 1x1 data GIF so
            // onload fires. Tradeoff: reading img.src back reveals the data
            // URL, whereas the network surrogate preserves the URL; the
            // pattern list is narrow so this only affects probe-shaped
            // images, where a fired onload matters more.
            + "safe(function(){var proto=HTMLImageElement.prototype;"
            + "var desc=Object.getOwnPropertyDescriptor(proto,'src');"
            + "if(!desc||!desc.set||!desc.configurable)return;"
            + "var origSet=desc.set;"
            + "var setter=function(v){try{if(isProbe(v)){return origSet.call(this,"
            + "'data:image/gif;base64,R0lGODlhAQABAIAAAP///////yH5BAEKAAEALAAAAAABAAEAAAICTAEAOw==')}}"
            + "catch(e){}return origSet.call(this,v)};"
            + "markNative(setter,'set src');"
            + "Object.defineProperty(proto,'src',{get:desc.get,set:setter,"
            + "configurable:true,enumerable:desc.enumerable})});"
            // Script onerror flags: swallow error events from ad scripts in
            // the capture phase so site handlers never see a failed load.
            // (Normally the surrogate loads fine and no error fires at all.)
            + "safe(function(){W.addEventListener('error',function(e){"
            + "try{var t=e&&e.target;"
            + "if(t&&t.tagName==='SCRIPT'&&isProbe(t.src||'')){"
            + "e.stopPropagation();e.preventDefault()}}catch(err){}},true)});"
            + "/* Click-ad traps: popunder/popups, overlay click-traps and"
            + "redirect hijacks triggered by clicking the video/player. */"
            + "var AD_NAV_RE=/(adtng|twinrdengine|\\/creatives\\/|\\/creative\\/|adcreative|preroll|pre-roll|midroll|postroll|\\/instream|\\/vast\\/|vast\\.xml|popunder|onclickads|monetag|highperformanceformat|profitablecpmgate|effectivecpmnetwork|adsterra|hilltopads|clickadu|propellerads|juicyads|popads|popcash|exoclick|tsyndicate|realsrv|magsrv|orbsrv|chnsrv|adplsr|dtscout|doubleclick|googlesyndication|googleadservices|adnxs|criteo|taboola|outbrain|mgid|revcontent|smartadserver|serving-sys|flashtalking|sizmek|innovid|spotxchange|springserve|aniview|vidazoo|connatix|teads|yieldmo|gumgum|primis|venatus|setupad|adpushup|ezoic|livecam|live-cam|stripchat|bongacams|chaturbate|camsoda)/i;"
            + "function isAdNav(u){try{return AD_NAV_RE.test(String(u||''))}catch(e){return false}}"
            + "var reportCounts={};"
            + "function reportBlocked(kind,u){try{reportCounts[kind]=(reportCounts[kind]||0)+1;"
            + "if(reportCounts[kind]>20)return;"
            + "if(W.GlideBridge&&GlideBridge.reportBlocked)GlideBridge.reportBlocked(kind,String(u||''))}catch(e){}}"
            + "function fakeWindow(){var loc={assign:function(x){reportBlocked('popup-redirect',x)},"
            + "replace:function(x){reportBlocked('popup-redirect',x)},reload:noop,"
            + "toString:function(){return 'about:blank'}};"
            + "try{Object.defineProperty(loc,'href',{get:function(){return 'about:blank'},"
            + "set:function(x){reportBlocked('popup-redirect',x)},configurable:true})}catch(e){}"
            + "var fw={closed:false,opener:W,name:'',focus:noop,blur:noop,"
            + "close:function(){fw.closed=true},postMessage:noop,alert:noop,"
            + "confirm:function(){return false},prompt:function(){return null},print:noop,"
            + "moveTo:noop,resizeTo:noop,scrollTo:noop,location:loc,"
            + "document:{write:noop,writeln:noop,open:function(){return fw.document},"
            + "close:noop,body:null,documentElement:null,location:loc}};"
            + "fw.self=fw;fw.window=fw;fw.top=fw;fw.parent=fw;fw.frames=fw;return fw}"
            + "var lastClick={t:0,href:'',onVideo:false};"
            + "safe(function(){D.addEventListener('click',function(e){try{"
            + "var el=e.target,a=null,n=el;"
            + "while(n&&n!==D){if(n.tagName==='A'&&n.href){a=n;break}n=n.parentElement}"
            + "var onVideo=false;n=el;"
            + "while(n&&n!==D){if(n.tagName==='VIDEO'||/video|player|jw-|vjs-|plyr|dplayer|artplayer/i.test(classId(n))){onVideo=true;break}n=n.parentElement}"
            + "lastClick={t:Date.now(),href:a?a.href:'',onVideo:onVideo};"
            + "if(a&&isAdNav(a.href)){e.preventDefault();e.stopPropagation();"
            + "if(e.stopImmediatePropagation)e.stopImmediatePropagation();"
            + "reportBlocked('ad-link',a.href);return}"
            + "if(a&&a.href&&a.href.indexOf('http')===0){"
            + "try{var au=new URL(a.href);"
            + "var hasMedia=a.querySelector&&a.querySelector('img,video,button,input,svg');"
            + "if(au.host!==location.host&&!(a.textContent||'').trim()&&!hasMedia){"
            + "e.preventDefault();e.stopPropagation();"
            + "reportBlocked('overlay-link',a.href)}}catch(err){}}"
            + "}catch(err){}},true)});"
            + "safe(function(){var origOpen=W.open;"
            + "var wrapped=function(u){try{var url=u?String(u):'';"
            + "if(!url||url==='about:blank'){reportBlocked('popup-blank',url);return fakeWindow()}"
            + "var abs=url;try{abs=new URL(url,location.href).href}catch(e){}"
            + "if(isAdNav(abs)){reportBlocked('popup',abs);return fakeWindow()}"
            + "var host='';try{host=new URL(abs).host}catch(e){}"
            + "var recent=Date.now()-lastClick.t<1500;"
            + "var fromRealLink=recent&&lastClick.href&&abs===lastClick.href;"
            + "if(host&&host!==location.host&&!fromRealLink){"
            + "reportBlocked(lastClick.onVideo?'popup-video-click':'popup-cross-origin',abs);"
            + "return fakeWindow()}"
            + "if(W.GlideBridge&&GlideBridge.openTab){GlideBridge.openTab(abs);return fakeWindow()}"
            + "}catch(e){}"
            + "return origOpen?origOpen.apply(W,arguments):fakeWindow()};"
            + "markNative(wrapped,'open');W.open=wrapped});"
            + "safe(function(){var origAdd=W.addEventListener;"
            + "var wrapped=function(type,listener,options){"
            + "if(type==='beforeunload'||type==='unload'){"
            + "reportBlocked('beforeunload-trap',location.href);return}"
            + "return origAdd.call(W,type,listener,options)};"
            + "markNative(wrapped,'addEventListener');W.addEventListener=wrapped;"
            + "try{Object.defineProperty(W,'onbeforeunload',"
            + "{get:function(){return null},"
            + "set:function(){reportBlocked('beforeunload-trap',location.href)},"
            + "configurable:true})}catch(e){}});"
            + "safe(function(){['assign','replace'].forEach(function(m){try{"
            + "var orig=location[m];if(!orig)return;"
            + "var wrapped=function(u){try{var abs=new URL(String(u),location.href).href;"
            + "if(isAdNav(abs)){reportBlocked('redirect',abs);return}}catch(e){}"
            + "return orig.call(location,u)};"
            + "markNative(wrapped,m);location[m]=wrapped}catch(e){}})});"
            + "safe(function(){D.addEventListener('submit',function(e){try{"
            + "var f=e.target;if(f&&f.action&&isAdNav(f.action)){"
            + "e.preventDefault();e.stopPropagation();reportBlocked('ad-form',f.action)}"
            + "}catch(err){}},true)});"
            + "var CONTROL_RE=/(control|play|pause|seek|progress|volume|fullscreen|full-screen|settings|quality|speed|subtitle|caption|mute|unmute|jw-|vjs-|plyr|video-js|fp-|dplayer|artplayer|mejs|shaka|bitmovin|theoplayer)/i;"
            + "function scanOverlays(){safe(function(){"
            + "var videos=D.querySelectorAll('video');if(!videos||!videos.length)return;"
            + "for(var vi=0;vi<videos.length;vi++){var v=videos[vi],vr;"
            + "try{vr=v.getBoundingClientRect()}catch(e){continue}"
            + "if(!vr||vr.width<80||vr.height<60)continue;"
            + "var pts=[[0.5,0.5],[0.25,0.25],[0.75,0.25],[0.25,0.75],[0.75,0.75]];"
            + "var seen=[];"
            + "for(var pi=0;pi<pts.length;pi++){"
            + "var stack=null;"
            + "try{stack=D.elementsFromPoint(vr.left+vr.width*pts[pi][0],"
            + "vr.top+vr.height*pts[pi][1])}catch(e){}"
            + "if(!stack)continue;"
            + "for(var si=0;si<stack.length;si++){var el=stack[si];"
            + "if(el===v)break;"
            + "if(seen.indexOf(el)>=0)continue;seen.push(el);"
            + "try{"
            + "if(!el||el.nodeType!==1)continue;"
            + "if(el.contains&&el.contains(v))continue;"
            + "if(v.contains&&v.contains(el))continue;"
            + "if(el.dataset&&el.dataset.glideTrap)continue;"
            + "var ci=classId(el);"
            + "if(CONTROL_RE.test(ci))continue;"
            + "if(el.querySelector&&el.querySelector('button,input,select,video'))continue;"
            + "var r=el.getBoundingClientRect();"
            + "if(!r||r.width<vr.width*0.6||r.height<vr.height*0.6)continue;"
            + "var ox=Math.max(0,Math.min(r.right,vr.right)-Math.max(r.left,vr.left));"
            + "var oy=Math.max(0,Math.min(r.bottom,vr.bottom)-Math.max(r.top,vr.top));"
            + "if(ox<vr.width*0.6||oy<vr.height*0.6)continue;"
            + "var cs=null;try{cs=W.getComputedStyle(el)}catch(e){}"
            + "if(cs&&cs.position!=='absolute'&&cs.position!=='fixed')continue;"
            + "var href=(el.tagName==='A'&&el.href)?el.href:"
            + "((el.tagName==='IFRAME'&&el.src)?el.src:'');"
            + "var text=(el.textContent||'').trim();"
            + "var transparent=!cs||cs.backgroundColor==='transparent'||"
            + "cs.backgroundColor==='rgba(0, 0, 0, 0)'||"
            + "parseFloat(cs.opacity||'1')<0.05;"
            + "if(isAdNav(href)||isAdNav(ci)||transparent||!text){"
            + "el.style.pointerEvents='none';"
            + "if(el.dataset)el.dataset.glideTrap='1';"
            + "reportBlocked('overlay-trap',href||ci.trim())}"
            + "}catch(e){}}}"
            + "}})}"
            + "safe(function(){setInterval(scanOverlays,2000)});"
            // --- Apply now and keep applying for SPA/lazy content ---
            + "applyCosmetic();"
            + "safe(function(){D.addEventListener('DOMContentLoaded',applyCosmetic)});"
            + "safe(function(){W.addEventListener('load',applyCosmetic)});"
            + "safe(function(){if(typeof MutationObserver==='undefined')return;"
            + "var pending=false;"
            + "var obs=new MutationObserver(function(muts){"
            + "for(var i=0;i<muts.length;i++){if(muts[i].addedNodes.length){"
            + "if(!pending){pending=true;setTimeout(function(){pending=false;"
            + "applyCosmetic()},300)}break}}});"
            + "var root=D.documentElement||D;"
            + "obs.observe(root,{childList:true,subtree:true})});"
            + "safe(function(){Object.defineProperty(W,'__gsx',"
            + "{value:{apply:applyCosmetic},enumerable:false,configurable:true})});"
            + "})();";
}
