package io.github.shivytyahoo.glidebrowser;

/**
 * Backward-compatible facade over {@link AdShield}.
 *
 * The old implementation only matched ad/tracker hosts and MainActivity
 * answered blocked requests with an empty text/plain body, which sites
 * detect trivially (script onerror, bait div stays empty, fetch rejects).
 * All logic now lives in AdShield: host + path matching, plausible
 * surrogate responses, and injected anti-detection JS. This class stays
 * so existing callers (video candidate filtering) keep working.
 */
public final class AdBlock {

    private AdBlock() { }

    /** True if the URL is an ad/tracker request (host or known ad path). */
    public static boolean isAd(String url) {
        return AdShield.isAd(url);
    }
}
