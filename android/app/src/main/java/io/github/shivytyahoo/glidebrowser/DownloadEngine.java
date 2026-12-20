package io.github.shivytyahoo.glidebrowser;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import io.github.shivytyahoo.glidebrowser.core.DashPlaylist;
import io.github.shivytyahoo.glidebrowser.core.HlsDownloader;
import io.github.shivytyahoo.glidebrowser.core.HlsPlaylist;
import io.github.shivytyahoo.glidebrowser.core.HttpUtil;
import io.github.shivytyahoo.glidebrowser.core.MkvMuxer;
import io.github.shivytyahoo.glidebrowser.core.Mp4Muxer;
import io.github.shivytyahoo.glidebrowser.core.PauseGate;
import io.github.shivytyahoo.glidebrowser.core.PageSourceExtractor;
import io.github.shivytyahoo.glidebrowser.core.Remuxer;
import io.github.shivytyahoo.glidebrowser.core.YouTubeExtractor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Video download engine: HLS, DASH, direct files and YouTube (up to 8K),
 * merged into a single MP4 where possible. Hand-written, no libraries.
 */
public final class DownloadEngine {
    public interface Listener {
        void onProgress(int percent, String text);
        void onDone(boolean success, String text);
    }

    private static volatile boolean running;
    private static volatile HlsDownloader active;

    private DownloadEngine() { }

    public static boolean isRunning() { return running; }
    public static void pause() { PauseGate.paused = true; }
    public static void resume() { PauseGate.paused = false; }
    public static boolean isPaused() { return PauseGate.paused; }
    public static void cancel() {
        PauseGate.cancelled = true;
        PauseGate.paused = false;
        HlsDownloader d = active;
        if (d != null) d.cancel();
    }

    public static Map<String, String> headersFor(Candidate candidate) {
        if (candidate == null) return HttpUtil.headers(null, null, null);
        String referer = candidate.pageUrl;
        if (candidate.url != null && candidate.url.contains("f4splay.vip")) {
            referer = "https://f4splay.vip/";
        }
        return HttpUtil.headers(referer, candidate.userAgent, candidate.cookie);
    }

    public static HlsPlaylist probe(Candidate candidate) throws IOException {
        String text = HttpUtil.fetchText(candidate.url, headersFor(candidate));
        if (!text.contains("#EXTM3U")) {
            throw new IOException("That link did not return an HLS playlist");
        }
        return HlsPlaylist.parse(text, candidate.url);
    }

    public static DashPlaylist probeDash(Candidate candidate) throws IOException {
        String text = HttpUtil.fetchText(candidate.url, headersFor(candidate));
        if (!text.contains("<MPD")) {
            throw new IOException("That link did not return a DASH manifest");
        }
        return DashPlaylist.parse(text, candidate.url);
    }

    /** Bytes per second reading the first segment; -1 when unusable. */
    public static long measureSpeed(Candidate candidate) {
        if (candidate == null || candidate.url == null) return -1;
        try {
            HlsPlaylist playlist = probe(candidate);
            if (playlist.isMaster && !playlist.variants.isEmpty()) {
                HlsPlaylist.Variant best = playlist.variants.get(0);
                for (HlsPlaylist.Variant v : playlist.variants) {
                    if (v.bandwidth > best.bandwidth) best = v;
                }
                String text = HttpUtil.fetchText(best.url, headersFor(candidate));
                playlist = HlsPlaylist.parse(text, best.url);
            }
            if (playlist.segments.size() < 20 || playlist.isLive) return -1;
            String segUrl = playlist.segments.get(0).url;
            java.net.URLConnection conn = HttpUtil.open(segUrl, headersFor(candidate));
            long start = System.currentTimeMillis();
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while (total < 512 * 1024 && (n = in.read(buf)) > 0) {
                total += n;
                if (System.currentTimeMillis() - start > 8000) break;
            }
            in.close();
            HttpUtil.disconnect(conn);
            long ms = Math.max(1, System.currentTimeMillis() - start);
            return total * 1000 / ms;
        } catch (Exception e) {
            return -1;
        }
    }

    public static void startHls(final Context ctx, final Candidate candidate,
                                final HlsPlaylist.Variant variant,
                                final HlsPlaylist.AudioRendition audio,
                                final String title, final Listener listener) {
        if (candidate == null || candidate.url == null) {
            if (listener != null) listener.onDone(false, "No stream to download");
            return;
        }
        if (!begin(listener)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Map<String, String> headers = headersFor(candidate);
                    HlsDownloader downloader = new HlsDownloader(headers);
                    active = downloader;
                    File dir = workDir(ctx, candidate.url);
                    String playlistUrl = variant != null ? variant.url : candidate.url;
                    HlsPlaylist playlist = fetchPlaylist(playlistUrl, headers);
                    if (playlist.isMaster && !playlist.variants.isEmpty()) {
                        HlsPlaylist.Variant best = playlist.variants.get(0);
                        for (HlsPlaylist.Variant v : playlist.variants) {
                            if (v.bandwidth > best.bandwidth) best = v;
                        }
                        playlist = fetchPlaylist(best.url, headers);
                    }
                    File videoFile = new File(dir, "video.ts");
                    progress(listener, 0, "Downloading… 0%");
                    downloader.download(playlist, new File(dir, "vseg"), videoFile,
                            segmentProgress(listener, "Downloading"));
                    File audioFile = null;
                    if (audio != null && audio.url != null) {
                        progress(listener, 92, "Downloading audio…");
                        HlsPlaylist audioPlaylist = fetchPlaylist(audio.url, headers);
                        audioFile = new File(dir, "audio.ts");
                        downloader.download(audioPlaylist, new File(dir, "aseg"),
                                audioFile, segmentProgress(listener, "Downloading audio"));
                    }
                    finishMedia(ctx, videoFile, audioFile, title, listener, dir);
                } catch (Throwable e) {
                    logCandidate("DOWNLOAD failed: " + e);
                    fail(listener, e);
                } finally {
                    end();
                }
            }
        }, "glide-hls").start();
    }

    public static void startDash(final Context ctx, final Candidate candidate,
                                 final String representationId,
                                 final String title, final Listener listener) {
        if (candidate == null || candidate.url == null) {
            if (listener != null) listener.onDone(false, "No stream to download");
            return;
        }
        if (!begin(listener)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    DashPlaylist dash = probeDash(candidate);
                    DashPlaylist.Representation video = representationId != null
                            ? dash.byId(representationId) : dash.bestVideo();
                    if (video == null) video = dash.bestVideo();
                    if (video == null) throw new IOException("No video track in this stream");
                    Map<String, String> headers = headersFor(candidate);
                    HlsDownloader downloader = new HlsDownloader(headers);
                    active = downloader;
                    File dir = workDir(ctx, candidate.url);
                    File videoFile = new File(dir, "video.mp4");
                    progress(listener, 0, "Downloading… 0%");
                    downloader.download(video.asMediaPlaylist(), new File(dir, "vseg"),
                            videoFile, segmentProgress(listener, "Downloading"));
                    File audioFile = null;
                    DashPlaylist.Representation audio = dash.bestAudio();
                    if (audio != null && audio != video) {
                        progress(listener, 92, "Downloading audio…");
                        audioFile = new File(dir, "audio.m4a");
                        downloader.download(audio.asMediaPlaylist(),
                                new File(dir, "aseg"), audioFile,
                                segmentProgress(listener, "Downloading audio"));
                    }
                    finishMedia(ctx, videoFile, audioFile, title, listener, dir);
                } catch (Throwable e) {
                    logCandidate("DOWNLOAD failed: " + e);
                    fail(listener, e);
                } finally {
                    end();
                }
            }
        }, "glide-dash").start();
    }

    public static void startDirect(final Context ctx, final Candidate candidate,
                                   final String title, final Listener listener) {
        if (candidate == null || candidate.url == null) {
            if (listener != null) listener.onDone(false, "No stream to download");
            return;
        }
        if (!begin(listener)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HlsDownloader downloader = new HlsDownloader(headersFor(candidate));
                    active = downloader;
                    File dir = workDir(ctx, candidate.url);
                    String ext = extensionOf(candidate.url);
                    File out = new File(dir, "video." + ext);
                    progress(listener, 0, "Downloading… 0%");
                    downloader.downloadDirect(candidate.url, out,
                            new HlsDownloader.Progress() {
                                @Override public void onProgress(int done, int total,
                                                                 long bytes) {
                                    if (total > 0) {
                                        progress(listener, done,
                                                "Downloading… " + done + "%  •  "
                                                        + formatBytes(bytes));
                                    } else {
                                        progress(listener, -1,
                                                "Downloading… " + formatBytes(bytes));
                                    }
                                }
                            });
                    publish(ctx, out, safeName(title) + "." + ext, listener);
                    cleanup(dir);
                } catch (Throwable e) {
                    logCandidate("DOWNLOAD failed: " + e);
                    fail(listener, e);
                } finally {
                    end();
                }
            }
        }, "glide-direct").start();
    }

    public static void startYouTube(final Context ctx,
                                    final YouTubeExtractor.Format video,
                                    final YouTubeExtractor.Format audio,
                                    final String title, final String videoId,
                                    final Listener listener) {
        if (!begin(listener)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File dir = workDir(ctx, "yt-" + videoId + "-" + video.itag);
                    File videoFile = new File(dir, "video." + video.extension());
                    progress(listener, 0, "Downloading video… 0%");
                    downloadFormat(video, videoFile, listener, "Downloading video", 0, 80);
                    if (audio == null || (video.hasAudio && audio == video)) {
                        publish(ctx, videoFile,
                                safeName(title) + "." + video.extension(), listener);
                        cleanup(dir);
                        return;
                    }
                    File audioFile = new File(dir, "audio." + audio.extension());
                    downloadFormat(audio, audioFile, listener, "Downloading audio", 80, 92);
                    finishMedia(ctx, videoFile, audioFile, title, listener, dir);
                } catch (Throwable e) {
                    logCandidate("DOWNLOAD failed: " + e);
                    fail(listener, e);
                } finally {
                    end();
                }
            }
        }, "glide-youtube").start();
    }

    private static void downloadFormat(YouTubeExtractor.Format format, File out,
                                       final Listener listener, final String label,
                                       final int from, final int to) throws Exception {
        Exception last = null;
        java.util.List<YouTubeExtractor.Format> tries =
                new java.util.ArrayList<YouTubeExtractor.Format>();
        tries.add(format);
        tries.addAll(format.alternates);
        for (YouTubeExtractor.Format f : tries) {
            if (PauseGate.cancelled) throw new IOException("Cancelled");
            try {
                Map<String, String> headers = new LinkedHashMap<String, String>();
                if (f.clientUserAgent != null) headers.put("User-Agent", f.clientUserAgent);
                HlsDownloader downloader = new HlsDownloader(headers);
                active = downloader;
                downloader.downloadDirect(f.url, out, new HlsDownloader.Progress() {
                    @Override public void onProgress(int done, int total, long bytes) {
                        if (total > 0) {
                            int pct = from + (to - from) * done / 100;
                            progress(listener, pct, label + "… " + done + "%  •  "
                                    + formatBytes(bytes));
                        } else {
                            progress(listener, -1, label + "… " + formatBytes(bytes));
                        }
                    }
                });
                return;
            } catch (Exception e) {
                last = e;
                if (PauseGate.cancelled) throw e;
                String msg = String.valueOf(e.getMessage());
                if (!msg.contains("403")) throw e;
                progress(listener, from, "Source refused (403), trying another…");
            }
        }
        throw last != null ? last : new IOException("Download failed");
    }

    /** Merge video+audio into one MP4 (MKV fallback), then publish. */
    private static void finishMedia(Context ctx, File videoFile, File audioFile,
                                    String title, Listener listener, File dir)
            throws Exception {
        if (PauseGate.cancelled) throw new IOException("Cancelled");
        progress(listener, 95, "Merging video and audio…");
        File merged = new File(dir, "merged.mp4");
        boolean ok = false;
        try { ok = Mp4Muxer.mux(videoFile, audioFile, merged); }
        catch (Throwable ignored) { }
        if (!ok || !merged.exists() || merged.length() == 0) {
            try { ok = Remuxer.remuxToMp4(videoFile, audioFile, merged); }
            catch (Throwable ignored) { }
        }
        if (ok && merged.exists() && merged.length() > 0) {
            publish(ctx, merged, safeName(title) + ".mp4", listener);
            cleanup(dir);
            return;
        }
        File mkv = new File(dir, "merged.mkv");
        boolean mkvOk = false;
        if (audioFile != null) {
            try { mkvOk = MkvMuxer.mux(videoFile, audioFile, mkv); }
            catch (Throwable ignored) { }
        }
        if (mkvOk && mkv.exists() && mkv.length() > 0) {
            publish(ctx, mkv, safeName(title) + ".mkv", listener);
            cleanup(dir);
            return;
        }
        if (audioFile == null) {
            String ext = videoFile.getName().endsWith(".ts") ? "ts" : "mp4";
            publish(ctx, videoFile, safeName(title) + "." + ext, listener);
            cleanup(dir);
            return;
        }
        publish(ctx, videoFile, safeName(title) + ".mp4", listener);
        publish(ctx, audioFile, safeName(title) + " (audio).m4a", listener);
        cleanup(dir);
    }

    private static HlsPlaylist fetchPlaylist(String url, Map<String, String> headers)
            throws IOException {
        String text = HttpUtil.fetchText(url, headers);
        return HlsPlaylist.parse(text, url);
    }

    private static HlsDownloader.Progress segmentProgress(final Listener listener,
                                                          final String label) {
        return new HlsDownloader.Progress() {
            @Override public void onProgress(int done, int total, long bytes) {
                int pct = total > 0 ? (int) ((long) done * 100 / total) : 0;
                progress(listener, pct, label + "… " + pct + "%  •  part "
                        + done + "/" + total + "  •  " + formatBytes(bytes));
            }
        };
    }

    private static boolean begin(Listener listener) {
        if (running) {
            listener.onDone(false, "A download is already running");
            return false;
        }
        running = true;
        PauseGate.paused = false;
        PauseGate.cancelled = false;
        return true;
    }

    private static void end() {
        running = false;
        active = null;
        PauseGate.paused = false;
    }

    private static void fail(Listener listener, Throwable e) {
        if (PauseGate.cancelled) {
            listener.onDone(false, "Download cancelled. Finished parts are kept, "
                    + "so starting again resumes.");
        } else {
            String msg = e.getMessage();
            listener.onDone(false, "Download failed"
                    + (msg != null ? ": " + msg : ""));
        }
    }

    private static void progress(Listener listener, int pct, String text) {
        if (listener != null) listener.onProgress(pct, text);
    }

    private static File workDir(Context ctx, String key) {
        File ext = ctx.getExternalFilesDir(null);
        File base = new File(ext != null ? ext : ctx.getFilesDir(),
                "downloads-work");
        if (key == null) key = "video";
        File dir = new File(base, Integer.toHexString(key.hashCode()));
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static void cleanup(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) cleanup(f);
                else f.delete();
            }
        }
        dir.delete();
    }

    /** Save into Downloads/GlideBrowser via MediaStore (API 29+). */
    private static void publish(Context ctx, File file, String name,
                                Listener listener) throws IOException {
        progress(listener, 98, "Saving to Downloads/GlideBrowser…");
        long size = file.length();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = ctx.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, mimeOf(name));
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/GlideBrowser");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("Cannot create file in Downloads");
            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) throw new IOException("Cannot open Downloads file");
            copy(file, out);
            out.close();
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
        } else {
            File destDir = new File(ctx.getExternalFilesDir(
                    Environment.DIRECTORY_DOWNLOADS), "GlideBrowser");
            if (!destDir.exists()) destDir.mkdirs();
            File dest = new File(destDir, name);
            OutputStream out = new FileOutputStream(dest);
            copy(file, out);
            out.close();
        }
        listener.onDone(true, "Done ✓ Saved to Downloads/GlideBrowser/"
                + name + " (" + formatBytes(size) + ")");
    }

    private static void copy(File file, OutputStream out) throws IOException {
        InputStream in = new FileInputStream(file);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        out.flush();
    }

    public static String safeName(String title) {
        String name = title == null ? "" : title.trim();
        name = name.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
        if (name.length() == 0) name = "GlideBrowser video";
        if (name.length() > 90) name = name.substring(0, 90).trim();
        return name;
    }

    public static String extensionOf(String url) {
        String clean = url == null ? "" : url.split("\\?")[0].toLowerCase(Locale.US);
        if (clean.endsWith(".webm")) return "webm";
        if (clean.endsWith(".mkv")) return "mkv";
        if (clean.endsWith(".mov")) return "mov";
        if (clean.endsWith(".m4a")) return "m4a";
        if (clean.endsWith(".mp3")) return "mp3";
        return "mp4";
    }

    private static String mimeOf(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".ts")) return "video/mp2t";
        return "video/mp4";
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        }
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    public static boolean isSampleOrAd(String url) {
        return PageSourceExtractor.isAdUrl(url);
    }

    private static final java.util.List<String> DIAGNOSTICS =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());

    public static void logCandidate(String line) {
        DIAGNOSTICS.add(line);
        while (DIAGNOSTICS.size() > 600) DIAGNOSTICS.remove(0);
    }

    public static String diagnostics() {
        StringBuilder sb = new StringBuilder();
        synchronized (DIAGNOSTICS) {
            for (String line : DIAGNOSTICS) sb.append(line).append('\n');
        }
        return sb.length() == 0 ? "(no candidates seen yet)" : sb.toString();
    }

    /**
     * Background probe for a sniffed candidate. This NEVER gates the
     * download chip: the chip shows immediately on strong candidates
     * and this probe only ranks them for the download choice.
     *
     * Hard rejection is reserved for proof the stream is not the
     * main video (ad/sample/live-cam URL, live or tiny playlist,
     * known tiny/short file). Every inconclusive outcome — HTTP 403,
     * timeout, DNS failure, unknown size/duration — keeps the
     * candidate, ranked below verified ones. Probes reuse the
     * headers the stream was sniffed with (referer/origin/UA/cookie).
     */
    public static int probeCandidate(Candidate candidate) {
        if (candidate == null || candidate.url == null) return Candidate.PROBE_REJECTED;
        try {
            if (isSampleOrAd(candidate.url) || candidate.url.contains("/0/0/")) {
                return finishProbe(candidate, Candidate.PROBE_REJECTED,
                        "ad/sample/live URL");
            }
            if (candidate.type == Candidate.TYPE_HLS) {
                HlsPlaylist playlist = probe(candidate);
                if (playlist.isMaster && !playlist.variants.isEmpty()) {
                    HlsPlaylist.Variant best = playlist.variants.get(0);
                    for (HlsPlaylist.Variant v : playlist.variants) {
                        if (v.bandwidth > best.bandwidth) best = v;
                        if (v.height > candidate.height) candidate.height = v.height;
                        if (v.url != null) candidate.variantUrls.add(v.url);
                    }
                    String text = HttpUtil.fetchText(best.url, headersFor(candidate));
                    playlist = HlsPlaylist.parse(text, best.url);
                }
                if (playlist.isLive) {
                    return finishProbe(candidate, Candidate.PROBE_REJECTED,
                            "live playlist segments=" + playlist.segments.size());
                }
                if (playlist.totalDuration > 0) {
                    candidate.durationMs =
                            (long) (playlist.totalDuration * 1000);
                }
                if (playlist.segments.size() < 20) {
                    return finishProbe(candidate, Candidate.PROBE_REJECTED,
                            "short playlist segments=" + playlist.segments.size());
                }
                return finishProbe(candidate, Candidate.PROBE_VERIFIED,
                        "HLS VOD segments=" + playlist.segments.size()
                                + (candidate.height > 0
                                        ? " height=" + candidate.height : ""));
            }
            if (candidate.type == Candidate.TYPE_DASH) {
                DashPlaylist dash = probeDash(candidate);
                if (dash.videoRepresentations().isEmpty()) {
                    return finishProbe(candidate, Candidate.PROBE_REJECTED,
                            "DASH without video representation");
                }
                for (DashPlaylist.Representation r : dash.videoRepresentations()) {
                    if (r.height > candidate.height) candidate.height = r.height;
                }
                return finishProbe(candidate, Candidate.PROBE_VERIFIED,
                        "DASH video tracks=" + dash.videoRepresentations().size()
                                + (candidate.height > 0
                                        ? " height=" + candidate.height : ""));
            }
            // Direct file: size first, duration/height when readable.
            long size = -1;
            try {
                java.net.URLConnection conn = HttpUtil.open(candidate.url,
                        headersFor(candidate));
                if (conn instanceof java.net.HttpURLConnection) {
                    ((java.net.HttpURLConnection) conn).setRequestMethod("HEAD");
                }
                size = conn.getContentLengthLong();
                HttpUtil.disconnect(conn);
            } catch (Exception e) {
                logCandidate("PROBE direct HEAD inconclusive " + e.getMessage()
                        + " " + candidate.url);
            }
            candidate.sizeBytes = size;
            if (size > 0 && size < 2 * 1024 * 1024) {
                return finishProbe(candidate, Candidate.PROBE_REJECTED,
                        "direct tiny size=" + size);
            }
            long durationMs = -1;
            android.media.MediaMetadataRetriever retriever =
                    new android.media.MediaMetadataRetriever();
            try {
                retriever.setDataSource(candidate.url, headersFor(candidate));
                String d = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durationMs = Long.parseLong(d);
                String w = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                if (w != null && h != null) {
                    candidate.height = Math.min(
                            Integer.parseInt(w), Integer.parseInt(h));
                }
            } catch (Exception e) {
                logCandidate("PROBE direct metadata inconclusive " + e.getMessage()
                        + " " + candidate.url);
            } finally {
                try { retriever.release(); } catch (Exception ignored) { }
            }
            candidate.durationMs = durationMs;
            boolean trusted = Candidate.trustedShortHost(candidate.url);
            // Proven short (<60s) outside trusted short-clip hosts is
            // an ad creative / preview, never the main video. This
            // rejection must land before any download can start:
            // direct files are probed before download selection.
            if (!trusted && durationMs > 0 && durationMs < 60000) {
                return finishProbe(candidate, Candidate.PROBE_REJECTED,
                        "direct short durationMs=" + durationMs);
            }
            boolean ok = trusted ? (size < 0 || size >= 300 * 1024)
                    : size >= 2 * 1024 * 1024 || durationMs >= 60000;
            if (ok) {
                return finishProbe(candidate, Candidate.PROBE_VERIFIED,
                        "direct size=" + size + " durationMs=" + durationMs
                                + (candidate.height > 0
                                        ? " height=" + candidate.height : ""));
            }
            return finishProbe(candidate, Candidate.PROBE_INCONCLUSIVE,
                    "direct unknown size=" + size + " durationMs=" + durationMs
                            + " (kept, ranked below verified)");
        } catch (Throwable e) {
            // 403/timeout/DNS/etc: inconclusive, never a rejection.
            return finishProbe(candidate, Candidate.PROBE_INCONCLUSIVE,
                    "probe failed: " + e.getMessage()
                            + " (kept, ranked below verified)");
        }
    }

    private static int finishProbe(Candidate candidate, int state, String note) {
        candidate.setProbe(state, note);
        String tag = state == Candidate.PROBE_VERIFIED ? "ACCEPT probe"
                : state == Candidate.PROBE_REJECTED ? "REJECT probe"
                : "KEEP probe-inconclusive";
        logCandidate(tag + " " + note + " " + candidate.url);
        return state;
    }

    /** Compatibility wrapper: true only when fully verified. */
    public static boolean validate(Candidate candidate) {
        return probeCandidate(candidate) == Candidate.PROBE_VERIFIED;
    }
}
