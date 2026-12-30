package com.wajeeh.filemanager;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import com.wajeeh.fmedit.PcmCutter;
import com.wajeeh.fmplayer.FmResampler;
import java.io.*;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class AudioExport {
    private static MediaExtractor open(Context c, Uri u) throws IOException {
        MediaExtractor x = new MediaExtractor();
        x.setDataSource(c, u, null);
        for (int i = 0; i < x.getTrackCount(); i++)
            if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
                x.selectTrack(i);
                return x;
            }
        x.release();
        throw new IOException("This file has no sound");
    }

    private static MediaFormat format(MediaExtractor x) { return x.getTrackFormat(x.getSampleTrackIndex()); }

    static void pcm(Context c, Uri u, File out, int rate, boolean flac, long startUs, long endUs, AtomicBoolean cancel,
                    AudioShrinker.Progress progress) throws Exception {
        MediaExtractor x = open(c, u);
        MediaCodec dec = null, enc = null;
        RandomAccessFile f = new RandomAccessFile(out, "rw");
        try {
            MediaFormat in = format(x);
            long total = in.containsKey(MediaFormat.KEY_DURATION) ? in.getLong(MediaFormat.KEY_DURATION) : 0;
            dec = MediaCodec.createDecoderByType(in.getString(MediaFormat.KEY_MIME));
            dec.configure(in, null, null, 0);
            dec.start();
            if (startUs > 0) x.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            f.setLength(0);
            if (!flac) f.write(new byte[44]);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            boolean inDone = false, isFloat = false;
            int srcRate = 0;
            FmResampler rs = null;
            int ch = 0, outRate = 0;
            long frames = 0, heard = System.currentTimeMillis();
            while (true) {
                if (System.currentTimeMillis() - heard > 20000) throw new IOException("The decoder stopped");
                if (cancel.get()) throw new IOException("Cancelled");
                if (!inDone) {
                    int i = dec.dequeueInputBuffer(10000);
                    if (i >= 0) {
                        int n = x.readSampleData(dec.getInputBuffer(i), 0);
                        inDone = n < 0 || (endUs >= 0 && x.getSampleTime() > endUs + 500000L);
                        if (inDone) n = 0;
                        dec.queueInputBuffer(i, 0, Math.max(0, n), Math.max(0, x.getSampleTime()),
                                inDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inDone) x.advance();
                    }
                }
                int o = dec.dequeueOutputBuffer(bi, 10000);
                if (o < 0) continue;
                heard = System.currentTimeMillis();
                ByteBuffer b = dec.getOutputBuffer(o);
                b.position(bi.offset).limit(bi.offset + bi.size);
                b.order(ByteOrder.nativeOrder());
                if (ch == 0 && bi.size > 0) {
                    MediaFormat d = dec.getOutputFormat();
                    ch = d.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    int src = d.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    srcRate = src;
                    isFloat = d.containsKey("pcm-encoding") && d.getInteger("pcm-encoding") == 4;
                    outRate = rate > 0 ? rate : src;
                    if (outRate != src) rs = new FmResampler(ch, src, outRate);
                    if (flac) {
                        MediaFormat ef = MediaFormat.createAudioFormat("audio/flac", outRate, ch);
                        ef.setInteger(MediaFormat.KEY_BIT_RATE, 768000);
                        ef.setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5);
                        enc = MediaCodec.createEncoderByType("audio/flac");
                        enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                        enc.start();
                    }
                }
                if (bi.size > 0 && (endUs < 0 || bi.presentationTimeUs < endUs)) {
                    short[] s = new short[bi.size / (isFloat ? 4 : 2)];
                    if (isFloat) {
                        FloatBuffer fb = b.asFloatBuffer();
                        for (int k = 0; k < s.length; k++) s[k] = (short) Math.max(-32768, Math.min(32767, fb.get() * 32767));
                    } else b.asShortBuffer().get(s);
                    int count = s.length / ch;
                    if (startUs > 0 || endUs >= 0) {
                        int[] w = PcmCutter.window(bi.presentationTimeUs, startUs, endUs, srcRate, count);
                        count = Math.max(0, w[1] - w[0]);
                        s = java.util.Arrays.copyOfRange(s, w[0] * ch, (w[0] + count) * ch);
                    }
                    if (rs != null) {
                        short[] r = new short[rs.maxOutFrames(count) * ch];
                        count = rs.process(s, 0, count, r, 0);
                        s = r;
                    }
                    ByteBuffer le = ByteBuffer.allocate(count * ch * 2).order(ByteOrder.LITTLE_ENDIAN);
                    le.asShortBuffer().put(s, 0, count * ch);
                    if (count > 0) {
                        if (flac) feed(enc, le.array(), frames * 1000000 / outRate, f, false);
                        else f.write(le.array());
                    }
                    frames += count;
                    long span = (endUs >= 0 ? endUs : total) - startUs;
                    if (span > 0) progress.onProgress((int) Math.max(0, Math.min(99, (bi.presentationTimeUs - startUs) * 100 / span)));
                }
                boolean end = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                dec.releaseOutputBuffer(o, false);
                if (end) break;
            }
            if (ch == 0 || frames == 0) throw new IOException("No sound could be read");
            if (flac) feed(enc, new byte[0], frames * 1000000 / outRate, f, true);
            else {
                long data = f.length() - 44;
                if (data > 0xFFFF0000L) throw new IOException("Too long for WAV, choose another format");
                ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
                h.put("RIFF".getBytes()).putInt((int) (data + 36)).put("WAVEfmt ".getBytes()).putInt(16)
                        .putShort((short) 1).putShort((short) ch).putInt(outRate).putInt(outRate * ch * 2)
                        .putShort((short) (ch * 2)).putShort((short) 16).put("data".getBytes()).putInt((int) data);
                f.seek(0);
                f.write(h.array());
            }
        } finally {
            f.close();
            x.release();
            if (dec != null) dec.release();
            if (enc != null) enc.release();
        }
    }

    private static void feed(MediaCodec enc, byte[] data, long pts, RandomAccessFile f, boolean end) throws IOException {
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        int done = 0;
        boolean queued = false;
        long last = System.currentTimeMillis();
        while (true) {
            if (!queued) {
                int i = enc.dequeueInputBuffer(10000);
                if (i >= 0) {
                    ByteBuffer b = enc.getInputBuffer(i);
                    b.clear();
                    int n = Math.min(b.remaining(), data.length - done);
                    b.put(data, done, n);
                    done += n;
                    queued = done >= data.length;
                    enc.queueInputBuffer(i, 0, n, pts, end && queued ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                }
            }
            int o = enc.dequeueOutputBuffer(bi, queued && !end ? 0 : 10000);
            if (o >= 0) {
                last = System.currentTimeMillis();
                byte[] out = new byte[bi.size];
                ByteBuffer b = enc.getOutputBuffer(o);
                b.position(bi.offset);
                b.get(out);
                f.write(out);
                enc.releaseOutputBuffer(o, false);
                if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            } else if (queued && !end) return;
            else if (System.currentTimeMillis() - last > 15000) throw new IOException("The FLAC encoder stopped");
        }
    }

    static void adts(Context c, Uri u, File out) throws IOException {
        adts(c, u, out, 0, Integer.MAX_VALUE);
    }

    static void adts(Context c, Uri u, File out, int skip, int most) throws IOException {
        MediaExtractor x = open(c, u);
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            ByteBuffer cfg = format(x).getByteBuffer("csd-0");
            int a = cfg.get(0) & 255, b = cfg.get(1) & 255;
            int type = a >> 3, freq = ((a & 7) << 1) | (b >> 7), ch = (b >> 3) & 15;
            if (type < 1 || type > 4) type = 2;
            if (freq > 12) throw new IOException("This sound cannot be written as .aac, choose M4A");
            ByteBuffer buf = ByteBuffer.allocate(1 << 17);
            for (int n; (n = x.readSampleData(buf, 0)) >= 0; x.advance()) {
                if (skip > 0) {
                    skip--;
                    continue;
                }
                if (most-- <= 0) break;
                int len = n + 7;
                os.write(new byte[]{(byte) 0xFF, (byte) 0xF1, (byte) (((type - 1) << 6) | (freq << 2) | (ch >> 2)),
                        (byte) (((ch & 3) << 6) | (len >> 11)), (byte) (len >> 3), (byte) (((len & 7) << 5) | 31), (byte) 0xFC});
                os.write(buf.array(), 0, n);
            }
        } finally { x.release(); }
    }

    static String copyExtension(Context c, Uri u) throws IOException {
        MediaExtractor x = open(c, u);
        try {
            String m = format(x).getString(MediaFormat.KEY_MIME);
            if (m.equals("audio/mp4a-latm")) return ".m4a";
            return m.equals("audio/opus") && android.os.Build.VERSION.SDK_INT >= 29 ? ".ogg" : null;
        } finally { x.release(); }
    }

    private static void opusPart(MediaExtractor x, File out, long startUs, long endUs, AtomicBoolean cancel)
            throws IOException {
        MediaFormat in = format(x);
        ByteBuffer csd = in.getByteBuffer("csd-0");
        if (csd == null) throw new IOException("This Opus sound has no header");
        byte[] head = new byte[csd.remaining()];
        csd.duplicate().get(head);
        head = OpusCut.head(head);
        long total = in.containsKey(MediaFormat.KEY_DURATION) ? in.getLong(MediaFormat.KEY_DURATION) : 0;
        long lengthUs = (endUs >= 0 ? endUs : total) - startUs;
        long from = Math.max(0, startUs - 100000);
        ByteBuffer buf = ByteBuffer.allocate(1 << 17);
        byte[] packet = new byte[1 << 17];
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            OpusCut cut = null;
            int skip = 0;
            long length = 0;
            for (int n; (n = x.readSampleData(buf, 0)) >= 0; x.advance()) {
                if (cancel.get()) throw new IOException("Cancelled");
                long ts = x.getSampleTime();
                if (ts < from) continue;
                buf.position(0);
                buf.get(packet, 0, n);
                buf.clear();
                if (cut == null) {
                    skip = (int) Math.max(0, OpusCut.preSkip(head) + ((startUs - ts) * 48 + 500) / 1000);
                    length = lengthUs > 0 ? (lengthUs * 48 + 500) / 1000 : Long.MAX_VALUE / 2;
                    cut = new OpusCut(os, head, skip);
                }
                if (cut.samples() >= skip + length) break;
                cut.add(packet, n);
            }
            if (cut == null) throw new IOException("There is no sound in the chosen part");
            cut.finish(length);
        }
    }

    static void copy(Context c, Uri u, File out, long startUs, long endUs, boolean exact, AtomicBoolean cancel)
            throws IOException {
        MediaExtractor x = open(c, u);
        if (exact && (startUs > 0 || endUs >= 0) && format(x).getString(MediaFormat.KEY_MIME).equals("audio/opus")) {
            try {
                opusPart(x, out, startUs, endUs, cancel);
            } finally { x.release(); }
            return;
        }
        MediaMuxer m = null;
        long lengthUs = 0;
        int skip = 0;
        long lastUs = -1;
        int rate = 0;
        boolean trim = exact && (startUs > 0 || endUs >= 0);
        try {
            MediaFormat in = format(x);
            if (trim) {
                rate = in.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                long total = in.containsKey(MediaFormat.KEY_DURATION) ? in.getLong(MediaFormat.KEY_DURATION) : 0;
                lengthUs = (endUs >= 0 ? endUs : total) - startUs;
            }
            m = new MediaMuxer(out.getPath(), out.getName().endsWith(".ogg") || out.getName().endsWith(".opus") ? 4 : 0);
            int t = m.addTrack(format(x));
            m.start();
            ByteBuffer buf = ByteBuffer.allocate(1 << 20);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            long from = trim ? Math.max(0, startUs - 100000) : startUs;
            if (startUs > 0) x.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long first = -1;
            for (int n; (n = x.readSampleData(buf, 0)) >= 0; x.advance()) {
                if (cancel.get()) throw new IOException("Cancelled");
                long ts = x.getSampleTime();
                if (endUs >= 0 && ts >= endUs) break;
                if (startUs > 0 && ts < from) continue;
                if (first < 0) {
                    first = startUs > 0 || endUs >= 0 ? ts : 0;
                    if (trim) skip = (int) Math.max(0, ((startUs - ts) * rate + 500000) / 1000000);
                }
                lastUs = ts;
                bi.set(0, n, ts - first, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                m.writeSampleData(t, buf, bi);
            }
            if (first < 0) throw new IOException("There is no sound in the chosen part");
            m.stop();
        } finally {
            x.release();
            if (m != null) m.release();
        }
        if (trim && lengthUs > 0) {
            lengthUs = Math.min(lengthUs, lastUs + 1024 * 1000000L / rate - startUs);
            try {
                Mp4Length.setGapless(out, lengthUs, skip);
            } catch (IOException e) {
                DetailLog.add(DetailLog.EDIT, "Media tools: the exact cut could not be written: " + e);
                throw new IOException("This part could not be cut exactly. Choose another quality.");
            }
        }
    }
}
