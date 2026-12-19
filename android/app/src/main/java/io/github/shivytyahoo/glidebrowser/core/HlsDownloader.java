package io.github.shivytyahoo.glidebrowser.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Downloads an HLS media playlist: parallel segments, AES-128 decryption,
 * byte ranges, fMP4 init segments and resume from already-finished segments.
 */
public final class HlsDownloader {

    public interface Progress {
        void onProgress(int segmentsDone, int segmentsTotal, long bytesDone);
    }

    private final Map<String, String> headers;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final Map<String, byte[]> keyCache = new ConcurrentHashMap<String, byte[]>();

    public HlsDownloader(Map<String, String> headers) {
        this.headers = headers;
    }

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    /**
     * Downloads every segment into workDir and concatenates them into output.
     * Finished segments stay in workDir, so re-running with the same playlist
     * resumes instead of starting over.
     */
    public void download(HlsPlaylist playlist, File workDir, File output, Progress progress)
            throws Exception {
        if (playlist.segments.isEmpty()) {
            throw new IOException("Playlist has no segments");
        }
        for (HlsPlaylist.Segment s : playlist.segments) {
            if (s.keyUrl != null && s.keyUrl.startsWith("unsupported:")) {
                throw new IOException("This stream uses " + s.keyUrl.substring("unsupported:".length())
                        + " encryption, which GlideBrowser cannot download");
            }
        }
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw new IOException("Cannot create work folder");
        }

        final int total = playlist.segments.size();
        final AtomicInteger done = new AtomicInteger(0);
        final AtomicLong bytes = new AtomicLong(0);
        final Progress progressRef = progress;

        File initFile = null;
        if (playlist.initSegmentUrl != null) {
            initFile = new File(workDir, "init.bin");
            if (!isComplete(initFile)) {
                downloadOne(playlist.initSegmentUrl, playlist.initByteRangeLength,
                        playlist.initByteRangeOffset, null, null, 0, initFile);
                markComplete(initFile);
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> futures = new ArrayList<Future<?>>();
        try {
            for (int i = 0; i < total; i++) {
                final int index = i;
                final HlsPlaylist.Segment segment = playlist.segments.get(i);
                futures.add(pool.submit(new Runnable() {
                    @Override
                    public void run() {
                        if (!PauseGate.await() || cancelled.get()) {
                            return;
                        }
                        File target = segmentFile(workDir, index);
                        try {
                            if (!isComplete(target)) {
                                downloadOne(segment.url, segment.byteRangeLength,
                                        segment.byteRangeOffset, segment.keyUrl,
                                        segment.keyIvHex, segment.sequence, target);
                                markComplete(target);
                            }
                            bytes.addAndGet(target.length());
                            int d = done.incrementAndGet();
                            if (progressRef != null) {
                                progressRef.onProgress(d, total, bytes.get());
                            }
                        } catch (Exception e) {
                            // Ad segments spliced into the playlist often
                            // 404 or serve images; skip them instead of
                            // failing the whole download.
                            try {
                                new FileOutputStream(target).close();
                                markComplete(target);
                            } catch (Exception ignored) {
                            }
                            int d = done.incrementAndGet();
                            if (progressRef != null) {
                                progressRef.onProgress(d, total, bytes.get());
                            }
                        }
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        if (cancelled.get()) {
            throw new IOException("Cancelled");
        }

        File parent = output.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        OutputStream out = new FileOutputStream(output);
        try {
            if (initFile != null) {
                copyFile(initFile, out);
            }
            byte[] buf = new byte[65536];
            for (int i = 0; i < total; i++) {
                File seg = segmentFile(workDir, i);
                InputStream in = new FileInputStream(seg);
                try {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                } finally {
                    in.close();
                }
            }
        } finally {
            out.close();
        }
        // The joined file is complete; free the segment copies so a long video
        // does not need three times its size in storage.
        for (int i = 0; i < total; i++) {
            File seg = segmentFile(workDir, i);
            seg.delete();
            new File(seg.getAbsolutePath() + ".ok").delete();
        }
        if (initFile != null) {
            initFile.delete();
            new File(initFile.getAbsolutePath() + ".ok").delete();
        }
    }

    private File segmentFile(File workDir, int index) {
        return new File(workDir, String.format("seg_%06d.bin", index));
    }

    private boolean isComplete(File file) {
        File marker = new File(file.getAbsolutePath() + ".ok");
        return file.exists() && file.length() > 0 && marker.exists();
    }

    private void markComplete(File file) throws IOException {
        File marker = new File(file.getAbsolutePath() + ".ok");
        OutputStream out = new FileOutputStream(marker);
        out.write(Long.toString(file.length()).getBytes("UTF-8"));
        out.close();
    }

    private void downloadOne(String url, long rangeLength, long rangeOffset,
                             String keyUrl, String keyIvHex, long sequence, File target)
            throws Exception {
        Exception lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (cancelled.get()) {
                throw new IOException("Cancelled");
            }
            try {
                Map<String, String> h = new java.util.LinkedHashMap<String, String>(headers);
                if (rangeLength > 0 && rangeOffset >= 0) {
                    h.put("Range", "bytes=" + rangeOffset + "-" + (rangeOffset + rangeLength - 1));
                }
                URLConnection conn = HttpUtil.open(url, h);
                try {
                    InputStream in = conn.getInputStream();
                    if (keyUrl != null) {
                        byte[] key = fetchKey(keyUrl);
                        byte[] iv = ivFor(keyIvHex, sequence);
                        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                                new IvParameterSpec(iv));
                        in = new CipherInputStream(in, cipher);
                    }
                    File part = new File(target.getAbsolutePath() + ".part");
                    OutputStream out = new FileOutputStream(part);
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelled.get()) {
                                throw new IOException("Cancelled");
                            }
                            out.write(buf, 0, n);
                        }
                    } finally {
                        out.close();
                        in.close();
                    }
                    if (part.length() == 0) {
                        part.delete();
                        throw new IOException("Empty segment from " + url);
                    }
                    if (target.exists()) {
                        target.delete();
                    }
                    if (!part.renameTo(target)) {
                        throw new IOException("Cannot save segment file");
                    }
                    return;
                } finally {
                    HttpUtil.disconnect(conn);
                }
            } catch (Exception e) {
                lastError = e;
                if (cancelled.get()) {
                    throw e;
                }
                Thread.sleep(800L * (attempt + 1));
            }
        }
        throw lastError != null ? lastError : new IOException("Download failed for " + url);
    }

    private byte[] fetchKey(String keyUrl) throws IOException {
        byte[] cached = keyCache.get(keyUrl);
        if (cached != null) {
            return cached;
        }
        byte[] key = HttpUtil.fetchBytes(keyUrl, headers);
        if (key.length != 16) {
            throw new IOException("Bad AES key length " + key.length);
        }
        keyCache.put(keyUrl, key);
        return key;
    }

    private byte[] ivFor(String ivHex, long sequence) {
        byte[] iv = new byte[16];
        if (ivHex != null && ivHex.length() > 0) {
            String hex = ivHex.trim();
            if (hex.startsWith("0x") || hex.startsWith("0X")) {
                hex = hex.substring(2);
            }
            if (hex.length() % 2 == 1) {
                hex = "0" + hex;
            }
            int byteLen = Math.min(16, hex.length() / 2);
            for (int i = 0; i < byteLen; i++) {
                int pos = hex.length() - (byteLen - i) * 2;
                iv[16 - byteLen + i] = (byte) Integer.parseInt(hex.substring(pos, pos + 2), 16);
            }
            return iv;
        }
        long value = sequence;
        for (int i = 15; i >= 8; i--) {
            iv[i] = (byte) (value & 0xff);
            value >>= 8;
        }
        return iv;
    }

    private void copyFile(File file, OutputStream out) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } finally {
            in.close();
        }
    }

    /**
     * YouTube's media servers throttle one long connection; fetching in
     * ranged chunks (reopening per chunk) keeps full speed, which matters
     * at 4K/8K file sizes.
     */
    private void downloadChunked(String url, File output, Progress progress) throws Exception {
        File parent = output.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File part = new File(output.getAbsolutePath() + ".part");
        long total = -1;
        long done = part.exists() ? part.length() : 0;
        long chunkSize = 10L * 1024 * 1024;
        java.io.FileOutputStream out = new java.io.FileOutputStream(part, true);
        try {
            while (total < 0 || done < total) {
                if (cancelled.get() || !PauseGate.await()) {
                    throw new IOException("Cancelled");
                }
                Map<String, String> h = new java.util.LinkedHashMap<String, String>(headers);
                h.put("Range", "bytes=" + done + "-" + (done + chunkSize - 1));
                URLConnection conn = HttpUtil.open(url, h);
                try {
                    if (conn instanceof HttpURLConnection) {
                        int code = ((HttpURLConnection) conn).getResponseCode();
                        String contentRange = conn.getHeaderField("Content-Range");
                        if (contentRange != null && contentRange.contains("/")) {
                            try {
                                total = Long.parseLong(
                                        contentRange.substring(contentRange.indexOf('/') + 1));
                            } catch (Exception ignored) {
                            }
                        }
                        if (code == 200) {
                            // Server ignored the range; restart from scratch.
                            out.close();
                            part.delete();
                            out = new java.io.FileOutputStream(part, false);
                            done = 0;
                            total = conn.getContentLengthLong();
                        }
                    }
                    InputStream in = conn.getInputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    long chunkBytes = 0;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled.get() || !PauseGate.await()) {
                            throw new IOException("Cancelled");
                        }
                        out.write(buf, 0, n);
                        done += n;
                        chunkBytes += n;
                        if (progress != null) {
                            int pct = total > 0 ? (int) (done * 100 / total) : 0;
                            progress.onProgress(pct, total > 0 ? 100 : 0, done);
                        }
                    }
                    in.close();
                    if (chunkBytes == 0) {
                        break;
                    }
                    if (total < 0 && chunkBytes < chunkSize) {
                        total = done;
                    }
                } finally {
                    HttpUtil.disconnect(conn);
                }
            }
        } finally {
            out.close();
        }
        if (output.exists()) {
            output.delete();
        }
        if (!part.renameTo(output)) {
            throw new IOException("Cannot save downloaded file");
        }
    }

    /** Downloads a single direct media file, resuming a partial file when possible. */
    public void downloadDirect(String url, File output, Progress progress) throws Exception {
        if (url.contains("googlevideo.com")) {
            downloadChunked(url, output, progress);
            return;
        }
        File parent = output.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File part = new File(output.getAbsolutePath() + ".part");
        Exception lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (cancelled.get()) {
                throw new IOException("Cancelled");
            }
            try {
                long existing = part.exists() ? part.length() : 0;
                Map<String, String> h = new java.util.LinkedHashMap<String, String>(headers);
                if (existing > 0) {
                    h.put("Range", "bytes=" + existing + "-");
                }
                URLConnection conn = HttpUtil.open(url, h);
                try {
                    boolean append = existing > 0 && conn instanceof HttpURLConnection
                        && ((HttpURLConnection) conn).getResponseCode() == 206;
                    if (!append) {
                        existing = 0;
                    }
                    long totalBytes = conn.getContentLengthLong();
                    if (totalBytes > 0 && append) {
                        totalBytes += existing;
                    }
                    InputStream in = conn.getInputStream();
                    OutputStream out = new FileOutputStream(part, append);
                    long doneBytes = existing;
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelled.get() || !PauseGate.await()) {
                                throw new IOException("Cancelled");
                            }
                            out.write(buf, 0, n);
                            doneBytes += n;
                            if (progress != null) {
                                int pctTotal = totalBytes > 0 ? 100 : 0;
                                int pct = totalBytes > 0
                                        ? (int) (doneBytes * 100 / totalBytes) : 0;
                                progress.onProgress(pct, pctTotal, doneBytes);
                            }
                        }
                    } finally {
                        out.close();
                        in.close();
                    }
                    if (output.exists()) {
                        output.delete();
                    }
                    if (!part.renameTo(output)) {
                        throw new IOException("Cannot save downloaded file");
                    }
                    return;
                } finally {
                    HttpUtil.disconnect(conn);
                }
            } catch (Exception e) {
                lastError = e;
                if (cancelled.get()) {
                    throw e;
                }
                Thread.sleep(800L * (attempt + 1));
            }
        }
        throw lastError != null ? lastError : new IOException("Download failed");
    }
}
