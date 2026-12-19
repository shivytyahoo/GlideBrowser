package io.github.shivytyahoo.glidebrowser;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;

/** Built-in ad and tracker host blocklist (suffix match). */
public final class AdBlock {
    private static final Set<String> HOSTS = new HashSet<String>();
    static {
        String[] list = {
            "doubleclick.net","googlesyndication.com","googleadservices.com",
            "google-analytics.com","googletagmanager.com","googletagservices.com",
            "adservice.google.com","pagead2.googlesyndication.com","2mdn.net",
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
            "facebook.net","connect.facebook.net","scorecardresearch.com",
            "quantserve.com","hotjar.com","mixpanel.com","segment.io",
            "segment.com","amplitude.com","fullstory.com","mouseflow.com",
            "clarity.ms","bat.bing.com","ads.yahoo.com","advertising.com",
            "rubiconproject.com","pubmatic.com","openx.net","smartadserver.com",
            "casalemedia.com","indexww.com","33across.com","sharethrough.com",
            "teads.tv","yieldmo.com","gumgum.com","connatix.com","spotxchange.com",
            "springserve.com","aniview.com","vidazoo.com","primis.tech",
            "playwire.com","venatus.com","snigelweb.com","setupad.com",
            "adpushup.com","ezoic.net","monumetric.com","mediavine.com",
            "sovrn.com","lijit.com","triplelift.com","yieldlab.net",
            "adform.net","bidswitch.net","contextweb.com","districtm.io",
            "emxdgt.com","freewheel.com","gamoshi.io","improvedigital.com",
            "kargo.com","liveintent.com","media.net","nativo.com","nexx360.io",
            "ogury.com","onemobile.yahoo.com","perfectaudience.com","quantcast.com",
            "seedtag.com","smaato.net","sonobi.com","stickyadstv.com","sunnyside.com",
            "synacor.com","the-ozone-project.com","tremorhub.com","unrulymedia.com",
            "verizonmedia.com","widespace.com","xandr.com","yieldlove.com",
            "zemanta.com","zucks.co.jp","adcolony.com","applovin.com","chartboost.com",
            "inmobi.com","ironsrc.com","liftoff.io","mintegral.com","mopub.com",
            "startapp.com","tapjoy.com","unityads.unity3d.com","vungle.com",
            "yandex.ru/metrika","mc.yandex.ru","metrika.yandex.ru","an.yandex.ru",
            "counter.yadro.ru","top.mail.ru","tns-counter.ru","adfox.ru",
            "cackle.me","disqusads.com","livefyre.com","nr-data.net","newrelic.com",
            "sentry.io","bugsnag.com","loggly.com","papertrailapp.com",
            "ads-twitter.com","analytics.twitter.com","ads.linkedin.com",
            "snap.licdn.com","px.ads.linkedin.com","ads.pinterest.com",
            "analytics.pinterest.com","ct.pinterest.com","tr.snapchat.com",
            "sc-static.net","ads.tiktok.com","analytics.tiktok.com",
            "business-api.tiktok.com","log.byteoversea.com","mcs-sg.byteoversea.com"
        };
        for (String h : list) HOSTS.add(h);
    }

    private AdBlock() { }

    public static boolean isAd(String url) {
        if (url == null) return false;
        String host;
        try {
            host = new URI(url).getHost();
        } catch (Exception e) {
            return false;
        }
        if (host == null) return false;
        host = host.toLowerCase();
        if (HOSTS.contains(host)) return true;
        int dot = host.indexOf('.');
        while (dot >= 0) {
            String suffix = host.substring(dot + 1);
            if (HOSTS.contains(suffix)) return true;
            dot = host.indexOf('.', dot + 1);
        }
        return false;
    }
}
