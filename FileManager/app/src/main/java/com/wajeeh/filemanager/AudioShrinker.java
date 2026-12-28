package com.wajeeh.filemanager;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Makes an audio file smaller: lower sample rate AND a chosen AAC bitrate, saved as .m4a.
 * Uses only Android's own codecs (no media library), so the bitrate really is applied.
 */
final class AudioShrinker {

    interface Progress {
        void onProgress(int percent);
    }

    static final class CancelledException extends Exception {
        CancelledException() {
            super("cancelled");
        }
    }

    /** What to do with the sound while it is copied: a part of the file, louder or quieter, fades. */
    static final class Options {
        float gain = 1f;          // 1 = the same volume
        long fadeInUs = 0;
        long fadeOutUs = 0;
        long startUs = -1;        // -1 = from the start
        long endUs = -1;          // -1 = to the end
        long totalUs = 0;         // length of the whole file, if known
    }

    static void run(Context ctx, Uri uri, File out, int targetRate, int bitrate,
                    boolean forceMono, AtomicBoolean cancel, Progress progress) throws Exception {
        new Job(ctx, uri, out, targetRate, bitrate, forceMono, cancel, progress, false, null).run();
    }

    /** Saves the sound of an audio or video file as AAC (.m4a), with the changes asked for in opt. */
    static void process(Context ctx, Uri uri, File out, int targetRate, int bitrate, boolean forceMono,
                        Options opt, AtomicBoolean cancel, Progress progress) throws Exception {
        new Job(ctx, uri, out, targetRate, bitrate, forceMono, cancel, progress, false, opt).run();
    }

    /**
     * Voice message format: Opus audio inside an OGG container (.ogg), always mono.
     * The sample rate must be one Opus supports (8, 12, 16, 24 or 48 kHz); other files are resampled to it.
     */
    static void runOpus(Context ctx, Uri uri, File out, int targetRate, int bitrate,
                        AtomicBoolean cancel, Progress progress) throws Exception {
        new Job(ctx, uri, out, targetRate, bitrate, true, cancel, progress, true, null).run();
    }

    /** True if this phone can create Opus audio in an OGG file (Android 10 or newer with an Opus encoder). */
    static boolean opusSupported() {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
            for (MediaCodecInfo ci : infos) {
                if (!ci.isEncoder()) continue;
                for (String t : ci.getSupportedTypes()) {
                    if (MediaFormat.MIMETYPE_AUDIO_OPUS.equalsIgnoreCase(t)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ------------------------------------------------------------------ helpers

    private static final class PcmQueue {
        byte[] buf = new byte[1 << 16];
        int rd = 0, wr = 0;

        int size() {
            return wr - rd;
        }

        void putShort(short s) {
            if (wr + 2 > buf.length) {
                if (rd > 0) {
                    System.arraycopy(buf, rd, buf, 0, wr - rd);
                    wr -= rd;
                    rd = 0;
                }
                if (wr + 2 > buf.length) buf = Arrays.copyOf(buf, buf.length * 2);
            }
            buf[wr++] = (byte) (s & 0xff);
            buf[wr++] = (byte) ((s >> 8) & 0xff);
        }

        int take(ByteBuffer dst, int max) {
            int n = Math.min(max, size());
            dst.put(buf, rd, n);
            rd += n;
            if (rd == wr) {
                rd = 0;
                wr = 0;
            }
            return n;
        }
    }

    /** Streaming linear-interpolation resampler for interleaved 16-bit PCM. */
    private static final class Resampler {
        final int ch;
        final double step;
        double t = 0;
        final short[] prev;
        boolean started = false;

        Resampler(int ch, int srcRate, int dstRate) {
            this.ch = ch;
            this.step = (double) srcRate / (double) dstRate;
            this.prev = new short[ch];
        }

        void process(short[] in, int frames, PcmQueue q) {
            if (frames <= 0) return;
            if (!started) {
                for (int c = 0; c < ch; c++) prev[c] = in[c];
                t = 1;   // virtual index 1 = first real frame
                started = true;
            }
            // virtual index 0 = previous last frame, 1..frames = in[0..frames-1]
            while (t < frames) {
                int i = (int) t;
                double f = t - i;
                for (int c = 0; c < ch; c++) {
                    double a = (i == 0) ? prev[c] : in[(i - 1) * ch + c];
                    double b = in[i * ch + c];
                    q.putShort((short) Math.round(a + (b - a) * f));
                }
                t += step;
            }
            t -= frames;
            for (int c = 0; c < ch; c++) prev[c] = in[(frames - 1) * ch + c];
        }
    }

    // ------------------------------------------------------------------ the job

    private static final class Job {
        final Context ctx;
        final Uri uri;
        final File out;
        final int targetRate;
        final int bitrate;
        final boolean forceMono;
        final AtomicBoolean cancel;
        final Progress progress;
        final boolean opus;
        final Options opt;

        final MediaExtractor ex = new MediaExtractor();
        MediaCodec dec;
        MediaCodec enc;
        MediaMuxer mux;
        boolean muxStarted = false;
        int muxTrack = -1;

        int srcRate, srcCh, outRate, outCh;
        boolean mono;
        Resampler rs;
        final PcmQueue q = new PcmQueue();
        short[] tmp = new short[8192];
        long fedBytes = 0;
        boolean encEos = false;
        boolean outputDone = false;
        int lastPct = -1;
        long durUs = 0;
        final MediaCodec.BufferInfo dinfo = new MediaCodec.BufferInfo();
        final MediaCodec.BufferInfo einfo = new MediaCodec.BufferInfo();

        Job(Context ctx, Uri uri, File out, int targetRate, int bitrate, boolean forceMono,
            AtomicBoolean cancel, Progress progress, boolean opus, Options opt) {
            this.opus = opus;
            this.opt = opt == null ? new Options() : opt;
            this.ctx = ctx;
            this.uri = uri;
            this.out = out;
            this.targetRate = targetRate;
            this.bitrate = bitrate;
            this.forceMono = forceMono;
            this.cancel = cancel;
            this.progress = progress;
        }

        void run() throws Exception {
            try {
                ex.setDataSource(ctx, uri, null);
                int track = -1;
                MediaFormat inFmt = null;
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat f = ex.getTrackFormat(i);
                    String m = f.getString(MediaFormat.KEY_MIME);
                    if (m != null && m.startsWith("audio/")) {
                        track = i;
                        inFmt = f;
                        break;
                    }
                }
                if (track < 0) throw new Exception("No audio track in this file");
                ex.selectTrack(track);
                if (opt.startUs > 0) ex.seekTo(opt.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                try {
                    if (inFmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durUs = inFmt.getLong(MediaFormat.KEY_DURATION);
                    }
                } catch (Throwable ignored) {
                    durUs = 0;
                }

                dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME));
                dec.configure(inFmt, null, null, 0);
                dec.start();
                if (opus) {
                    if (Build.VERSION.SDK_INT < 29) {
                        throw new Exception("The voice message format needs Android 10 or newer");
                    }
                    mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG);
                } else {
                    mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                }

                boolean exDone = false;
                boolean decDone = false;
                while (!outputDone) {
                    if (cancel.get()) throw new CancelledException();

                    // 1. file -> decoder
                    if (!exDone) {
                        int ii = dec.dequeueInputBuffer(0);
                        if (ii >= 0) {
                            ByteBuffer ib = dec.getInputBuffer(ii);
                            int n = ex.readSampleData(ib, 0);
                            if (n < 0) {
                                dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                exDone = true;
                            } else {
                                long ts = ex.getSampleTime();
                                if (opt.endUs >= 0 && ts > opt.endUs + 300000L) {
                                    // the wanted part is finished
                                    dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                    exDone = true;
                                } else {
                                    dec.queueInputBuffer(ii, 0, n, ts, 0);
                                    ex.advance();
                                    report(ts);
                                }
                            }
                        }
                    }

                    // 2. decoder -> resampler -> queue
                    if (!decDone && q.size() < (1 << 20)) {
                        int oi = dec.dequeueOutputBuffer(dinfo, 2000);
                        if (oi >= 0) {
                            if (enc == null) setup(dec.getOutputFormat());
                            if (dinfo.size > 0) handleDecoded(dec.getOutputBuffer(oi), dinfo.offset, dinfo.size, dinfo.presentationTimeUs);
                            dec.releaseOutputBuffer(oi, false);
                            if ((dinfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) decDone = true;
                        } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            if (enc == null) setup(dec.getOutputFormat());
                        }
                    }

                    if (decDone && enc == null) throw new Exception("Nothing could be decoded");

                    // 3 + 4. queue -> encoder -> file
                    if (enc != null) {
                        feedEncoder(decDone);
                        drainEncoder(decDone ? 5000 : 0);
                    }
                }
                if (muxStarted) {
                    mux.stop();
                    muxStarted = false;
                }
                if (progress != null) progress.onProgress(100);
            } finally {
                release();
            }
        }

        void report(long ts) {
            long base = Math.max(0, opt.startUs);
            long span = (opt.endUs >= 0 ? opt.endUs : (durUs > 0 ? durUs : opt.totalUs)) - base;
            if (progress == null || span <= 0) return;
            int pct = (int) ((ts - base) * 100L / span);
            if (pct < 0) pct = 0;
            if (pct > 99) pct = 99;
            if (pct != lastPct) {
                lastPct = pct;
                progress.onProgress(pct);
            }
        }

        void setup(MediaFormat f) throws Exception {
            srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            srcCh = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    && f.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) {
                throw new Exception("Decoder gives non 16-bit audio");
            }
            if (srcCh < 1 || srcCh > 2) throw new Exception("Unsupported channel count " + srcCh);
            mono = forceMono && srcCh == 2;
            outCh = mono ? 1 : srcCh;
            // AAC: never raise the sample rate. Opus: must be exactly one of the rates Opus supports.
            outRate = opus ? targetRate : Math.min(targetRate, srcRate);
            rs = (outRate == srcRate) ? null : new Resampler(outCh, srcRate, outRate);

            String mime = opus ? MediaFormat.MIMETYPE_AUDIO_OPUS : MediaFormat.MIMETYPE_AUDIO_AAC;
            MediaFormat ef = MediaFormat.createAudioFormat(mime, outRate, outCh);
            if (!opus) {
                ef.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            }
            ef.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            enc = MediaCodec.createEncoderByType(mime);
            enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
        }

        /** Softly limits loud sound so that "louder" does not sound broken. */
        private static short limit(double v) {
            double x = v / 32768.0;
            double ax = Math.abs(x);
            if (ax > 0.8) {
                double y = 0.8 + 0.2 * Math.tanh((ax - 0.8) / 0.2);
                x = x < 0 ? -y : y;
            }
            long s = Math.round(x * 32767.0);
            if (s > 32767) s = 32767;
            if (s < -32767) s = -32767;
            return (short) s;
        }

        /** Volume and fades for the frames from..to of the buffer that starts at ptsUs. */
        void applyFx(short[] a, int from, int to, long ptsUs) {
            long base = Math.max(0, opt.startUs);
            long endBase = opt.endUs >= 0 ? opt.endUs : (opt.totalUs > 0 ? opt.totalUs : durUs);
            long range = endBase - base;
            for (int i = from; i < to; i++) {
                long rel = ptsUs + (long) i * 1000000L / srcRate - base;
                double g = opt.gain;
                if (opt.fadeInUs > 0 && rel < opt.fadeInUs) g *= Math.max(0, rel) / (double) opt.fadeInUs;
                if (opt.fadeOutUs > 0 && range > 0 && rel > range - opt.fadeOutUs) {
                    g *= Math.max(0, range - rel) / (double) opt.fadeOutUs;
                }
                for (int c = 0; c < srcCh; c++) {
                    int k = i * srcCh + c;
                    a[k] = limit(a[k] * g);
                }
            }
        }

        void handleDecoded(ByteBuffer ob, int offset, int size, long ptsUs) {
            int n = size / 2;
            if (n <= 0) return;
            if (tmp.length < n) tmp = new short[n];
            ob.position(offset);
            ob.limit(offset + size);
            ob.order(ByteOrder.nativeOrder()).asShortBuffer().get(tmp, 0, n);
            int frames = n / srcCh;
            // only the wanted part of the file, with the volume and the fades
            if (opt.startUs > 0 || opt.endUs >= 0 || opt.gain != 1f || opt.fadeInUs > 0 || opt.fadeOutUs > 0) {
                int from = 0, to = frames;
                if (opt.startUs > 0 && ptsUs < opt.startUs) {
                    from = (int) Math.min(frames, (opt.startUs - ptsUs) * srcRate / 1000000L);
                }
                if (opt.endUs >= 0) {
                    long lim = (opt.endUs - ptsUs) * srcRate / 1000000L;
                    to = (int) Math.max(0, Math.min(frames, lim));
                }
                if (from >= to) return;
                if (opt.gain != 1f || opt.fadeInUs > 0 || opt.fadeOutUs > 0) applyFx(tmp, from, to, ptsUs);
                if (from > 0) System.arraycopy(tmp, from * srcCh, tmp, 0, (to - from) * srcCh);
                frames = to - from;
            }
            short[] data = tmp;
            if (mono) {
                for (int i = 0; i < frames; i++) {
                    data[i] = (short) ((data[2 * i] + data[2 * i + 1]) / 2);
                }
            }
            if (rs == null) {
                int cnt = frames * outCh;
                for (int i = 0; i < cnt; i++) q.putShort(data[i]);
            } else {
                rs.process(data, frames, q);
            }
        }

        void feedEncoder(boolean decoderDone) {
            int frameBytes = 2 * outCh;
            while (q.size() >= frameBytes) {
                int ei = enc.dequeueInputBuffer(0);
                if (ei < 0) return;
                ByteBuffer ib = enc.getInputBuffer(ei);
                ib.clear();
                int max = ib.capacity();
                max -= max % frameBytes;
                int avail = q.size() - (q.size() % frameBytes);
                int n = Math.min(max, avail);
                long pts = (fedBytes / frameBytes) * 1000000L / outRate;
                q.take(ib, n);
                enc.queueInputBuffer(ei, 0, n, pts, 0);
                fedBytes += n;
            }
            if (decoderDone && !encEos && q.size() < frameBytes) {
                int ei = enc.dequeueInputBuffer(0);
                if (ei >= 0) {
                    long pts = (fedBytes / frameBytes) * 1000000L / outRate;
                    enc.queueInputBuffer(ei, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    encEos = true;
                }
            }
        }

        void drainEncoder(int timeoutUs) {
            while (true) {
                int oi = enc.dequeueOutputBuffer(einfo, timeoutUs);
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) return;
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    muxTrack = mux.addTrack(enc.getOutputFormat());
                    mux.start();
                    muxStarted = true;
                    continue;
                }
                if (oi < 0) continue;
                ByteBuffer ob = enc.getOutputBuffer(oi);
                if ((einfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) einfo.size = 0;
                if (einfo.size > 0 && muxStarted && ob != null) {
                    ob.position(einfo.offset);
                    ob.limit(einfo.offset + einfo.size);
                    mux.writeSampleData(muxTrack, ob, einfo);
                }
                enc.releaseOutputBuffer(oi, false);
                if ((einfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputDone = true;
                    return;
                }
            }
        }

        void release() {
            try { ex.release(); } catch (Throwable ignored) { }
            if (dec != null) {
                try { dec.stop(); } catch (Throwable ignored) { }
                try { dec.release(); } catch (Throwable ignored) { }
            }
            if (enc != null) {
                try { enc.stop(); } catch (Throwable ignored) { }
                try { enc.release(); } catch (Throwable ignored) { }
            }
            if (mux != null) {
                if (muxStarted) {
                    try { mux.stop(); } catch (Throwable ignored) { }
                }
                try { mux.release(); } catch (Throwable ignored) { }
            }
        }
    }
}
