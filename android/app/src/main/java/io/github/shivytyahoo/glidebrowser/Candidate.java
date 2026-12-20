package io.github.shivytyahoo.glidebrowser;

import java.net.URL;

/** A stream found while sniffing a page. */
public final class Candidate {
    public static final int TYPE_HLS = 1;
    public static final int TYPE_DASH = 2;
    public static final int TYPE_DIRECT = 3;

    /** Background probe has not finished yet. */
    public static final int PROBE_UNKNOWN = 0;
    /** Probe proved this is a real, downloadable video stream. */
    public static final int PROBE_VERIFIED = 1;
    /**
     * Probe could not prove anything either way (403, timeout, DNS,
     * unknown size/duration). The candidate stays visible and
     * downloadable, ranked below verified ones: a failed probe must
     * never hide the download chip for a video that is playing.
     */
    public static final int PROBE_INCONCLUSIVE = 2;
    /**
     * Probe (or the URL itself) proved this is not the main video:
     * ad/sample/live-cam, live or tiny playlist, tiny/short file.
     * Only hard-rejected candidates are excluded from the chip and
     * from download selection.
     */
    public static final int PROBE_REJECTED = 3;

    public final String url;
    public final int type;
    public final String pageUrl;
    public final String userAgent;
    public final String cookie;
    /** Sniffed from a playing &lt;video&gt; element, not just the network. */
    public volatile boolean fromVideoElement;
    public volatile int probeState = PROBE_UNKNOWN;
    public volatile String probeNote = "not probed yet";
    /** This stream feeds the currently playing <video> element. */
    public volatile boolean boundToPlaying;
    /** Why it is bound (exact src / variant / segment activity / duration). */
    public volatile String bindNote = "";
    public volatile long lastSeenMs;
    /** HLS variant playlist URLs found by the probe (master only). */
    public final java.util.Set<String> variantUrls =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    public volatile int height;
    public volatile long sizeBytes = -1;
    public volatile long durationMs = -1;

    // Kept for compatibility with older call sites.
    public volatile boolean verified;
    public volatile boolean rejected;
    /** Diagnostics already logged why this candidate is excluded. */
    public volatile boolean exclusionLogged;

    public Candidate(String url, int type, String pageUrl, String userAgent, String cookie) {
        this.url = url;
        this.type = type;
        this.pageUrl = pageUrl;
        this.userAgent = userAgent;
        this.cookie = cookie;
    }

    public void setProbe(int state, String note) {
        probeState = state;
        probeNote = note == null ? "" : note;
        verified = state == PROBE_VERIFIED;
        rejected = state == PROBE_REJECTED;
    }

    public boolean hardRejected() {
        return probeState == PROBE_REJECTED;
    }

    /**
     * Hosts whose short clips are real content (reels/shorts), so the
     * short-duration rejection does not apply to them.
     */
    public static boolean trustedShortHost(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        return lower.contains("fbcdn.net")
                || lower.contains("twimg.com")
                || lower.contains("googlevideo.com")
                || lower.contains("cdninstagram");
    }

    /**
     * Proven by probe measurements to not be the main video: a
     * direct file shorter than 60s (outside trusted short-clip
     * hosts) or a tiny file. Such a candidate is never downloadable,
     * even if a stale probe state says otherwise — this is the
     * 30-second ad-creative case from device diagnostics, where the
     * short-duration rejection landed after download had started.
     */
    public boolean provenShortOrTiny() {
        if (type != TYPE_DIRECT) return false;
        if (sizeBytes > 0 && sizeBytes < 2 * 1024 * 1024) return true;
        return durationMs > 0 && durationMs < 60000
                && !trustedShortHost(url);
    }

    /**
     * A direct file must pass its duration/size probe before a
     * download may start on it. An inconclusive probe (403/timeout)
     * still allows the download, ranked below verified streams;
     * only a not-yet-probed direct file is held back, and only
     * until its probe finishes.
     */
    public boolean needsProbeBeforeDownload() {
        return type == TYPE_DIRECT && probeState == PROBE_UNKNOWN;
    }

    /** May a download start on this candidate right now? */
    public boolean downloadableNow() {
        return !hardRejected() && !provenShortOrTiny()
                && !needsProbeBeforeDownload();
    }

    /**
     * Strong enough to show the download chip immediately, without
     * waiting for the background probe: it came from the playing
     * video element, or it is a playlist/manifest (ads rarely ship
     * those as the page's main stream and they are filtered again at
     * download selection), or a direct file that scores like a main
     * video rather than an audio/preview track.
     */
    public boolean chipWorthy() {
        if (hardRejected() || provenShortOrTiny()) return false;
        if (fromVideoElement) return true;
        if (type == TYPE_HLS || type == TYPE_DASH) return true;
        return score() >= 50;
    }

    /**
     * Download-choice ranking: the playing video's own stream first,
     * then verified, then inconclusive. Hard-rejected never ranks.
     */
    public int rankGroup() {
        if (probeState == PROBE_REJECTED || provenShortOrTiny()) return 4;
        if (boundToPlaying) return 0;
        if (probeState == PROBE_VERIFIED) return 1;
        // Probe finished inconclusively: kept, below verified.
        // Not probed yet: below that, it must probe before download.
        if (probeState == PROBE_INCONCLUSIVE) return 2;
        return 3;
    }

    /** Directory prefix used to match segment requests to a playlist. */
    public String directoryPrefix() {
        if (url == null) return "";
        int slash = url.lastIndexOf('/');
        return slash > 0 ? url.substring(0, slash + 1) : url;
    }

    public static int compareForDownload(Candidate a, Candidate b) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        int byGroup = a.rankGroup() - b.rankGroup();
        if (byGroup != 0) return byGroup;
        return b.score() - a.score();
    }

    public String probeLabel() {
        if (provenShortOrTiny()) return "rejected — short/tiny file";
        switch (probeState) {
            case PROBE_VERIFIED: return "verified";
            case PROBE_INCONCLUSIVE: return "unverified — probe inconclusive";
            case PROBE_REJECTED: return "rejected";
            default: return "checking…";
        }
    }

    public static int typeFor(String url) {
        // LinkGrab method + disguised playlist names (playlist.txt,
        // 720p/index.txt, /hls/...): see SniffLogic.
        return SniffLogic.typeFor(url);
    }

    /** Higher is more likely to be the main stream (master playlist first). */
    public int score() {
        if (url == null || url.length() == 0) return -1000;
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
        // Ad-creative shape (defence in depth: sniffing rejects these
        // before a candidate is created, but one must never outrank a
        // real stream if it somehow exists).
        if (lower.contains("adtng") || lower.contains("twinrdengine") || lower.contains("/creatives/")
                || lower.contains("/creative/") || lower.contains("adcreative")
                || lower.contains("preroll") || lower.contains("/vast/")
                || lower.contains("adcdn") || lower.contains("ads-cdn")) {
            score -= 200;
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
        String file = url == null ? "" : url;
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
