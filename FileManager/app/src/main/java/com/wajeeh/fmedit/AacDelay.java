package com.wajeeh.fmedit;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Measures how much silence this phone's AAC encoder puts before the sound: a known noise is encoded and
 * decoded again, and the place where it comes out is compared with the place where it went in.
 */
public final class AacDelay {
    private AacDelay() {
    }

    private static final int AT = 8192, LEN = 2048, TOTAL = 24576, MAX = 8192;

    /** Sound frames of silence in front: 0 when no sound was encoded, -1 when it cannot be measured. */
    public static int of(MediaTranscoder.Job job) {
        if (job.madeSoundEncoder == null) return 0;
        MediaCodec enc = null, dec = null;
        try {
            int ch = job.madeSoundChannels, rate = job.madeSoundRate;
            short[] sent = new short[TOTAL];
            Random random = new Random(7);
            for (int i = AT; i < AT + LEN; i++) sent[i] = (short) (random.nextInt(16000) - 8000);
            byte[] pcm = new byte[TOTAL * ch * 2];
            ByteBuffer in = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            for (short s : sent) for (int c = 0; c < ch; c++) in.putShort(s);

            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, job.madeSoundBitrate);
            enc = MediaCodec.createByCodecName(job.madeSoundEncoder);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            List<byte[]> blocks = new ArrayList<byte[]>();
            List<byte[]> raw = new ArrayList<byte[]>();
            for (int p = 0; p < pcm.length; p += 4096) {
                raw.add(java.util.Arrays.copyOfRange(pcm, p, Math.min(pcm.length, p + 4096)));
            }
            MediaFormat made = run(enc, raw, blocks);

            dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            dec.configure(made, null, null, 0);
            dec.start();
            List<byte[]> heard = new ArrayList<byte[]>();
            MediaFormat out = run(dec, blocks, heard);
            int outCh = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            short[] got = new short[TOTAL + MAX];
            int n = 0;
            for (byte[] b : heard) {
                java.nio.ShortBuffer s = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                for (int i = 0; i < s.limit() && n < got.length; i += outCh) got[n++] = s.get(i);
            }
            return lag(sent, got, AT, LEN, MAX);
        } catch (Throwable t) {
            return -1;
        } finally {
            if (enc != null) enc.release();
            if (dec != null) dec.release();
        }
    }

    /** Gives every block to the codec and collects what comes out; returns the output format. */
    private static MediaFormat run(MediaCodec codec, List<byte[]> in, List<byte[]> out) throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        MediaFormat format = null;
        int next = 0;
        long began = System.currentTimeMillis();
        while (System.currentTimeMillis() - began < 10000) {
            if (next <= in.size()) {
                int i = codec.dequeueInputBuffer(1000);
                if (i >= 0) {
                    if (next == in.size()) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    } else {
                        codec.getInputBuffer(i).put(in.get(next));
                        codec.queueInputBuffer(i, 0, in.get(next).length, next * 1000L, 0);
                    }
                    next++;
                }
            }
            int o = codec.dequeueOutputBuffer(info, 1000);
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.getOutputFormat();
            if (o < 0) continue;
            if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                byte[] b = new byte[info.size];
                ByteBuffer buf = codec.getOutputBuffer(o);
                buf.position(info.offset);
                buf.get(b);
                out.add(b);
            }
            boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            codec.releaseOutputBuffer(o, false);
            if (end) return format != null ? format : codec.getOutputFormat();
        }
        throw new java.io.IOException("The codec stopped answering");
    }

    /** How many frames later the noise sent at "at" is found, or -1 when it is not clearly found. */
    public static int lag(short[] sent, short[] got, int at, int len, int max) {
        double best = 0;
        int found = -1;
        for (int lag = 0; lag <= max && at + lag + len <= got.length; lag++) {
            double both = 0, a = 0, b = 0;
            for (int i = at; i < at + len; i++) {
                both += (double) sent[i] * got[i + lag];
                a += (double) sent[i] * sent[i];
                b += (double) got[i + lag] * got[i + lag];
            }
            double same = b == 0 ? 0 : both / Math.sqrt(a * b);
            if (same > best) {
                best = same;
                found = lag;
            }
        }
        return best > 0.5 ? found : -1;
    }
}
