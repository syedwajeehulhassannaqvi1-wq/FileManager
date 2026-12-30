package com.wajeeh.fmedit;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import com.wajeeh.fmplayer.FmPcm;

import java.nio.ByteBuffer;

public final class JoinScan {
    private JoinScan() {
    }

    public static long[] bounds(Context c, Uri u, int at, int count) {
        try {
            long picture = lastEnd(c, u, "video/");
            long sound = lastEnd(c, u, "audio/");
            long lead = 0, tail = 0;
            if (sound > 0) {
                lead = at > 0 ? quiet(c, u, 0, 400000, true)[0] : 0;
                if (at < count - 1) {
                    long[] q = quiet(c, u, Math.max(0, sound - 600000), sound, false);
                    tail = q[0];
                    if (q[1] > 0) sound = q[1];
                }
            }
            long[] b = JoinPlan.bounds(at, count, picture, sound, lead, tail);
            if (b[1] < 0 && picture > 0 && !statesLength(c, u)) b[1] = picture;
            return b;
        } catch (Exception e) {
            return new long[]{0, -1};
        }
    }

    private static boolean statesLength(Context c, Uri u) throws Exception {
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(c, u, null);
            for (int i = 0; i < x.getTrackCount(); i++) {
                MediaFormat f = x.getTrackFormat(i);
                if (f.containsKey(MediaFormat.KEY_DURATION) && f.getLong(MediaFormat.KEY_DURATION) > 0) return true;
            }
            return false;
        } finally {
            x.release();
        }
    }

    private static MediaExtractor open(Context c, Uri u, String kind) throws Exception {
        MediaExtractor x = new MediaExtractor();
        x.setDataSource(c, u, null);
        for (int i = 0; i < x.getTrackCount(); i++) {
            if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith(kind)) {
                x.selectTrack(i);
                return x;
            }
        }
        x.release();
        return null;
    }

    private static long lastEnd(Context c, Uri u, String kind) throws Exception {
        MediaExtractor x = open(c, u, kind);
        if (x == null) return -1;
        try {
            MediaFormat f = null;
            for (int i = 0; i < x.getTrackCount(); i++) {
                if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith(kind)) {
                    f = x.getTrackFormat(i);
                    break;
                }
            }
            long length = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
            if (length > 3000000) x.seekTo(length - 3000000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long last = -1, before = -1;
            for (long t; (t = x.getSampleTime()) >= 0; ) {
                if (t > last) {
                    before = last;
                    last = t;
                } else if (t > before && t < last) {
                    before = t;
                }
                if (!x.advance()) break;
            }
            return last < 0 ? -1 : last + (before >= 0 ? last - before : 0);
        } finally {
            x.release();
        }
    }

    private static long[] quiet(Context c, Uri u, long fromUs, long toUs, boolean leading) throws Exception {
        MediaExtractor x = open(c, u, "audio/");
        if (x == null) return new long[]{0, -1};
        MediaCodec dec = null;
        try {
            MediaFormat in = x.getTrackFormat(x.getSampleTrackIndex());
            dec = MediaCodec.createDecoderByType(in.getString(MediaFormat.KEY_MIME));
            dec.configure(in, null, null, 0);
            dec.start();
            if (fromUs > 0) x.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false;
            long heardAt = -1, heardEnd = -1, end = -1, began = System.currentTimeMillis();
            byte[] raw = new byte[0];
            short[] s = new short[0];
            while (System.currentTimeMillis() - began < 5000) {
                if (!inDone) {
                    int i = dec.dequeueInputBuffer(1000);
                    if (i >= 0) {
                        int n = x.readSampleData(dec.getInputBuffer(i), 0);
                        inDone = n < 0 || x.getSampleTime() > toUs + 100000;
                        dec.queueInputBuffer(i, 0, inDone ? 0 : n, inDone ? 0 : x.getSampleTime(),
                                inDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inDone) x.advance();
                    }
                }
                int o = dec.dequeueOutputBuffer(info, 1000);
                if (o < 0) continue;
                if (info.size > 0) {
                    MediaFormat f = dec.getOutputFormat();
                    int rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    int enc = f.containsKey(MediaFormat.KEY_PCM_ENCODING) ? f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            : FmPcm.ENC_16BIT;
                    int samples = info.size / FmPcm.bytesPerSample(enc);
                    if (raw.length < info.size) raw = new byte[info.size];
                    if (s.length < samples) s = new short[samples];
                    ByteBuffer b = dec.getOutputBuffer(o);
                    b.position(info.offset);
                    b.limit(info.offset + info.size);
                    b.get(raw, 0, info.size);
                    FmPcm.toShorts(raw, 0, info.size, enc, s, 0);
                    for (int i = 0; i + ch <= samples; i += ch) {
                        if (!JoinEdges.quiet(s, i, ch)) {
                            long t = info.presentationTimeUs + (i / ch) * 1000000L / rate;
                            if (heardAt < 0) heardAt = t;
                            heardEnd = info.presentationTimeUs + (i / ch + 1) * 1000000L / rate;
                        }
                    }
                    end = info.presentationTimeUs + (samples / ch) * 1000000L / rate;
                }
                boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                dec.releaseOutputBuffer(o, false);
                if (last || (leading && heardAt >= 0)) break;
            }
            if (heardAt < 0) return new long[]{0, end};
            return new long[]{leading ? Math.max(0, heardAt) : Math.max(0, end - heardEnd), end};
        } finally {
            x.release();
            if (dec != null) dec.release();
        }
    }
}
