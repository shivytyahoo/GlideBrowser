import io.github.shivytyahoo.glidebrowser.Candidate;
import io.github.shivytyahoo.glidebrowser.SniffLogic;
import io.github.shivytyahoo.glidebrowser.core.PageSourceExtractor;
import io.github.shivytyahoo.glidebrowser.vpn.PoolClient;
import io.github.shivytyahoo.glidebrowser.vpn.StealthLink;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Desktop-JVM harness for the pure-Java parts of GlideBrowser:
 * download-chip accept/reject + ranking, playing-video binding
 * order, stealth-link parsing/config generation, and VPNGate pool
 * parsing/grouping against the real downloaded pool index.
 *
 * Run:
 *   javac -cp json.jar -d /tmp/harness-classes \
 *     app/src/main/java/io/github/shivytyahoo/glidebrowser/Candidate.java \
 *     app/src/main/java/io/github/shivytyahoo/glidebrowser/core/HttpUtil.java \
 *     app/src/main/java/io/github/shivytyahoo/glidebrowser/core/PageSourceExtractor.java \
 *     app/src/main/java/io/github/shivytyahoo/glidebrowser/vpn/StealthLink.java \
 *     app/src/main/java/io/github/shivytyahoo/glidebrowser/vpn/PoolClient.java \
 *     tests/Harness.java
 *   java -cp /tmp/harness-classes:json.jar Harness [servers.json]
 */
public final class Harness {
    private static int passed;
    private static int failed;

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }

    private static Candidate candidate(String url, int probeState,
                                       boolean fromVideo, boolean bound) {
        Candidate c = new Candidate(url, Candidate.typeFor(url),
                "https://example.com/watch", "UA", null);
        c.fromVideoElement = fromVideo;
        c.boundToPlaying = bound;
        c.setProbe(probeState, "harness");
        return c;
    }

    public static void main(String[] args) throws Exception {
        // ---------- chip visibility: probe never gates ----------
        Candidate real403 = candidate(
                "https://cdn.example.com/movie/master.m3u8",
                Candidate.PROBE_INCONCLUSIVE, false, false);
        check("real HLS + probe 403 still shows chip", real403.chipWorthy());

        Candidate realTimeout = candidate(
                "https://cdn.example.com/movie/video.mp4",
                Candidate.PROBE_INCONCLUSIVE, true, false);
        check("direct from video element + timeout shows chip",
                realTimeout.chipWorthy());

        Candidate unknown = candidate(
                "https://cdn.example.com/movie/index.m3u8",
                Candidate.PROBE_UNKNOWN, false, false);
        check("chip shows immediately before probe finishes",
                unknown.chipWorthy());

        Candidate live = candidate(
                "https://cam.example.com/live.m3u8",
                Candidate.PROBE_REJECTED, false, false);
        check("live playlist hard-rejected, no chip", !live.chipWorthy());

        Candidate ad = candidate(
                "https://ads.example.com/preroll.mp4",
                Candidate.PROBE_REJECTED, false, false);
        check("ad hard-rejected, no chip", !ad.chipWorthy());

        Candidate audioOnly = candidate(
                "https://cdn.example.com/aud/mp4a/track.mp4",
                Candidate.PROBE_UNKNOWN, false, false);
        check("audio-only track alone does not show chip",
                !audioOnly.chipWorthy());

        // ---------- ranking: bound > verified > inconclusive ----------
        Candidate bound = candidate(
                "https://cdn.example.com/playing/master.m3u8",
                Candidate.PROBE_INCONCLUSIVE, true, true);
        Candidate verified = candidate(
                "https://other.example.com/movie/master.m3u8",
                Candidate.PROBE_VERIFIED, false, false);
        Candidate inconclusive = candidate(
                "https://third.example.com/movie/master.m3u8",
                Candidate.PROBE_INCONCLUSIVE, false, false);
        List<Candidate> sorted = new ArrayList<Candidate>(
                Arrays.asList(inconclusive, ad, verified, bound, live));
        Collections.sort(sorted, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                return Candidate.compareForDownload(a, b);
            }
        });
        check("bound playing stream ranks first", sorted.get(0) == bound);
        check("verified ranks above inconclusive",
                sorted.indexOf(verified) < sorted.indexOf(inconclusive));
        check("ad/live rank last (excluded in app)",
                sorted.get(sorted.size() - 1).hardRejected()
                        && sorted.get(sorted.size() - 2).hardRejected());

        // ---------- ad-creative regression (device diagnostics) ----------
        // 30s ad creative was ACCEPTED and download STARTED on it
        // (bound=false) before the short-duration REJECT landed.
        String adCreative = "https://htl-cdn.adtng.com/a7/creatives/222/"
                + "1584/827502/1205094/1205094_video_with_sound.mp4";
        check("exact adtng creative rejected at sniff",
                PageSourceExtractor.isAdUrl(adCreative));
        check("exact adtng creative is ad-navigation",
                PageSourceExtractor.isAdCreativeUrl(adCreative));
        String[] adVariants = {
            "https://cdn.adtng.com/creatives/1/ad.mp4",
            "https://ads.example.com/creatives/99/video.mp4",
            "https://example.com/creative/spot.mp4",
            "https://example.com/adcreative/preroll.mp4",
            "https://adcdn.example.net/v/123.mp4",
            "https://ads-cdn.example.net/v/123.mp4",
            "https://example.com/preroll/ad.mp4",
            "https://example.com/vast/tag.xml",
            "https://example.com/instream/ad.mp4",
            "https://popunder.example.com/landing",
            "https://onclickads.net/redirect",
        };
        for (String variant : adVariants) {
            check("ad variant rejected " + variant,
                    PageSourceExtractor.isAdUrl(variant)
                            && PageSourceExtractor.isAdCreativeUrl(variant));
        }
        // Even if such a candidate somehow existed with a 30s probe,
        // it is proven short, never downloadable, never chip-worthy,
        // and ranks below every real stream.
        Candidate creative = candidate(adCreative,
                Candidate.PROBE_UNKNOWN, false, false);
        creative.durationMs = 30080;
        check("30s creative proven short", creative.provenShortOrTiny());
        check("30s creative not downloadable",
                !creative.downloadableNow());
        check("30s creative no chip", !creative.chipWorthy());
        check("30s creative ranks last", creative.rankGroup() == 4);
        check("creative score penalised", creative.score() < 0);

        // Direct file must probe before download; inconclusive may
        // download (ranked low), proven short/tiny never may.
        Candidate directUnknown = candidate(
                "https://cdn.example.com/movie/video.mp4",
                Candidate.PROBE_UNKNOWN, false, false);
        check("direct unknown held for probe",
                directUnknown.needsProbeBeforeDownload()
                        && !directUnknown.downloadableNow());
        check("direct unknown still shows chip instantly",
                directUnknown.chipWorthy());
        Candidate directInconclusive = candidate(
                "https://cdn.example.com/movie/video.mp4",
                Candidate.PROBE_INCONCLUSIVE, false, false);
        check("direct inconclusive downloadable, below verified",
                directInconclusive.downloadableNow()
                        && directInconclusive.rankGroup()
                                > verified.rankGroup());
        Candidate directShort = candidate(
                "https://cdn.example.com/movie/clip.mp4",
                Candidate.PROBE_VERIFIED, false, false);
        directShort.durationMs = 30080;
        directShort.sizeBytes = 8 * 1024 * 1024;
        check("proven 30s direct never downloadable even if verified",
                !directShort.downloadableNow()
                        && directShort.rankGroup() == 4);
        Candidate directTiny = candidate(
                "https://cdn.example.com/movie/tiny.mp4",
                Candidate.PROBE_INCONCLUSIVE, false, false);
        directTiny.sizeBytes = 400 * 1024;
        check("tiny direct never downloadable",
                !directTiny.downloadableNow());
        Candidate reel = candidate(
                "https://video.fbcdn.net/reel.mp4",
                Candidate.PROBE_VERIFIED, true, true);
        reel.durationMs = 30080;
        reel.sizeBytes = 8 * 1024 * 1024;
        check("trusted short reel still downloadable",
                reel.downloadableNow() && reel.rankGroup() == 0);

        // Bound playing stream beats an unbound verified stream, and
        // an unbound unknown direct never outranks verified.
        List<Candidate> choice = new ArrayList<Candidate>(Arrays.asList(
                directUnknown, creative, verified, bound));
        Collections.sort(choice, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                return Candidate.compareForDownload(a, b);
            }
        });
        check("download choice: bound first", choice.get(0) == bound);
        check("download choice: verified above unknown direct",
                choice.indexOf(verified) < choice.indexOf(directUnknown));
        check("download choice: creative last",
                choice.get(choice.size() - 1) == creative);

        // Legit streams/servers must not be rejected by new filters.
        String[] legit = {
            "https://cdn.f4splay.vip/hls/playlist.txt",
            "https://vibuxer.example.com/master.m3u8",
            "https://video.twimg.com/ext_tw_video/123/vid/avc1/720x1280/x.mp4",
            "https://scontent.cdninstagram.com/v/reel.mp4",
            "https://rr1.googlevideo.com/videoplayback?id=abc",
            "https://hanerix.example.com/e/abcd1234/master.m3u8",
        };
        for (String url : legit) {
            check("legit not ad-creative " + url,
                    !PageSourceExtractor.isAdCreativeUrl(url));
        }


        // ---------- LinkGrab-depth sniffing (1.2.2) ----------
        // Device log: only twinrdengine ad creative captured, real
        // stream missed. Ad engine must reject, real stream shapes
        // LinkGrab catches must classify.
        String twinAd = "https://cdn.twinrdengine.com/"
                + "76f50e91c8184337cd09e60241761598_360p.mp4";
        check("twinrdengine creative is ad",
                PageSourceExtractor.isAdUrl(twinAd)
                        && PageSourceExtractor.isAdCreativeUrl(twinAd));
        check("ad.twinrdengine click is ad-navigation",
                PageSourceExtractor.isAdCreativeUrl(
                        "https://ad.twinrdengine.com/click/abc?x=1"));
        Candidate twin = candidate(twinAd, Candidate.PROBE_UNKNOWN,
                false, false);
        twin.sizeBytes = 1911582;
        check("twinrdengine tiny never downloadable",
                !twin.downloadableNow() && twin.score() < 0);
        // Disguised playlists LinkGrab catches, Glide 1.2.1 dropped.
        check("playlist.txt is HLS",
                Candidate.typeFor("https://cdn.f4splay.vip/hls/playlist.txt")
                        == Candidate.TYPE_HLS);
        check("720p/index.txt is HLS",
                Candidate.typeFor("https://x.example.com/720p/index.txt")
                        == Candidate.TYPE_HLS);
        check("master.txt is HLS",
                Candidate.typeFor("https://x.example.com/master.txt?t=1")
                        == Candidate.TYPE_HLS);
        check("/hls/ no-ext is HLS",
                Candidate.typeFor("https://x.example.com/hls/abc123")
                        == Candidate.TYPE_HLS);
        check("f4 playlist.txt not ad",
                !PageSourceExtractor.isAdUrl(
                        "https://cdn.f4splay.vip/hls/playlist.txt"));
        check("plain txt not playlist",
                Candidate.typeFor("https://x.example.com/robots.txt") == 0);
        check("script not playlist",
                Candidate.typeFor("https://x.example.com/playlist.js") == 0);
        // Segments incl disguised.
        check("ts segment", SniffLogic.isSegmentUrl(
                "https://x.example.com/v/seg_00001.ts"));
        check("disguised png segment", SniffLogic.isSegmentUrl(
                "https://x.example.com/v/seg_00000.png"));
        check("m4s segment", SniffLogic.isSegmentUrl(
                "https://x.example.com/v/chunk-12.m4s"));
        check("init segment", SniffLogic.isInitSegment(
                "https://video.twimg.com/vid/avc1/0/0/720x1280/x.mp4"));
        // Segment-derived playlist probing.
        List<String> derived = SniffLogic.derivedPlaylistUrls(
                "https://cdn.example.com/movie/720p/seg_00010.ts?tok=abc");
        check("derived same-dir index.m3u8", derived.contains(
                "https://cdn.example.com/movie/720p/index.m3u8"));
        check("derived same-dir playlist.txt", derived.contains(
                "https://cdn.example.com/movie/720p/playlist.txt"));
        check("derived parent master.m3u8", derived.contains(
                "https://cdn.example.com/movie/master.m3u8"));
        check("derived keeps signed query variant", derived.contains(
                "https://cdn.example.com/movie/720p/index.m3u8?tok=abc"));
        // Embed + player API discovery.
        check("embed /e/ detected", SniffLogic.isEmbedUrl(
                "https://f4splay.vip/e/tqqga38n"));
        check("embed host detected", SniffLogic.isEmbedUrl(
                "https://hanerix.example.com/watch/abc"));
        check("normal page not embed", !SniffLogic.isEmbedUrl(
                "https://example.com/about/team"));
        check("api/play derived", SniffLogic.apiPlayUrls(
                "https://f4splay.vip/e/tqqga38n").contains(
                        "https://f4splay.vip/api/play/tqqga38n"));
        // Text scan: escaped, txt playlist, embed.
        List<String> found = SniffLogic.extractMediaUrls(
                "{\"src\":\"https:\\/\\/cdn.example.com\\/playlist.txt?tok=1\","
                + "\"file\":\"https://cdn.example.com/movie.m3u8\"}");
        check("scanText escaped playlist.txt", found.toString()
                .contains("playlist.txt"));
        check("scanText m3u8", found.toString().contains("movie.m3u8"));
        check("scanText embed", SniffLogic.extractEmbedUrls(
                "x https://f4splay.vip/e/abc123 y").size() == 1);
        // Media kind + diagnostics line strips query.
        check("mediaKind segment", "segment".equals(SniffLogic.mediaKind(
                "https://x.example.com/seg_1.ts?tok=secret", null)));
        check("mediaKind api", "api".equals(SniffLogic.mediaKind(
                "https://f4splay.vip/api/play/abc", null)));
        String logLine = SniffLogic.mediaLogLine("hls",
                "https://cdn.example.com/playlist.txt?tok=secret");
        check("media log has host+path, no query",
                logLine.contains("cdn.example.com/playlist.txt")
                        && !logLine.contains("secret"));
        check("sameStream ignores query", SniffLogic.sameStream(
                "https://x.example.com/a.m3u8?tok=1",
                "https://x.example.com/a.m3u8?tok=2"));

        // ---------- stealth links ----------
        String[] links = {
            "vless://11111111-2222-3333-4444-555555555555@vl.example.com:443"
                    + "?security=reality&pbk=PUBKEY&sid=ab12&sni=www.microsoft.com"
                    + "&fp=chrome&flow=xtls-rprx-vision&type=tcp#Reality%20One",
            "vless://11111111-2222-3333-4444-555555555555@ws.example.com:8443"
                    + "?security=tls&sni=ws.example.com&type=ws&host=ws.example.com"
                    + "&path=%2Fws-path#WS%20TLS",
            "trojan://secretpass@tr.example.com:443?sni=tr.example.com#Trojan%20One",
            "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ=@ss.example.com:8388#SS%20One",
            "ss://aes-128-gcm:plainpass@ss2.example.com:8389#SS%20Plain",
            "hysteria2://authpass@hy.example.com:443?sni=hy.example.com"
                    + "&obfs=salamander&obfs-password=obfspass&mport=20000-30000"
                    + "#Hy2%20One",
            "hy2://authpass@[2001:db8::1]:8443?insecure=1#Hy2%20V6",
        };
        for (String link : links) {
            StealthLink.Info info = StealthLink.parse(link);
            check("parse " + link.substring(0, link.indexOf(':')),
                    info != null && info.host.length() > 0 && info.port > 0);
            String config = StealthLink.buildConfig(link, null);
            check("config " + (info == null ? "?" : info.scheme)
                    + " " + (info == null ? "" : info.displayName()),
                    config != null && config.contains("\"proxy\"")
                            && config.contains("\"inbounds\"")
                            && config.contains("\"dns\""));
            if (config != null) {
                // Must be valid JSON.
                new org.json.JSONObject(config);
            }
        }
        String vmessJson = "{\"v\":\"2\",\"ps\":\"VMess One\","
                + "\"add\":\"vm.example.com\",\"port\":\"443\","
                + "\"id\":\"11111111-2222-3333-4444-555555555555\","
                + "\"aid\":\"0\",\"scy\":\"auto\",\"net\":\"ws\","
                + "\"type\":\"none\",\"host\":\"vm.example.com\","
                + "\"path\":\"/vm\",\"tls\":\"tls\",\"sni\":\"vm.example.com\"}";
        String vmessLink = "vmess://" + java.util.Base64.getEncoder()
                .encodeToString(vmessJson.getBytes("UTF-8"));
        StealthLink.Info vmess = StealthLink.parse(vmessLink);
        check("parse vmess", vmess != null
                && "vm.example.com".equals(vmess.host) && vmess.port == 443);
        String vmessConfig = StealthLink.buildConfig(vmessLink, null);
        check("config vmess", vmessConfig != null
                && vmessConfig.contains("\"vmess\"")
                && vmessConfig.contains("\"wsSettings\""));
        new org.json.JSONObject(vmessConfig);

        String realityConfig = StealthLink.buildConfig(links[0], null);
        check("reality settings carried", realityConfig.contains(
                "\"realitySettings\"") && realityConfig.contains("PUBKEY"));
        String hyConfig = StealthLink.buildConfig(links[5], null);
        check("hysteria2 salamander + port hop carried",
                hyConfig.contains("salamander")
                        && hyConfig.contains("20000-30000"));
        check("invalid link rejected",
                StealthLink.parse("https://example.com") == null
                        && StealthLink.parse("vless://nohost") == null
                        && StealthLink.buildConfig("garbage", null) == null);

        // ---------- pool parsing / grouping ----------
        check("flag JP", "🇯🇵".equals(PoolClient.flagFor("JP")));
        check("flag US", "🇺🇸".equals(PoolClient.flagFor("US")));
        check("flag unknown", "🌐".equals(PoolClient.flagFor("")));
        if (args.length > 0) {
            String body = new String(Files.readAllBytes(
                    new File(args[0]).toPath()), "UTF-8");
            List<PoolClient.Server> servers =
                    PoolClient.parsePoolIndex(body);
            check("pool servers parsed > 1000", servers.size() > 1000);
            PoolClient pool = new PoolClient(
                    new File("/tmp/harness-pool"), null);
            pool.servers = servers;
            List<PoolClient.Country> countries = pool.countries();
            check("pool countries grouped > 30", countries.size() > 30);
            boolean sortedOk = true;
            for (PoolClient.Country country : countries) {
                for (int i = 1; i < country.servers.size(); i++) {
                    if (PoolClient.SERVER_ORDER.compare(
                            country.servers.get(i - 1),
                            country.servers.get(i)) > 0) {
                        sortedOk = false;
                    }
                }
            }
            check("country servers best-first", sortedOk);
            PoolClient.Country us = null;
            for (PoolClient.Country country : countries) {
                if ("US".equals(country.code)) us = country;
            }
            check("US country present with servers",
                    us != null && !us.servers.isEmpty());
            if (us != null && !us.servers.isEmpty()) {
                PoolClient.Server best = us.best();
                System.out.println("US best: " + best.label() + " "
                        + best.ip + ":" + best.port + " ping="
                        + best.pingMs + " mbps=" + best.mbps
                        + " cfg=" + best.configPath);
                String config = pool.fetchConfig(best);
                check("US config fetched + sha verified + has <ca>",
                        config.contains("<ca>")
                                && config.contains("remote "));
                String remote = "";
                for (String line : config.split("\n")) {
                    if (line.trim().startsWith("remote ")) {
                        remote = line.trim();
                    }
                }
                System.out.println("config remote: " + remote);
            }
            System.out.println("pool: " + servers.size() + " servers, "
                    + countries.size() + " countries");
        }

        // ---------- VPN speed: config sanitize + server scoring ----------
        String rawConfig = "client\ndev tun\nproto tcp\n"
                + "remote 1.2.3.4 443\ncomp-lzo\ncompress lz4\n"
                + "fragment 1300\ntun-mtu 1500\nmssfix 1450\n"
                + "dhcp-option DNS 10.0.0.1\ncipher AES-128-CBC\n"
                + "auth SHA1\n<ca>\nCERT\n</ca>\n";
        String clean = PoolClient.sanitizeOpenVpnConfig(rawConfig);
        check("openvpn sanitize drops comp-lzo/compress/fragment",
                !clean.contains("comp-lzo") && !clean.contains("compress")
                        && !clean.contains("fragment"));
        check("openvpn sanitize pins fast DNS + ignores pushed DNS",
                clean.contains("dhcp-option DNS 1.1.1.1")
                        && clean.contains("pull-filter ignore \"dhcp-option DNS\"")
                        && !clean.contains("10.0.0.1"));
        check("openvpn sanitize MTU/MSS + fast fail + keeps remote/ca",
                clean.contains("tun-mtu 1400") && clean.contains("mssfix 1360")
                        && clean.contains("connect-retry 1 2")
                        && clean.contains("remote 1.2.3.4 443")
                        && clean.contains("<ca>"));
        PoolClient.Server udpFast = new PoolClient.Server();
        udpFast.udp = true; udpFast.pingMs = 80; udpFast.mbps = 100;
        udpFast.sessions = 5; udpFast.present = true;
        PoolClient.Server tcpSlow = new PoolClient.Server();
        tcpSlow.udp = false; tcpSlow.pingMs = 30; tcpSlow.mbps = 3;
        tcpSlow.sessions = 150; tcpSlow.present = true;
        check("score: UDP high-throughput beats TCP slow relay",
                PoolClient.scoreServer(udpFast, -1)
                        < PoolClient.scoreServer(tcpSlow, -1));
        check("score: measured ping dominates listed ping",
                PoolClient.scoreServer(tcpSlow, 40)
                        < PoolClient.scoreServer(udpFast, 400));
        PoolClient.Server stale = new PoolClient.Server();
        stale.udp = true; stale.pingMs = 10; stale.mbps = 200;
        stale.present = false;
        check("score: stale listing ranked last",
                PoolClient.scoreServer(stale, -1)
                        > PoolClient.scoreServer(udpFast, -1));
        String fastConfig = StealthLink.buildConfig(links[0], null);
        check("xray config AsIs routing + tcpFastOpen + fast DNS",
                fastConfig.contains("\"domainStrategy\":\"AsIs\"")
                        && fastConfig.contains("\"tcpFastOpen\":true")
                        && fastConfig.contains("\"1.1.1.1\"")
                        && !fastConfig.contains("\"UseIP\""));

        // ---------- crash regression: null/empty download paths ----------
        Candidate nullUrl = new Candidate(null, Candidate.TYPE_DIRECT,
                null, null, null);
        check("null-url candidate score/label/prefix safe",
                nullUrl.score() < 0 && nullUrl.label() != null
                        && "".equals(nullUrl.directoryPrefix()));
        check("compareForDownload null-safe",
                Candidate.compareForDownload(null, null) == 0
                        && Candidate.compareForDownload(null, real403) > 0
                        && Candidate.compareForDownload(real403, null) < 0);
        check("empty-url candidate not chip worthy by score",
                new Candidate("", Candidate.TYPE_DIRECT, null, null, null)
                        .score() < 50);
        // Concurrent sniff-add vs download-tap iteration must not throw
        // ConcurrentModificationException (the 1.2.2 download crash).
        final java.util.Map<String, Candidate> map =
                java.util.Collections.synchronizedMap(
                        new java.util.LinkedHashMap<String, Candidate>());
        final boolean[] cme = {false};
        Thread adder = new Thread(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < 2000; i++) {
                    map.put("https://cdn.example.com/v" + i + ".m3u8",
                            candidate("https://cdn.example.com/v" + i
                                    + ".m3u8", Candidate.PROBE_UNKNOWN,
                                    false, false));
                }
            }
        });
        adder.start();
        try {
            for (int i = 0; i < 2000; i++) {
                java.util.List<Candidate> snapshot;
                synchronized (map) {
                    snapshot = new java.util.ArrayList<Candidate>(
                            map.values());
                }
                java.util.Collections.sort(snapshot,
                        new java.util.Comparator<Candidate>() {
                            @Override public int compare(
                                    Candidate a, Candidate b) {
                                return Candidate.compareForDownload(a, b);
                            }
                        });
            }
        } catch (java.util.ConcurrentModificationException e) {
            cme[0] = true;
        }
        adder.join();
        check("concurrent add + snapshot sort: no CME", !cme[0]);

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
