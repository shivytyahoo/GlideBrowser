package io.github.shivytyahoo.glidebrowser.core;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Remuxes a downloaded MPEG-TS file (or a video TS + separate audio TS) into
 * MP4 without re-encoding, using only platform APIs.
 */
public final class Remuxer {

    private Remuxer() {
    }

    public static boolean remuxToMp4(File videoFile, File audioFile, File output) {
        return remuxInternal(videoFile, audioFile, output, true);
    }

    private static boolean remuxInternal(File videoFile, File audioFile, File output,
                                         boolean transcodeAudio) {
        if (transcodeAudio) {
            // Re-encode audio to plain AAC-LC first. Stream audio copied
            // as-is (LATM/MP3/AC3/odd AAC profiles from TS) often plays
            // silent in hardware decoders (MX Player HW) while software
            // decoding works. AAC-LC stereo plays everywhere.
            File audioSourceFile = audioFile != null && audioFile.exists()
                    ? audioFile : videoFile;
            File tempAudio = new File(output.getParentFile(),
                    "audio-aac-" + System.currentTimeMillis() + ".m4a");
            try {
                // No re-encode needed: grouped ADTS frames are split
                // during copy remux below, which fixes HW silence fast.
                if (false && transcodeAudioToAac(audioSourceFile, tempAudio)) {
                    boolean ok = remuxInternal(videoFile, tempAudio, output, false);
                    tempAudio.delete();
                    if (ok) {
                        return true;
                    }
                }
            } catch (Exception ignored) {
                tempAudio.delete();
            }
            if (PauseGate.cancelled) {
                return false;
            }
            // Fall through to plain copy remux.
        }
        MediaExtractor videoExtractor = new MediaExtractor();
        MediaExtractor audioExtractor = null;
        MediaMuxer muxer = null;
        try {
            videoExtractor.setDataSource(videoFile.getAbsolutePath());
            int videoTrack = findTrack(videoExtractor, "video/");
            int audioTrack = -1;
            MediaExtractor audioSource = null;

            if (audioFile != null && audioFile.exists()) {
                audioExtractor = new MediaExtractor();
                audioExtractor.setDataSource(audioFile.getAbsolutePath());
                audioTrack = findTrack(audioExtractor, "audio/");
                if (audioTrack >= 0) {
                    audioSource = audioExtractor;
                }
            }
            if (audioSource == null) {
                audioTrack = findTrack(videoExtractor, "audio/");
                if (audioTrack >= 0) {
                    audioSource = videoExtractor;
                }
            }
            if (videoTrack < 0 && audioTrack < 0) {
                return false;
            }

            File parent = output.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            if (output.exists()) {
                output.delete();
            }
            muxer = new MediaMuxer(output.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            int outVideo = -1;
            int outAudio = -1;
            if (videoTrack >= 0) {
                videoExtractor.selectTrack(videoTrack);
                MediaFormat format = videoExtractor.getTrackFormat(videoTrack);
                outVideo = muxer.addTrack(format);
                if (format.containsKey("rotation-degrees")) {
                    muxer.setOrientationHint(format.getInteger("rotation-degrees"));
                }
            }
            if (audioSource != null && audioTrack >= 0) {
                audioSource.selectTrack(audioTrack);
                outAudio = muxer.addTrack(audioSource.getTrackFormat(audioTrack));
            }
            muxer.start();

            long videoOffset = -1;
            long audioOffset = -1;
            boolean videoDone = outVideo < 0;
            boolean audioDone = outAudio < 0;
            ByteBuffer buffer = ByteBuffer.allocate(2 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long pcmBytes = 0;
            long fedBytes = 0;
            int fedSamples = 0;
            String firstSamples = "";
            int pcmMax = 0;
            long encodedBytes = 0;
            int encodedSamples = 0;
            String decoderFormat = "";
            String encoderFormat = "";

            if (audioSource == videoExtractor && outVideo >= 0 && outAudio >= 0) {
                // One file carries both tracks: samples arrive interleaved.
                long offset = -1;
                while (true) {
                    if (PauseGate.cancelled) {
                        return false;
                    }
                    int track = videoExtractor.getSampleTrackIndex();
                    long pts = videoExtractor.getSampleTime();
                    if (track < 0 || pts < 0) {
                        break;
                    }
                    if (offset < 0) {
                        offset = pts;
                    }
                    int outTrack = track == videoTrack ? outVideo : outAudio;
                    try {
                        MediaFormat vf = videoExtractor.getTrackFormat(videoTrack);
                        if (vf.containsKey(MediaFormat.KEY_DURATION)) {
                            long dur = vf.getLong(MediaFormat.KEY_DURATION);
                            if (dur > 0) {
                                transcodePercent = (int) Math.min(100,
                                        (pts - offset) * 100 / dur);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    writeSample(videoExtractor, muxer, outTrack, buffer, info, offset);
                    if (!videoExtractor.advance()) {
                        break;
                    }
                }
                muxer.stop();
                return output.exists() && output.length() > 0;
            }

            while (!videoDone || !audioDone) {
                long videoPts = videoDone ? Long.MAX_VALUE : videoExtractor.getSampleTime();
                long audioPts = audioDone ? Long.MAX_VALUE : audioSource.getSampleTime();
                if (videoPts < 0) {
                    videoDone = true;
                    continue;
                }
                if (audioPts < 0) {
                    audioDone = true;
                    continue;
                }
                if (videoPts <= audioPts) {
                    if (videoOffset < 0) {
                        videoOffset = videoPts;
                    }
                    writeSample(videoExtractor, muxer, outVideo, buffer, info, videoOffset);
                    if (!videoExtractor.advance()) {
                        videoDone = true;
                    }
                } else {
                    if (audioOffset < 0) {
                        audioOffset = audioPts;
                    }
                    writeSample(audioSource, muxer, outAudio, buffer, info, audioOffset);
                    if (!audioSource.advance()) {
                        audioDone = true;
                    }
                }
            }
            muxer.stop();
            return output.exists() && output.length() > 0;
        } catch (Exception e) {
            lastTranscodeInfo = "error: " + e;
            if (output.exists()) {
                output.delete();
            }
            return false;
        } finally {
            try {
                if (muxer != null) {
                    muxer.release();
                }
            } catch (Exception ignored) {
            }
            videoExtractor.release();
            if (audioExtractor != null) {
                audioExtractor.release();
            }
        }
    }

    public static volatile int transcodePercent = -1;
    public static volatile String lastTranscodeInfo = "";

    public static String audioInfo(File input) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(input.getAbsolutePath());
            int track = findTrack(extractor, "audio/");
            if (track < 0) {
                return "no audio track";
            }
            MediaFormat f = extractor.getTrackFormat(track);
            return f.getString(MediaFormat.KEY_MIME)
                    + " profile=" + (f.containsKey(MediaFormat.KEY_AAC_PROFILE)
                            ? f.getInteger(MediaFormat.KEY_AAC_PROFILE) : -1)
                    + " ch=" + (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : -1)
                    + " rate=" + (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? f.getInteger(MediaFormat.KEY_SAMPLE_RATE) : -1)
                    + " csd=" + csdHex(f);
        } catch (Exception e) {
            return "audio info error: " + e.getMessage();
        } finally {
            extractor.release();
        }
    }

    private static void writeAdtsHeader(ByteBuffer buffer, int frameLength,
                                        int sampleRate, int channels) {
        int freqIndex = 4; // 48000
        int[] rates = {96000, 88200, 64000, 48000, 44100, 32000,
                24000, 22050, 16000, 12000, 11025, 8000, 7350};
        for (int i = 0; i < rates.length; i++) {
            if (rates[i] == sampleRate) {
                freqIndex = i;
                break;
            }
        }
        int profile = 2; // AAC-LC
        buffer.put(0, (byte) 0xFF);
        buffer.put(1, (byte) 0xF1);
        buffer.put(2, (byte) (((profile - 1) << 6) + (freqIndex << 2)
                + (channels >> 2)));
        buffer.put(3, (byte) (((channels & 3) << 6) + (frameLength >> 11)));
        buffer.put(4, (byte) ((frameLength & 0x7FF) >> 3));
        buffer.put(5, (byte) (((frameLength & 7) << 5) + 0x1F));
        buffer.put(6, (byte) 0xFC);
    }

    private static String csdHex(MediaFormat f) {
        if (!f.containsKey("csd-0")) {
            return "none";
        }
        ByteBuffer csd = f.getByteBuffer("csd-0").duplicate();
        StringBuilder hex = new StringBuilder();
        while (csd.hasRemaining()) {
            hex.append(String.format("%02x", csd.get() & 0xFF));
        }
        return hex.toString();
    }

    static boolean isAlreadyAacLc(File input) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(input.getAbsolutePath());
            int track = findTrack(extractor, "audio/");
            if (track < 0) {
                return false;
            }
            MediaFormat format = extractor.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            int profile = format.containsKey(MediaFormat.KEY_AAC_PROFILE)
                    ? format.getInteger(MediaFormat.KEY_AAC_PROFILE) : -1;
            return "audio/mp4a-latm".equals(mime) && channels <= 2
                    && (profile == 2 || profile == -1);
        } catch (Exception e) {
            return false;
        } finally {
            extractor.release();
        }
    }

    /** Decode the first audio track and re-encode as AAC-LC in an M4A file. */
    static boolean transcodeAudioToAac(File input, File output) {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        try {
            extractor.setDataSource(input.getAbsolutePath());
            int track = findTrack(extractor, "audio/");
            if (track < 0) {
                return false;
            }
            extractor.selectTrack(track);
            MediaFormat inFormat = extractor.getTrackFormat(track);
            String mime = inFormat.getString(MediaFormat.KEY_MIME);
            int sampleRate = inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 48000;
            int channels = inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            if (sampleRate <= 0) {
                sampleRate = 48000;
            }
            final int sourceChannels = channels <= 0 ? 2 : channels;
            if (channels <= 0 || channels > 2) {
                channels = 2;
            }

            decoder = MediaCodec.createDecoderByType(mime);
            MediaFormat cleanFormat = MediaFormat.createAudioFormat(
                    mime, sampleRate, sourceChannels);
            // Samples in these files group many AAC frames together;
            // the decoder only accepts them wrapped as ADTS.
            cleanFormat.setInteger(MediaFormat.KEY_IS_ADTS, 1);
            if (inFormat.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
                cleanFormat.setInteger(MediaFormat.KEY_AAC_PROFILE,
                        inFormat.getInteger(MediaFormat.KEY_AAC_PROFILE));
            }
            cleanFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            decoder.configure(cleanFormat, null, null, 0);
            decoder.start();

            MediaFormat outFormat = MediaFormat.createAudioFormat(
                    "audio/mp4a-latm", sampleRate, channels);
            outFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, 2); // AAC-LC
            outFormat.setInteger(MediaFormat.KEY_BIT_RATE, 160000);
            outFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            encoder = MediaCodec.createEncoderByType("audio/mp4a-latm");
            encoder.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            if (output.exists()) {
                output.delete();
            }
            muxer = new MediaMuxer(output.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxerTrack = -1;
            boolean muxerStarted = false;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long pcmBytes = 0;
            long fedBytes = 0;
            int fedSamples = 0;
            String firstSamples = "";
            int pcmMax = 0;
            long encodedBytes = 0;
            int encodedSamples = 0;
            String decoderFormat = "";
            String encoderFormat = "";
            boolean inputDone = false;
            boolean decoderDone = false;
            boolean encoderDone = false;
            boolean encoderEosQueued = false;
            java.util.ArrayDeque<byte[]> pendingFrames =
                    new java.util.ArrayDeque<byte[]>();
            long pendingPts = 0;
            ByteBuffer sampleBuffer = ByteBuffer.allocate(1024 * 1024);
            long firstPts = -1;

            long durationUs = inFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? inFormat.getLong(MediaFormat.KEY_DURATION) : 0;
            transcodePercent = 0;
            long lastProgressAt = System.currentTimeMillis();
            int lastPercent = 0;
            while (!encoderDone) {
                if (transcodePercent != lastPercent) {
                    lastPercent = transcodePercent;
                    lastProgressAt = System.currentTimeMillis();
                }
                if (!PauseGate.await()) {
                    transcodePercent = -1;
                    lastTranscodeInfo = "cancelled fedSamples=" + fedSamples
                            + " pcmBytes=" + pcmBytes;
                    return false;
                }
                if (!inputDone) {
                    if (pendingFrames.isEmpty()) {
                        sampleBuffer.clear();
                        int size = extractor.readSampleData(sampleBuffer, 0);
                        if (size < 0) {
                            inputDone = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            if (durationUs > 0) {
                                transcodePercent = (int) Math.min(100,
                                        pts * 100 / durationUs);
                            }
                            if (firstPts < 0) {
                                firstPts = pts;
                            }
                            pendingPts = Math.max(0, pts - firstPts);
                            fedBytes += size;
                            fedSamples++;
                            // Split grouped ADTS frames; decoder takes one
                            // frame per input buffer.
                            int offset = 0;
                            while (offset + 7 <= size
                                    && (sampleBuffer.get(offset) & 0xFF) == 0xFF
                                    && (sampleBuffer.get(offset + 1) & 0xF0) == 0xF0) {
                                int frameLength =
                                        ((sampleBuffer.get(offset + 3) & 0x03) << 11)
                                                | ((sampleBuffer.get(offset + 4) & 0xFF) << 3)
                                                | ((sampleBuffer.get(offset + 5) & 0xFF) >> 5);
                                if (frameLength < 7 || offset + frameLength > size) {
                                    break;
                                }
                                byte[] frame = new byte[frameLength];
                                sampleBuffer.position(offset);
                                sampleBuffer.get(frame, 0, frameLength);
                                pendingFrames.add(frame);
                                offset += frameLength;
                            }
                            if (pendingFrames.isEmpty()) {
                                byte[] whole = new byte[size];
                                sampleBuffer.position(0);
                                sampleBuffer.get(whole, 0, size);
                                pendingFrames.add(whole);
                            }
                            extractor.advance();
                        }
                    }
                    if (inputDone && pendingFrames.isEmpty()) {
                        int inIndex = decoder.dequeueInputBuffer(0);
                        if (inIndex >= 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        } else {
                            inputDone = false;
                            pendingFrames.add(new byte[0]);
                        }
                    } else if (!pendingFrames.isEmpty()) {
                        int inIndex = decoder.dequeueInputBuffer(0);
                        if (inIndex >= 0) {
                            byte[] frame = pendingFrames.poll();
                            if (frame.length == 0) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                ByteBuffer inBuffer = decoder.getInputBuffer(inIndex);
                                inBuffer.clear();
                                inBuffer.put(frame);
                                decoder.queueInputBuffer(inIndex, 0, frame.length,
                                        pendingPts, 0);
                                pendingPts += 1024L * 1000000L
                                        / Math.max(1, sampleRate);
                            }
                        }
                    }
                }

                if (!decoderDone) {
                    int decIndex = decoder.dequeueOutputBuffer(info, 1000);
                    if (decIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        decoderFormat = decoder.getOutputFormat().toString();
                    } else if (decIndex >= 0) {
                        ByteBuffer pcm = decoder.getOutputBuffer(decIndex);
                        if (info.size > 0 && pcm != null) {
                            pcmBytes += info.size;
                            java.nio.ShortBuffer scan = pcm.duplicate()
                                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                            while (scan.hasRemaining()) {
                                int v = Math.abs(scan.get());
                                if (v > pcmMax) {
                                    pcmMax = v;
                                }
                            }
                            pcm.position(info.offset);
                            pcm.limit(info.offset + info.size);
                            if (sourceChannels > 2) {
                                // Downmix to stereo: keep front L/R (16-bit PCM).
                                ByteBuffer stereo = ByteBuffer.allocate(
                                        info.size / sourceChannels * 2);
                                java.nio.ShortBuffer inShorts = pcm.asShortBuffer();
                                java.nio.ShortBuffer outShorts = stereo.asShortBuffer();
                                while (inShorts.remaining() >= sourceChannels) {
                                    outShorts.put(inShorts.get());
                                    outShorts.put(inShorts.get());
                                    for (int c = 2; c < sourceChannels; c++) {
                                        inShorts.get();
                                    }
                                }
                                stereo.limit(outShorts.position() * 2);
                                stereo.position(0);
                                pcm = stereo;
                                info.size = stereo.limit();
                                info.offset = 0;
                            }
                            long chunkPts = info.presentationTimeUs;
                            while (pcm.hasRemaining()) {
                                int encIndex = encoder.dequeueInputBuffer(10000);
                                if (encIndex < 0) {
                                    continue;
                                }
                                ByteBuffer encBuffer = encoder.getInputBuffer(encIndex);
                                encBuffer.clear();
                                int chunk = Math.min(pcm.remaining(), encBuffer.capacity());
                                int oldLimit = pcm.limit();
                                pcm.limit(pcm.position() + chunk);
                                encBuffer.put(pcm);
                                pcm.limit(oldLimit);
                                encoder.queueInputBuffer(encIndex, 0, chunk, chunkPts, 0);
                                // 16-bit PCM: advance PTS by frames written.
                                int frameBytes = Math.max(2, channels * 2);
                                chunkPts += (long) (chunk / frameBytes) * 1000000L
                                        / Math.max(1, sampleRate);
                            }
                        }
                        boolean eos = (info.flags
                                & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        decoder.releaseOutputBuffer(decIndex, false);
                        if (eos) {
                            decoderDone = true;
                        }
                    }
                }

                if (decoderDone && !encoderEosQueued) {
                    int encIndex = encoder.dequeueInputBuffer(0);
                    if (encIndex >= 0) {
                        encoder.queueInputBuffer(encIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        encoderEosQueued = true;
                    }
                }

                int encOut = encoder.dequeueOutputBuffer(info, 0);
                if (encOut == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    encoderFormat = encoder.getOutputFormat().toString();
                    muxerTrack = muxer.addTrack(encoder.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (encOut >= 0) {
                    ByteBuffer encoded = encoder.getOutputBuffer(encOut);
                    if (muxerStarted && info.size > 0 && encoded != null
                            && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        encoded.position(info.offset);
                        encoded.limit(info.offset + info.size);
                        muxer.writeSampleData(muxerTrack, encoded, info);
                        encodedBytes += info.size;
                        encodedSamples++;
                    }
                    boolean eos = (info.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    encoder.releaseOutputBuffer(encOut, false);
                    if (eos) {
                        encoderDone = true;
                    }
                }
            }
            if (muxerStarted) {
                muxer.stop();
            }
            lastTranscodeInfo = "fedBytes=" + fedBytes + " fedSamples=" + fedSamples
                    + " pcmBytes=" + pcmBytes + " pcmMax=" + pcmMax
                    + " encodedBytes=" + encodedBytes
                    + " encodedSamples=" + encodedSamples
                    + " firstSamples=" + firstSamples
                    + " decoder=" + decoderFormat
                    + " encoder=" + encoderFormat;
            return muxerStarted && output.exists() && output.length() > 0;
        } catch (Exception e) {
            lastTranscodeInfo = "error: " + e;
            if (output.exists()) {
                output.delete();
            }
            return false;
        } finally {
            try {
                if (muxer != null) {
                    muxer.release();
                }
            } catch (Exception ignored) {
            }
            try {
                if (encoder != null) {
                    encoder.stop();
                    encoder.release();
                }
            } catch (Exception ignored) {
            }
            try {
                if (decoder != null) {
                    decoder.stop();
                    decoder.release();
                }
            } catch (Exception ignored) {
            }
            extractor.release();
        }
    }

    /** Fast path: remux straight from input fd to output fd, no copies. */
    public static boolean remuxFd(java.io.FileDescriptor inputFd,
                                  java.io.FileDescriptor outputFd) {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            extractor.setDataSource(inputFd);
            int videoTrack = findTrack(extractor, "video/");
            int audioTrack = findTrack(extractor, "audio/");
            if (videoTrack < 0 && audioTrack < 0) {
                return false;
            }
            muxer = new MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outVideo = -1;
            int outAudio = -1;
            long durationUs = 0;
            if (videoTrack >= 0) {
                extractor.selectTrack(videoTrack);
                MediaFormat f = extractor.getTrackFormat(videoTrack);
                outVideo = muxer.addTrack(f);
                if (f.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = f.getLong(MediaFormat.KEY_DURATION);
                }
            }
            if (audioTrack >= 0) {
                extractor.selectTrack(audioTrack);
                outAudio = muxer.addTrack(extractor.getTrackFormat(audioTrack));
            }
            muxer.start();
            ByteBuffer buffer = ByteBuffer.allocate(2 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long offset = -1;
            transcodePercent = 0;
            while (true) {
                if (PauseGate.cancelled) {
                    return false;
                }
                if (!PauseGate.await()) {
                    return false;
                }
                int track = extractor.getSampleTrackIndex();
                long pts = extractor.getSampleTime();
                if (track < 0 || pts < 0) {
                    break;
                }
                if (offset < 0) {
                    offset = pts;
                }
                if (durationUs > 0) {
                    transcodePercent = (int) Math.min(100,
                            (pts - offset) * 100 / durationUs);
                }
                int outTrack = track == videoTrack ? outVideo : outAudio;
                if (outTrack >= 0) {
                    writeSample(extractor, muxer, outTrack, buffer, info, offset);
                }
                if (!extractor.advance()) {
                    break;
                }
            }
            muxer.stop();
            transcodePercent = 100;
            return true;
        } catch (Exception e) {
            lastTranscodeInfo = "error: " + e;
            return false;
        } finally {
            try {
                if (muxer != null) {
                    muxer.release();
                }
            } catch (Exception ignored) {
            }
            extractor.release();
        }
    }

    private static int findTrack(MediaExtractor extractor, String mimePrefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    private static void writeSample(MediaExtractor extractor, MediaMuxer muxer, int outTrack,
                                    ByteBuffer buffer, MediaCodec.BufferInfo info,
                                    long offset) throws IOException {
        buffer.clear();
        int size = extractor.readSampleData(buffer, 0);
        if (size < 0) {
            return;
        }
        info.offset = 0;
        info.size = size;
        info.presentationTimeUs = Math.max(0, extractor.getSampleTime() - offset);
        int flags = extractor.getSampleFlags();
        info.flags = 0;
        if ((flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            info.flags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
        }
        if (size > 7 && (buffer.get(0) & 0xFF) == 0xFF
                && (buffer.get(1) & 0xF0) == 0xF0) {
            // Grouped ADTS frames: write each frame as its own MP4 sample
            // (header stripped). Hardware decoders reject grouped samples.
            int sampleRate = 48000;
            try {
                int trackIndex = extractor.getSampleTrackIndex();
                if (trackIndex >= 0) {
                    MediaFormat f = extractor.getTrackFormat(trackIndex);
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                }
            } catch (Exception ignored) {
            }
            long basePts = info.presentationTimeUs;
            int frameIndex = 0;
            int pos = 0;
            while (pos + 7 <= size
                    && (buffer.get(pos) & 0xFF) == 0xFF
                    && (buffer.get(pos + 1) & 0xF0) == 0xF0) {
                int frameLength = ((buffer.get(pos + 3) & 0x03) << 11)
                        | ((buffer.get(pos + 4) & 0xFF) << 3)
                        | ((buffer.get(pos + 5) & 0xFF) >> 5);
                if (frameLength < 7 || pos + frameLength > size) {
                    break;
                }
                info.offset = pos + 7;
                info.size = frameLength - 7;
                info.presentationTimeUs = basePts
                        + frameIndex * 1024L * 1000000L / Math.max(1, sampleRate);
                info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME;
                muxer.writeSampleData(outTrack, buffer, info);
                pos += frameLength;
                frameIndex++;
            }
            if (frameIndex > 0) {
                return;
            }
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs = basePts;
        }
        muxer.writeSampleData(outTrack, buffer, info);
    }
}
