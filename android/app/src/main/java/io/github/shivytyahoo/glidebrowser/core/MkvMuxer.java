package io.github.shivytyahoo.glidebrowser.core;

import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * Minimal Matroska muxer for codecs Android's MP4 muxer refuses
 * (AV1/VP9 video + AAC audio, e.g. YouTube 8K). Writes EBML header,
 * segment info, tracks and one cluster of SimpleBlocks interleaved
 * by timestamp. Samples are copied as-is from MediaExtractor.
 */
public final class MkvMuxer {

    public static String lastError = "";

    private MkvMuxer() {
    }

    public static boolean mux(File videoFile, File audioFile, File output) {
        MediaExtractor videoEx = new MediaExtractor();
        MediaExtractor audioEx = new MediaExtractor();
        try {
            videoEx.setDataSource(videoFile.getAbsolutePath());
            audioEx.setDataSource(audioFile.getAbsolutePath());
            int vTrack = selectTrack(videoEx, "video/");
            int aTrack = selectTrack(audioEx, "audio/");
            if (vTrack < 0 || aTrack < 0) {
                return false;
            }
            MediaFormat vFormat = videoEx.getTrackFormat(vTrack);
            MediaFormat aFormat = audioEx.getTrackFormat(aTrack);
            String vMime = vFormat.getString(MediaFormat.KEY_MIME);
            String codecId = codecId(vMime);
            if (codecId == null) {
                return false;
            }
            videoEx.selectTrack(vTrack);
            audioEx.selectTrack(aTrack);

            OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(output), 1 << 20);
            try {
                writeEbmlHeader(out);
                // Segment with unknown size.
                writeId(out, 0x18538067);
                writeUnknownSize(out);
                writeInfo(out);
                writeTracks(out, vFormat, aFormat, codecId);
                writeCluster(out, videoEx, audioEx);
            } finally {
                out.close();
            }
            return output.length() > 0;
        } catch (Throwable e) {
            lastError = e.toString();
            return false;
        } finally {
            videoEx.release();
            audioEx.release();
        }
    }

    private static int selectTrack(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private static String codecId(String mime) {
        if (mime == null) {
            return null;
        }
        if (mime.contains("av01")) {
            return "V_AV1";
        }
        if (mime.contains("vp9")) {
            return "V_VP9";
        }
        if (mime.contains("vp8")) {
            return "V_VP8";
        }
        if (mime.contains("avc")) {
            return "V_MPEG4/ISO/AVC";
        }
        if (mime.contains("hev") || mime.contains("hvc")) {
            return "V_MPEGH/ISO/HEVC";
        }
        return null;
    }

    private static void writeCluster(OutputStream out, MediaExtractor videoEx,
                                     MediaExtractor audioEx) throws Exception {
        writeId(out, 0x1F43B675);
        writeUnknownSize(out);
        // Cluster timestamp 0.
        ByteArrayOutputStream ts = new ByteArrayOutputStream();
        writeUint(ts, 0xE7, 0);
        out.write(ts.toByteArray());

        ByteBuffer buffer = ByteBuffer.allocate(16 << 20);
        boolean vDone = false;
        boolean aDone = false;
        while (!vDone || !aDone) {
            long vPts = vDone ? Long.MAX_VALUE : videoEx.getSampleTime();
            long aPts = aDone ? Long.MAX_VALUE : audioEx.getSampleTime();
            if (vPts < 0) {
                vDone = true;
                continue;
            }
            if (aPts < 0) {
                aDone = true;
                continue;
            }
            if (vPts <= aPts) {
                writeBlock(out, buffer, videoEx, 1, vPts);
                if (!videoEx.advance()) {
                    vDone = true;
                }
            } else {
                writeBlock(out, buffer, audioEx, 2, aPts);
                if (!audioEx.advance()) {
                    aDone = true;
                }
            }
        }
    }

    private static void writeBlock(OutputStream out, ByteBuffer buffer,
                                   MediaExtractor ex, int track, long ptsUs)
            throws Exception {
        buffer.clear();
        int size = ex.readSampleData(buffer, 0);
        if (size <= 0) {
            return;
        }
        boolean key = (ex.getSampleFlags()
                & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
        long ms = ptsUs / 1000;
        // SimpleBlock: track vint, int16 timecode, flags, payload.
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        writeId(head, 0xA3);
        writeSize(head, 4 + size);
        head.write(0x80 | track);
        head.write((int) (ms >> 8) & 0xFF);
        head.write((int) ms & 0xFF);
        head.write(key ? 0x80 : 0x00);
        out.write(head.toByteArray());
        out.write(buffer.array(), 0, size);
    }

    private static void writeEbmlHeader(OutputStream out) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeUint(body, 0x4286, 1);          // EBMLVersion
        writeUint(body, 0x42F7, 1);          // EBMLReadVersion
        writeUint(body, 0x42F2, 4);          // EBMLMaxIDLength
        writeUint(body, 0x42F3, 8);          // EBMLMaxSizeLength
        writeString(body, 0x4282, "matroska");
        writeUint(body, 0x4287, 4);          // DocTypeVersion
        writeUint(body, 0x4285, 2);          // DocTypeReadVersion
        writeElement(out, 0x1A45DFA3, body.toByteArray());
    }

    private static void writeInfo(OutputStream out) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeUint(body, 0x2AD7B1, 1000000);  // TimestampScale (ns) = 1ms
        writeString(body, 0x4D80, "GlideBrowser");
        writeString(body, 0x5741, "GlideBrowser");
        writeElement(out, 0x1549A966, body.toByteArray());
    }

    private static void writeTracks(OutputStream out, MediaFormat vFormat,
                                    MediaFormat aFormat, String codecId)
            throws Exception {
        ByteArrayOutputStream tracks = new ByteArrayOutputStream();

        ByteArrayOutputStream video = new ByteArrayOutputStream();
        writeUint(video, 0xD7, 1);           // TrackNumber
        writeUint(video, 0x73C5, 1);         // TrackUID
        writeUint(video, 0x83, 1);           // TrackType video
        writeString(video, 0x86, codecId);   // CodecID
        byte[] vPrivate = codecPrivate(vFormat);
        if (vPrivate != null) {
            writeElement(video, 0x63A2, vPrivate);
        }
        ByteArrayOutputStream vSettings = new ByteArrayOutputStream();
        writeUint(vSettings, 0xB0, intOr(vFormat, MediaFormat.KEY_WIDTH, 0));
        writeUint(vSettings, 0xBA, intOr(vFormat, MediaFormat.KEY_HEIGHT, 0));
        writeElement(video, 0xE0, vSettings.toByteArray());
        writeElement(tracks, 0xAE, video.toByteArray());

        ByteArrayOutputStream audio = new ByteArrayOutputStream();
        writeUint(audio, 0xD7, 2);
        writeUint(audio, 0x73C5, 2);
        writeUint(audio, 0x83, 2);           // TrackType audio
        writeString(audio, 0x86, "A_AAC");
        byte[] aPrivate = codecPrivate(aFormat);
        if (aPrivate != null) {
            writeElement(audio, 0x63A2, aPrivate);
        }
        ByteArrayOutputStream aSettings = new ByteArrayOutputStream();
        writeFloat(aSettings, 0xB5,
                intOr(aFormat, MediaFormat.KEY_SAMPLE_RATE, 48000));
        writeUint(aSettings, 0x9F,
                intOr(aFormat, MediaFormat.KEY_CHANNEL_COUNT, 2));
        writeElement(audio, 0xE1, aSettings.toByteArray());
        writeElement(tracks, 0xAE, audio.toByteArray());

        writeElement(out, 0x1654AE6B, tracks.toByteArray());
    }

    private static byte[] codecPrivate(MediaFormat format) {
        ByteBuffer csd = format.getByteBuffer("csd-0");
        if (csd == null) {
            return null;
        }
        byte[] data = new byte[csd.remaining()];
        csd.get(data);
        return data;
    }

    private static int intOr(MediaFormat format, String key, int fallback) {
        return format.containsKey(key) ? format.getInteger(key) : fallback;
    }

    // ---- EBML primitives ----

    private static void writeElement(OutputStream out, int id, byte[] body)
            throws Exception {
        writeId(out, id);
        writeSize(out, body.length);
        out.write(body);
    }

    private static void writeId(OutputStream out, int id) throws Exception {
        if (id > 0xFFFFFF) {
            out.write((id >> 24) & 0xFF);
        }
        if (id > 0xFFFF) {
            out.write((id >> 16) & 0xFF);
        }
        if (id > 0xFF) {
            out.write((id >> 8) & 0xFF);
        }
        out.write(id & 0xFF);
    }

    private static void writeSize(OutputStream out, long size) throws Exception {
        // 8-byte vint size, always valid.
        out.write(0x01);
        for (int shift = 48; shift >= 0; shift -= 8) {
            out.write((int) (size >> shift) & 0xFF);
        }
    }

    private static void writeUnknownSize(OutputStream out) throws Exception {
        out.write(0x01);
        for (int i = 0; i < 7; i++) {
            out.write(0xFF);
        }
    }

    private static void writeUint(OutputStream out, int id, long value)
            throws Exception {
        int bytes = 1;
        long v = value;
        while (v > 0xFF) {
            bytes++;
            v >>= 8;
        }
        writeId(out, id);
        writeSize(out, bytes);
        for (int shift = (bytes - 1) * 8; shift >= 0; shift -= 8) {
            out.write((int) (value >> shift) & 0xFF);
        }
    }

    private static void writeString(OutputStream out, int id, String value)
            throws Exception {
        writeElement(out, id, value.getBytes("UTF-8"));
    }

    private static void writeFloat(OutputStream out, int id, double value)
            throws Exception {
        writeId(out, id);
        writeSize(out, 8);
        long bits = Double.doubleToLongBits(value);
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) (bits >> shift) & 0xFF);
        }
    }
}
